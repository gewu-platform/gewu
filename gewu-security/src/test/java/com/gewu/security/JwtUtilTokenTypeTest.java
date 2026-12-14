package com.gewu.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P0/sec-04 回归测试：access / refresh 令牌类型（typ claim）区分。
 *
 * <p>历史漏洞：access 与 refresh 同密钥同 claims，access token 可当 refresh token
 * 无限续期。修复后 typ 必须精确匹配，旧令牌（无 typ）按 access 处理。</p>
 */
class JwtUtilTokenTypeTest {

    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() throws Exception {
        jwtUtil = new JwtUtil();
        setField("secret", "unit-test-secret-key-at-least-32-characters-long!!");
        setField("expiration", 86400L);
    }

    private void setField(String name, Object value) throws Exception {
        Field f = JwtUtil.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(jwtUtil, value);
    }

    @Test
    @DisplayName("access token 携带 typ=access")
    void accessTokenHasAccessTyp() {
        String token = jwtUtil.generateToken("alice");
        assertEquals(JwtUtil.TOKEN_TYPE_ACCESS, jwtUtil.getTokenType(token));
    }

    @Test
    @DisplayName("refresh token 携带 typ=refresh")
    void refreshTokenHasRefreshTyp() {
        String token = jwtUtil.generateRefreshToken("alice");
        assertEquals(JwtUtil.TOKEN_TYPE_REFRESH, jwtUtil.getTokenType(token));
    }

    @Test
    @DisplayName("access token 不可通过 refresh 类型校验（漏洞封堵核心断言）")
    void accessTokenCannotPassRefreshValidation() {
        String accessToken = jwtUtil.generateToken("alice");
        String username = jwtUtil.getUsernameFromToken(accessToken);

        // 不带类型校验：通过（兼容认证过滤器路径）
        assertTrue(jwtUtil.validateToken(accessToken, username));
        // refresh 类型校验：必须拒绝
        assertFalse(jwtUtil.validateToken(accessToken, username, JwtUtil.TOKEN_TYPE_REFRESH));
        // access 类型校验：通过
        assertTrue(jwtUtil.validateToken(accessToken, username, JwtUtil.TOKEN_TYPE_ACCESS));
    }

    @Test
    @DisplayName("refresh token 不可通过 access 类型校验")
    void refreshTokenCannotPassAccessValidation() {
        String refreshToken = jwtUtil.generateRefreshToken("alice");
        String username = jwtUtil.getUsernameFromToken(refreshToken);

        assertFalse(jwtUtil.validateToken(refreshToken, username, JwtUtil.TOKEN_TYPE_ACCESS));
        assertTrue(jwtUtil.validateToken(refreshToken, username, JwtUtil.TOKEN_TYPE_REFRESH));
    }

    @Test
    @DisplayName("refresh 有效期比 access 长 6 天（7 倍配置 − access 自身）")
    void refreshTokenOutlivesAccessToken() {
        String access = jwtUtil.generateToken("alice");
        String refresh = jwtUtil.generateRefreshToken("alice");
        long accessExp = jwtUtil.getExpirationDateFromToken(access).getTime();
        long refreshExp = jwtUtil.getExpirationDateFromToken(refresh).getTime();
        // 7×86400 − 86400 = 6×86400 秒；exp 用秒级 floor 截断，两次签发若跨秒边界
        // 则 refresh 的 floor 比 access 多 1（floor 只向下取整，不可能更小），容差上界 +1 秒
        long diffSeconds = (refreshExp - accessExp) / 1000;
        assertTrue(diffSeconds >= 6 * 86400 && diffSeconds <= 6 * 86400 + 1,
                "refresh 与 access 的过期差应为 6 天，实际 " + diffSeconds + "s");
    }

    @Test
    @DisplayName("签名被篡改的 token 校验失败")
    void tamperedTokenRejected() {
        String token = jwtUtil.generateToken("alice");
        String tampered = token.substring(0, token.length() - 4) + "AAAA";
        assertFalse(jwtUtil.validateToken(tampered, "alice"));
    }
}

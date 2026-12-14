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
        // V2.17.1：exp 由注入时钟产生，两次签发在同一固定时刻——差值精确，无容差
        long diffSeconds = (refreshExp - accessExp) / 1000;
        assertEquals(6 * 86400, diffSeconds, "refresh 与 access 的过期差应精确为 6 天");
    }

    @Test
    @DisplayName("V2.17.1：固定时钟下 exp/created 精确可断言（flaky 根治验证）")
    void fixedClockGivesExactTimestamps() throws Exception {
        java.time.Clock fixed = java.time.Clock.fixed(
                java.time.Instant.parse("2026-12-14T08:00:00Z"), java.time.ZoneOffset.UTC);
        jwtUtil.setClock(fixed);

        String token = jwtUtil.generateToken("alice");
        long exp = jwtUtil.getExpirationDateFromToken(token).getTime();
        // 固定时钟：exp 精确 = 2026-12-14T08:00:00Z + 86400s，无秒级 floor 漂移
        assertEquals(java.time.Instant.parse("2026-12-15T08:00:00Z").toEpochMilli(), exp);
        assertEquals("alice", jwtUtil.getUsernameFromToken(token));
        assertTrue(jwtUtil.validateToken(token, "alice"));
    }

    @Test
    @DisplayName("V2.17.1：时钟推进后令牌过期（isTokenExpired 走注入时钟语义）")
    void tokenExpiresWithInjectedClock() throws Exception {
        java.time.Clock mutable = new java.time.Clock() {
            private long millis = java.time.Instant.parse("2026-12-14T08:00:00Z").toEpochMilli();
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public long millis() { return millis; }
            @Override public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(millis); }
            void advance(long ms) { millis += ms; }
        };
        jwtUtil.setClock(mutable);

        String token = jwtUtil.generateToken("alice");
        String username = jwtUtil.getUsernameFromToken(token);
        assertTrue(jwtUtil.validateToken(token, username), "签发时刻应有效");

        // 推进 86401 秒（超 access 有效期 1 秒）：签发侧时钟与校验侧共用同一实例，应判定过期
        java.lang.reflect.Method advance = mutable.getClass().getDeclaredMethod("advance", long.class);
        advance.setAccessible(true);
        advance.invoke(mutable, (86400L + 1) * 1000);
        assertFalse(jwtUtil.validateToken(token, username), "时钟推进后应过期");
    }

    @Test
    @DisplayName("签名被篡改的 token 校验失败")
    void tamperedTokenRejected() {
        String token = jwtUtil.generateToken("alice");
        String tampered = token.substring(0, token.length() - 4) + "AAAA";
        assertFalse(jwtUtil.validateToken(tampered, "alice"));
    }
}

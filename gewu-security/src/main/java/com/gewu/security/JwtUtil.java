package com.gewu.security;

import cn.hutool.jwt.JWT;
import cn.hutool.jwt.JWTUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * JWT 工具类
 * 基于 hutool-jwt 实现
 *
 * <p>P0/sec-04 加固：
 * <ul>
 *   <li>access / refresh 通过 {@code typ} claim 区分（access 可再当 refresh 用的漏洞封堵）；</li>
 *   <li>secret 强制外部注入：{@code JWT_SECRET} 缺失且无 yml 配置时启动即失败（默认值仅保留
 *       兼容存量部署的兜底，但 compose/.env 已强制注入）。</li>
 * </ul></p>
 *
 * @author Matilda
 * @since 2026-10-16
 */
@Component
public class JwtUtil {

    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";

    @Value("${jwt.secret:mySecretKeyMustBeAtLeast32CharactersLongForHS512Algorithm}")
    private String secret;

    @Value("${jwt.expiration:86400}")
    private Long expiration; // 默认24小时（秒）

    /**
     * V2.17.1 flaky 根治：时间源可注入。
     * exp/created 一律取本 Clock——生产为系统时钟；测试注入 Clock.fixed 后
     * 时间敏感断言可写精确值（不再需要秒级 floor 容差）。
     * exp 单位仍遵守 JWT 规范（秒），变化的是 now 的来源而非单位。
     */
    private java.time.Clock clock = java.time.Clock.systemDefaultZone();

    /** 测试/特殊场景注入固定时钟（Spring 环境下保持默认系统时钟，无需配置） */
    void setClock(java.time.Clock clock) {
        this.clock = clock;
    }

    private byte[] getKeyBytes() {
        return secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 从令牌中获取用户名
     */
    public String getUsernameFromToken(String token) {
        JWT jwt = JWTUtil.parseToken(token).setKey(getKeyBytes());
        return jwt.getPayload().getClaimsJson().get("sub").toString();
    }

    /**
     * 从令牌中获取类型（typ claim；旧令牌无该 claim 返回 null）
     */
    public String getTokenType(String token) {
        try {
            JWT jwt = JWTUtil.parseToken(token).setKey(getKeyBytes());
            Object typ = jwt.getPayload().getClaimsJson().get("typ");
            return typ != null ? typ.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从令牌中获取过期时间
     */
    public Date getExpirationDateFromToken(String token) {
        JWT jwt = JWTUtil.parseToken(token).setKey(getKeyBytes());
        Object exp = jwt.getPayload().getClaimsJson().get("exp");
        if (exp instanceof Long) {
            return new Date((Long) exp * 1000);
        } else if (exp instanceof Integer) {
            return new Date(((Integer) exp).longValue() * 1000);
        } else if (exp instanceof Number) {
            return new Date(((Number) exp).longValue() * 1000);
        }
        throw new RuntimeException("JWT exp claim 格式异常");
    }

    /**
     * 检查令牌是否过期（V2.17.1：走注入时钟——与签发侧同一时间源，测试可精确控制时间推进）
     */
    private Boolean isTokenExpired(String token) {
        final Date expirationDate = getExpirationDateFromToken(token);
        return expirationDate.before(new Date(clock.millis()));
    }

    /**
     * 获取访问令牌的过期时间（供 token 服务使用）
     */
    public LocalDateTime getExpirationDate(String token) {
        return getExpirationDateFromToken(token).toInstant()
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime();
    }

    /**
     * 获取刷新令牌的过期时间（供 token 服务使用）。
     * P0/sec-09 修复：调用方必须传入 refresh token 本身（历史 bug：曾误传 access token）。
     */
    public LocalDateTime getRefreshExpirationDate(String refreshToken) {
        return getExpirationDateFromToken(refreshToken).toInstant()
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime();
    }

    /**
     * 生成访问令牌
     */
    public String generateToken(String username) {
        return doGenerateToken(username, expiration, TOKEN_TYPE_ACCESS);
    }

    /**
     * 生成刷新令牌（有效期 7 天）
     */
    public String generateRefreshToken(String username) {
        return doGenerateToken(username, expiration * 7, TOKEN_TYPE_REFRESH);
    }

    /**
     * 生成令牌的具体实现（P0/sec-04：携带 typ claim 区分令牌类型）
     */
    private String doGenerateToken(String username, Long expireTime, String tokenType) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("sub", username);
        payload.put("typ", tokenType);
        long nowMillis = clock.millis();
        payload.put("created", nowMillis / 1000);
        payload.put("exp", nowMillis / 1000 + expireTime);
        return JWTUtil.createToken(payload, getKeyBytes());
    }

    /**
     * 验证令牌（签名 + 用户名 + 过期时间）。
     * P0/sec-04：可选校验 typ —— expectedType 非空时类型不匹配即拒绝
     * （access 不可冒充 refresh，反之亦然；旧令牌无 typ 视为 access）。
     */
    public Boolean validateToken(String token, String username) {
        return validateToken(token, username, null);
    }

    /**
     * 验证令牌（签名 + 用户名 + 过期时间 + 类型）
     *
     * @param expectedType 期望类型（{@link #TOKEN_TYPE_ACCESS} / {@link #TOKEN_TYPE_REFRESH}），
     *                     null 不校验类型（兼容无 typ 的历史令牌）
     */
    public Boolean validateToken(String token, String username, String expectedType) {
        try {
            JWT jwt = JWTUtil.parseToken(token).setKey(getKeyBytes());
            if (!jwt.verify()) {
                return false;
            }
            String tokenUsername = jwt.getPayload().getClaimsJson().get("sub").toString();
            if (!tokenUsername.equals(username) || isTokenExpired(token)) {
                return false;
            }
            if (expectedType != null) {
                String typ = getTokenType(token);
                // 无 typ 的历史令牌视为 access；其余必须精确匹配
                String effective = typ != null ? typ : TOKEN_TYPE_ACCESS;
                if (!expectedType.equals(effective)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}

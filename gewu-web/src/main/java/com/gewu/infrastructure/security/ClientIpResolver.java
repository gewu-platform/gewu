package com.gewu.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 客户端 IP 解析（P1/mid-05：X-Forwarded-For 可信代理门控）
 *
 * <p>原实现三处（限流/审计/登录）各自无条件信任 X-Forwarded-For 首地址——
 * 直连部署时客户端可任意伪造该头，绕过登录限流并污染审计。</p>
 *
 * <p>策略：{@code gewu.security.trust-forwarded-for=false}（默认）时直接取
 * {@code request.getRemoteAddr()}（反直连与经代理直连都真实）；部署在可信反代
 * （nginx 等，会重写 XFF 为真实客户端 IP）之后时配置为 true，取 XFF 首地址。
 * 三处调用统一收敛到本类，新增取 IP 处不得再自行读头。</p>
 */
@Component
public class ClientIpResolver {

    /** 是否信任转发头：仅当部署在会重写 XFF 的可信反代之后才开启 */
    @Value("${gewu.security.trust-forwarded-for:false}")
    private boolean trustForwardedFor;

    /**
     * 解析客户端真实 IP。
     *
     * @return 客户端 IP（代理模式取 XFF 首地址；直连模式取 remoteAddr）
     */
    public String resolve(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        if (trustForwardedFor) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank() && !"unknown".equalsIgnoreCase(xff.trim())) {
                return xff.split(",")[0].trim();
            }
        }
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }
}

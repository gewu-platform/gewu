package com.gewu.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

/**
 * V2.22.0 TB4：@WebMvcTest 切片内启用方法安全（@PreAuthorize）。
 *
 * <p>@WebMvcTest 不会加载业务 SecurityConfig（含 JWT 过滤链），本配置仅开启
 * 方法级安全注解评估——配合 spring-security-test 的 user()/anonymous() 请求后处理器，
 * 覆盖三态：持有权限点 → 200；无权限点 → 403；匿名（走默认安全链）→ 401。</p>
 */
@TestConfiguration
@EnableMethodSecurity
public class MethodSecurityTestConfig {
}

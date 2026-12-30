package com.gewu.infrastructure.security;

import com.gewu.security.JwtAuthenticationEntryPoint;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * 安全配置类
 * 配置应用的安全策略和JWT认证
 *
 * 放行策略（过渡期）：学习示例与旧对话 API 保持匿名可用，
 * 新增的 /api/user/** 要求认证；P3 对话模块对齐时再收紧。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
    // V3.0.0 R2 T2.4：租户上下文过滤器（必须挂在 JWT 认证之后——SecurityContext 就绪才查库设上下文）
    private final com.gewu.infrastructure.tenant.TenantContextFilter tenantContextFilter;

    /**
     * 密码编码器
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * V3.0.0 R2 T2.4：禁用 TenantContextFilter 的 servlet 自动注册——它只应跑在 Security 链内
     * （JWT 认证之后，见 filterChain.addFilterAfter）
     */
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<com.gewu.infrastructure.tenant.TenantContextFilter>
            tenantContextFilterRegistration(com.gewu.infrastructure.tenant.TenantContextFilter filter) {
        var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    /**
     * 认证管理器
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    /**
     * Dao认证提供者
     */
    @Bean
    public DaoAuthenticationProvider daoAuthenticationProvider(UserDetailsService userDetailsService) {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider();
        authProvider.setUserDetailsService(userDetailsService);
        authProvider.setPasswordEncoder(passwordEncoder());
        return authProvider;
    }

    /**
     * 配置安全过滤链
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            // 禁用session，使用JWT进行身份验证
            .sessionManagement(session -> session
                .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            )
            // 设置未认证访问处理器
            .exceptionHandling(exception -> exception
                .authenticationEntryPoint(jwtAuthenticationEntryPoint)
            )
            // 授权配置（健康检查/公开端点放行，其余全部认证）
            .authorizeHttpRequests(authz -> authz
                // ASYNC dispatch（SseEmitter 完成后的内部转发）直接放行；ERROR dispatch（错误页转发）同样放行，
                // 否则 403 AccessDenied 转发 /error 时被 JWT 过滤器拦成 401，掩盖真实拒绝原因
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/auth/**").permitAll()      // 认证接口无需认证
                .requestMatchers("/api/health/**").permitAll()    // 健康检查无需认证
                .requestMatchers("/api/chat/health").permitAll()  // 聊天健康检查无需认证
                .requestMatchers("/api/agent/health").permitAll()
            // V2.2.0 A2：可观测端点——健康检查公开，指标仅 ADMIN（避免泄露内部细节）
            .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
            .requestMatchers("/actuator/**").hasRole("ADMIN") // Agent 健康检查无需认证
                // P1/mid-06：工具清单要求认证（原 permitAll 泄露内部工具面）；审批待办仅 ADMIN
                .requestMatchers("/api/agent/tools").authenticated()
                .requestMatchers("/api/agent/approval/pending").hasAnyRole("ADMIN", "TENANT_ADMIN")
                // P8b 权限管控：Agent 定义管理与工具审批仅管理员（ROLE_ADMIN）
                .requestMatchers("/api/tenant-modules/**").hasAnyRole("ADMIN", "TENANT_ADMIN") // R4.6：模块开通
        .requestMatchers("/api/roles/**").hasAnyRole("ADMIN", "TENANT_ADMIN", "TENANT") // R4.5：角色管理（方法级权限点分层）
        .requestMatchers("/api/settings/**").hasAnyRole("ADMIN", "TENANT_ADMIN") // RBAC：URL 层放行租户管理员，方法级 @PreAuthorize 权限点决定动词（V115 分层）
                // V2.10.0 R2：历史 chunk 重索引为运维操作，仅管理员
                .requestMatchers("/api/knowledge/reindex-tokens").hasAnyRole("ADMIN", "TENANT_ADMIN")
                // V2.15.0 R4：库级重嵌入（换模型）与进度查询为运维操作，仅管理员
                .requestMatchers("/api/knowledge/libraries/*/reembed/**").hasAnyRole("ADMIN", "TENANT_ADMIN")
                .requestMatchers("/api/knowledge/libraries/*/reembed").hasAnyRole("ADMIN", "TENANT_ADMIN")
                // V2.12.0 R1 T1.2：检索质量评测 runner 为运维操作，仅管理员
                .requestMatchers("/api/evals/**").hasRole("ADMIN")
                // V2.12.0 R2 T2.2：整体回放查询为运维操作，仅管理员
                .requestMatchers("/api/trace/**").hasRole("ADMIN")
                .requestMatchers("/api/agent/definitions/**").hasAnyRole("ADMIN", "TENANT_ADMIN")
                .requestMatchers("/api/agent/approval/approve").hasAnyRole("ADMIN", "TENANT_ADMIN")
                .requestMatchers("/api/agent/approval/reject").hasAnyRole("ADMIN", "TENANT_ADMIN")
                // V2.11.0 R2：定时调度管理为运维操作，仅管理员（服务端强制，前端仅展示）
                .requestMatchers("/api/schedules/**").hasAnyRole("ADMIN", "TENANT_ADMIN")
                // V2.22.0 R-A TA3：工作流定义管理（迁库后补齐 CRUD）仅管理员；
                // 注意仅收口 /definitions/** 子路径——运行/列表/历史（/api/workflow/**）仍为认证用户
                .requestMatchers("/api/workflow/definitions/**").hasAnyRole("ADMIN", "TENANT_ADMIN")
                .requestMatchers("/actuator/**").hasRole("ACTUATOR") // 执行器需要 ACTUATOR 角色
                .anyRequest().authenticated()                     // 其他请求必须认证（含 /api/chat/**、/api/service/**、/api/user/**）
            )
            // 禁用CSRF，适用于API应用
            .csrf(csrf -> csrf
                .disable()
            )
            // 添加JWT过滤器
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
            // V3.0.0 R2 T2.4：租户上下文设置在 JWT 认证之后（SecurityContext 就绪）
            .addFilterAfter(tenantContextFilter, JwtAuthenticationFilter.class);

        return http.build();
    }
}

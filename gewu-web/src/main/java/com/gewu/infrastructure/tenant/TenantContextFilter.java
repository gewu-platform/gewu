package com.gewu.infrastructure.tenant;

import com.gewu.infrastructure.security.AdminAccounts;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.mapper.UserMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * V3.0.0 R2 T2.4：请求入口设置租户上下文。
 *
 * <p>来源：已认证用户的库内归属（T2.3 纪律——不信任 JWT claim）。
 * 平台管理员（AdminAccounts 名单制）不设上下文（跨租户管理视角，过滤旁路）。
 * <b>V3.0.0 租户视角代访</b>：平台管理员携带 {@code X-Tenant-Id} 头时，以该租户上下文执行
 * （进入租户视角浏览租户数据；名单外用户携带该头一律忽略，不产生越权面）。
 * 未认证/查库失败 → 不设（旁路，兼容登录等未认证端点）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantContextFilter extends OncePerRequestFilter {

    /** 平台管理员租户视角代访头（仅 AdminAccounts 名单内用户生效） */
    public static final String TENANT_OVERRIDE_HEADER = "X-Tenant-Id";

    private final UserMapper userMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getName() != null
                    && !"anonymousUser".equals(auth.getName())) {
                if (AdminAccounts.isAdmin(auth.getName())) {
                    // V3.0.0：平台管理员代访——X-Tenant-Id 头有效时以该租户上下文执行
                    String override = request.getHeader(TENANT_OVERRIDE_HEADER);
                    if (override != null && override.matches("\\d{1,9}")) {
                        // 进入租户视角：仅支持查询/导出（读方法），写操作直接 403
                        String method = request.getMethod();
                        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)
                                && !"OPTIONS".equalsIgnoreCase(method)) {
                            response.setStatus(403);
                            response.setCharacterEncoding("UTF-8");
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write(
                                    "{\"code\":403,\"message\":\"租户视角仅支持查询/导出，不可新增或编辑\"}");
                            return;
                        }
                        TenantContext.set(Long.parseLong(override));
                    }
                } else {
                    User user = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                            .eq(User::getUsername, auth.getName()).last("LIMIT 1"));
                    if (user != null && user.getTenantId() != null) {
                        TenantContext.set(user.getTenantId());
                    }
                }
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}

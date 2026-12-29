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
 * 未认证/查库失败 → 不设（旁路，兼容登录等未认证端点）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantContextFilter extends OncePerRequestFilter {

    private final UserMapper userMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getName() != null
                    && !"anonymousUser".equals(auth.getName())
                    && !AdminAccounts.isAdmin(auth.getName())) {
                User user = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                        .eq(User::getUsername, auth.getName()).last("LIMIT 1"));
                if (user != null && user.getTenantId() != null) {
                    TenantContext.set(user.getTenantId());
                }
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}

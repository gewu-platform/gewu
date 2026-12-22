package com.gewu.infrastructure.security;

import com.gewu.infrastructure.security.AdminAccounts;
import com.gewu.module.auth.mapper.SysPermissionMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 用户详情服务实现
 * 从数据库加载用户详细信息
 * 直接依赖 UserMapper 而非 UserService，避免 Spring 循环依赖
 *
 * @author Matilda
 * @since 2026-10-16
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final UserMapper userMapper;
    /** P1/arch-01：DB 显式角色授予（名单制双轨叠加） */
    private final SysUserRoleMapper sysUserRoleMapper;
    /** V2.22.0 R-B：权限点（@PreAuthorize hasAuthority 消费） */
    private final SysPermissionMapper sysPermissionMapper;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        User user = userMapper.findByUsername(username);

        if (user == null) {
            log.error("用户不存在: {}", username);
            throw new UsernameNotFoundException("用户不存在: " + username);
        }

        log.debug("加载用户信息: {}", username);
        return new org.springframework.security.core.userdetails.User(
                user.getUsername(),
                user.getPassword(),
                user.getStatus() != null && user.getStatus() == 1, // enabled
                true, // account not expired
                true, // credentials not expired
                true, // account not locked
                getAuthorities(user)
        );
    }

    /**
     * 获取用户权限（P8b：admin 账号授 ROLE_ADMIN，其余 ROLE_USER）。
     *
     * <p>P1/arch-01 第一步：叠加 sys_user_role 显式授予（join sys_role 取 code → ROLE_{code}）。
     * 名单制与角色表双轨——存量行为零改变，DB 显式授予是增量入口（为多角色扩展预留）。
     * DB 查询失败时降级名单制结果（可用性优先，与 Redis 降级语义一致）。</p>
     */
    private Collection<? extends GrantedAuthority> getAuthorities(User user) {
        java.util.Set<GrantedAuthority> authorities = new java.util.LinkedHashSet<>();
        if (AdminAccounts.isAdmin(user.getUsername())) {
            authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
        }
        authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        // arch-01：DB 显式授予叠加（失败仅告警，不阻断认证）
        try {
            for (String code : sysUserRoleMapper.selectRoleCodesByUserId(user.getId())) {
                if (code != null && !code.isBlank()) {
                    authorities.add(new SimpleGrantedAuthority("ROLE_" + code));
                }
            }
        } catch (Exception e) {
            log.warn("[arch-01] 加载 DB 角色失败（降级名单制）：username={}, err={}",
                    user.getUsername(), e.getMessage());
        }
        // V2.22.0 R-B：权限点授予（@PreAuthorize hasAuthority 消费）
        // ADMIN（名单制或 DB ADMIN 角色）授全部权限点；其余按「用户→角色→权限点」链路。
        // 失败仅告警（降级为仅角色授权，@PreAuthorize 端点将拒绝非白名单访问）
        try {
            boolean isAdmin = AdminAccounts.isAdmin(user.getUsername())
                    || authorities.stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            java.util.List<String> codes = isAdmin
                    ? sysPermissionMapper.selectAllCodes()
                    : sysPermissionMapper.selectCodesByUserId(user.getId());
            if (codes != null) {
                for (String code : codes) {
                    if (code != null && !code.isBlank()) {
                        authorities.add(new SimpleGrantedAuthority(code));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[R-B] 加载权限点失败（降级仅角色授权）：username={}, err={}",
                    user.getUsername(), e.getMessage());
        }
        return List.copyOf(authorities);
    }
}

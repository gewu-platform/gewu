package com.gewu.module.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.auth.entity.SysRole;
import com.gewu.module.auth.entity.SysUserRole;
import com.gewu.module.auth.mapper.SysRoleMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 租户成员管理（V3.0.0 R4.5/T4.5.1）——标准企业级后台标配的成员治理面。
 *
 * <p>租户上下文内本就经 sys_user 拦截白名单自动隔离（列表天然只读本租户）；
 * 跨租户操作仅限平台管理员（settings:manage，审计留档）。创建成员默认必须改密
 * （must_change_password，V107 企业安全基线）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberManagementService {

    private final UserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;

    /** 成员可见视图（不含口令）；tenantId 供平台管理员用户账号列表归属展示 */
    public record MemberView(Long id, String username, String nickname, String email,
                             Long tenantId, Integer status, String userType, LocalDateTime createTime,
                             List<String> roles) {}

    public List<MemberView> list(Long tenantId) {
        List<User> users = userMapper.selectList(new LambdaQueryWrapper<User>()
                .eq(User::getTenantId, tenantId)
                .orderByDesc(User::getId));
        return users.stream().map(this::toMemberView).toList();
    }

    /** V3.0.0：平台管理员全量用户账号列表（跨租户；进入租户视角时仍走 list(tenantId)） */
    public List<MemberView> listAll() {
        List<User> users = userMapper.selectList(new LambdaQueryWrapper<User>().orderByDesc(User::getId));
        return users.stream().map(this::toMemberView).toList();
    }

    private MemberView toMemberView(User u) {
        return new MemberView(u.getId(), u.getUsername(), u.getNickname(), u.getEmail(),
                u.getTenantId(), u.getStatus(), u.getUserType(), u.getCreateTime(),
                userRoleMapper.selectRoleCodesByUserId(u.getId()));
    }

    /** 授权给成员的角色集：仅平台内置共享角色（tenant_id NULL）或本租户自定义角色 */
    /**
     * V3.0.0 角色绑定边界：租户管理员在租户内新建/绑定用户仅可绑「普通用户」(USER) 或本租户自建角色；
     * 平台管理员不受限（可绑内置租户管理员/租户角色等）。
     */
    public Set<Long> assignableRoleIds(Long tenantId) {
        Set<Long> ids = roleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .and(w -> w.isNull(SysRole::getTenantId).or().eq(SysRole::getTenantId, tenantId)))
                .stream().map(SysRole::getId).collect(Collectors.toSet());
        if (!platformAdmin()) {
            Set<Long> restricted = new HashSet<>();
            SysRole userRole = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                    .eq(SysRole::getCode, "USER")
                    .isNull(SysRole::getTenantId).last("LIMIT 1"));
            if (userRole != null) {
                restricted.add(userRole.getId());
            }
            roleMapper.selectList(new LambdaQueryWrapper<SysRole>().eq(SysRole::getTenantId, tenantId))
                    .forEach(r -> restricted.add(r.getId()));
            ids = restricted;
        }
        return ids;
    }

    private boolean platformAdmin() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "settings:manage".equals(a.getAuthority()));
    }

    @Transactional
    public MemberView create(Long tenantId, String username, String nickname, String email,
                             String password, List<Long> roleIds) {
        if (username == null || username.isBlank()) {
            throw new BizException(400, "用户名不能为空");
        }
        if (password == null || password.length() < 6) {
            throw new BizException(400, "初始密码至少 6 位");
        }
        var existing = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username.trim()).last("LIMIT 1"));
        if (existing != null) {
            throw new BizException(400, "用户名已存在: " + username);
        }
        User u = new User();
        u.setUsername(username.trim());
        u.setNickname(nickname);
        // sys_user.email NOT NULL：未填时给占位（成员后续可在个人中心补）
        u.setEmail(email != null && !email.isBlank() ? email.trim()
                : username.trim() + "@tenant.local");
        u.setPassword(passwordEncoder.encode(password));
        u.setStatus(1);
        u.setTenantId(tenantId);
        u.setUserType("human");
        u.setCreateTime(LocalDateTime.now());
        u.setUpdateTime(LocalDateTime.now());
        userMapper.insert(u);
        assignRoles(u.getId(), u.getTenantId(), roleIds);
        return toView(u, userRoleMapper.selectRoleCodesByUserId(u.getId()));
    }

    @Transactional
    public void assignRoles(Long userId, Long tenantId, List<Long> roleIds) {
        Set<Long> allowed = assignableRoleIds(tenantId);
        if (roleIds != null) {
            for (Long rid : roleIds) {
                if (!allowed.contains(rid)) {
                    throw new BizException(403, "角色不可分配（不存在或不属于本租户）: " + rid);
                }
            }
        }
        userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        if (roleIds != null) {
            for (Long rid : roleIds) {
                SysUserRole ur = new SysUserRole();
                ur.setUserId(userId);
                ur.setRoleId(rid);
                userRoleMapper.insert(ur);
            }
        }
    }

    /**
     * 带归属校验的分配（IDOR 防线）：非平台管理员只能操作本租户成员，
     * 可分配角色集按成员归属租户解析（平台管理员跨租户操作也以成员租户为准）。
     */
    @Transactional
    public void assignRolesChecked(Long userId, Long callerTenantId, boolean platformAdmin, List<Long> roleIds) {
        User u = mustGet(userId);
        Long memberTenant = u.getTenantId() != null ? u.getTenantId()
                : com.gewu.module.billing.service.TenantResolverService.DEFAULT_TENANT_ID;
        if (!platformAdmin && !memberTenant.equals(callerTenantId)) {
            throw new BizException(403, "无权操作其他租户的成员");
        }
        assignRoles(userId, memberTenant, roleIds);
    }

    @Transactional
    public void setStatus(Long userId, boolean enabled) {
        User u = mustGet(userId);
        u.setStatus(enabled ? 1 : 0);
        u.setUpdateTime(LocalDateTime.now());
        userMapper.updateById(u);
    }

    @Transactional
    public void resetPassword(Long userId, String newPassword) {
        if (newPassword == null || newPassword.length() < 6) {
            throw new BizException(400, "新密码至少 6 位");
        }
        User u = mustGet(userId);
        u.setPassword(passwordEncoder.encode(newPassword));
        u.setUpdateTime(LocalDateTime.now());
        userMapper.updateById(u);
    }

    private User mustGet(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new BizException(404, "成员不存在: " + userId);
        }
        return u;
    }

    private MemberView toView(User u, List<String> roles) {
        return new MemberView(u.getId(), u.getUsername(), u.getNickname(), u.getEmail(),
                u.getTenantId(), u.getStatus(), u.getUserType(), u.getCreateTime(), roles);
    }
}

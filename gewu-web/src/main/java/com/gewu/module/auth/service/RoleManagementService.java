package com.gewu.module.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.auth.entity.SysModule;
import com.gewu.module.auth.entity.SysPermission;
import com.gewu.module.auth.entity.SysRole;
import com.gewu.module.auth.entity.SysRolePermission;
import com.gewu.module.auth.entity.SysUserRole;
import com.gewu.module.auth.mapper.SysPermissionMapper;
import com.gewu.module.auth.mapper.SysRoleMapper;
import com.gewu.module.auth.mapper.SysRolePermissionMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import com.gewu.module.auth.mapper.SysModuleMapper;
import com.gewu.module.billing.service.TenantResolverService;
import com.gewu.module.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 角色与权限点配置（V3.0.0 R4.5/T4.5.2）——标准企业级 RBAC 管理面。
 *
 * <p>平台内置共享角色（tenant_id NULL：ADMIN/TENANT_ADMIN/USER）只读；
 * 自定义角色归属创建租户，租户管理员仅可见/可管本租户自定义角色。
 * 权限点注册表（sys_permission）为分配候选全集；变更经既有登录链路即时生效
 * （CustomUserDetailsService 每次认证查库，无缓存）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoleManagementService {

    private final SysRoleMapper roleMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysRolePermissionMapper rolePermissionMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysModuleMapper moduleMapper;
    private final TenantResolverService tenantResolverService;
    private final UserMapper userMapper;

    /** 角色可见视图：permissions 为权限点 code 集合 */
    public record RoleView(Long id, String code, String name, String description,
                           Long tenantId, List<String> permissions, boolean builtin) {}

    public List<RoleView> list(boolean platformAdmin, long currentTenantId) {
        List<SysRole> roles = roleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .orderByAsc(SysRole::getId));
        return roles.stream()
                .filter(r -> platformAdmin || r.getTenantId() == null
                        || r.getTenantId().equals(currentTenantId))
                .map(this::toView).toList();
    }

    public List<SysPermission> listPermissions() {
        return permissionMapper.selectList(new LambdaQueryWrapper<SysPermission>()
                .orderByAsc(SysPermission::getCode));
    }

    @Transactional
    public RoleView create(String code, String name, String description, List<Long> permissionIds) {
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw new BizException(400, "角色 code 与名称不能为空");
        }
        var existing = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getCode, code.trim()).last("LIMIT 1"));
        if (existing != null) {
            throw new BizException(400, "角色 code 已存在: " + code);
        }
        SysRole role = new SysRole();
        role.setCode(code.trim());
        role.setName(name.trim());
        role.setDescription(description);
        long tenantId = TenantContext.getOrDefault();
        role.setTenantId(tenantId > 0 ? tenantId : null);
        role.setCreateTime(LocalDateTime.now());
        roleMapper.insert(role);
        replacePermissions(role.getId(), permissionIds);
        return toView(role);
    }

    /**
     * R4.7 角色分级授权：角色权限配置的授予边界（不越权授予原则）。
     *
     * <ul>
     *   <li>平台管理员（settings:manage）：无限制；</li>
     *   <li>租户管理员（TENANT_ADMIN 角色）：可配置「全部租户适用」的权限点——
     *       即平台专属模块（租户管理/链路回放/评测/平台设置）聚合之外的全部；</li>
     *   <li>其余（含租户/自定义角色持有者）：仅可授予自己持有的权限点（自有边界）。</li>
     * </ul>
     */
    public void enforceGrantBoundary(String username, List<Long> permissionIds) {
        if (permissionIds == null || permissionIds.isEmpty()) {
            return;
        }
        if (platformAdmin()) {
            return;
        }
        boolean tenantAdmin = tenantResolverService != null
                && tenantResolverService.rolesOf(username).contains("TENANT_ADMIN");
        Set<String> allowed;
        if (tenantAdmin) {
            // 全部租户适用 = 全部权限点 − 平台专属模块聚合
            Set<String> all = new HashSet<>(permissionMapper.selectList(null)
                    .stream().map(SysPermission::getCode).toList());
            for (SysModule m : moduleMapper.selectList(new LambdaQueryWrapper<SysModule>()
                    .eq(SysModule::getPlatformOnly, 1))) {
                if (m.getPermissionCodes() == null || m.getPermissionCodes().isBlank()) {
                    continue;
                }
                Arrays.stream(m.getPermissionCodes().split(","))
                        .map(String::trim).forEach(all::remove);
            }
            allowed = all;
        } else {
            var user = userMapper.selectOne(new LambdaQueryWrapper<com.gewu.module.user.entity.User>()
                    .eq(com.gewu.module.user.entity.User::getUsername, username).last("LIMIT 1"));
            allowed = user == null ? Set.of()
                    : new HashSet<>(permissionMapper.selectCodesByUserId(user.getId()));
        }
        Set<Long> pidToCode = new HashSet<>();
        for (SysPermission p : permissionMapper.selectList(null)) {
            if (permissionIds.contains(p.getId()) && !allowed.contains(p.getCode())) {
                pidToCode.add(p.getId());
            }
        }
        if (!pidToCode.isEmpty()) {
            throw new BizException(403, "包含超出自身权限边界的权限点，无法授予："
                    + pidToCode.stream().map(String::valueOf).toList());
        }
    }

    private boolean platformAdmin() {
        var auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "settings:manage".equals(a.getAuthority()));
    }

    @Transactional
    public RoleView update(Long roleId, String name, String description, List<Long> permissionIds) {
        SysRole role = mustGetEditableForUpdate(roleId);
        if (name != null && !name.isBlank()) {
            role.setName(name.trim());
        }
        role.setDescription(description);
        roleMapper.updateById(role);
        if (permissionIds != null) {
            replacePermissions(roleId, permissionIds);
        }
        return toView(role);
    }

    @Transactional
    public void delete(Long roleId) {
        mustGetCustom(roleId);
        Long bound = userRoleMapper.selectCount(new LambdaQueryWrapper<SysUserRole>()
                .eq(SysUserRole::getRoleId, roleId));
        if (bound > 0) {
            throw new BizException(400, "角色仍有 " + bound + " 个用户绑定，请先解除分配");
        }
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, roleId));
        roleMapper.deleteById(roleId);
    }

    /** 重设角色权限点集（全量替换；权限点必须已注册） */
    private void replacePermissions(Long roleId, List<Long> permissionIds) {
        if (permissionIds != null && !permissionIds.isEmpty()) {
            Set<Long> known = new HashSet<>(permissionMapper.selectList(null)
                    .stream().map(SysPermission::getId).toList());
            for (Long pid : permissionIds) {
                if (!known.contains(pid)) {
                    throw new BizException(400, "权限点不存在: " + pid);
                }
            }
        }
        rolePermissionMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, roleId));
        if (permissionIds != null) {
            for (Long pid : permissionIds) {
                SysRolePermission rp = new SysRolePermission();
                rp.setRoleId(roleId);
                rp.setPermissionId(pid);
                rp.setCreateTime(LocalDateTime.now());
                rolePermissionMapper.insert(rp);
            }
        }
    }

    /**
     * V3.0.0：内置角色（tenant_id NULL）由平台管理员可配置（权限点/名称/描述）——
     * 名单外用户仍只读；自定义角色维持租户归属校验。删除仍仅限自定义角色（mustGetCustom）。
     */
    private SysRole mustGetEditableForUpdate(Long roleId) {
        SysRole role = roleMapper.selectById(roleId);
        if (role == null) {
            throw new BizException(404, "角色不存在: " + roleId);
        }
        if (role.getTenantId() == null) {
            if (!platformAdmin()) {
                throw new BizException(403, "平台内置角色仅平台管理员可配置");
            }
            return role;
        }
        long currentTenantId = TenantContext.getOrDefault();
        if (currentTenantId > 0 && !role.getTenantId().equals(currentTenantId)) {
            throw new BizException(403, "无权操作其他租户的自定义角色");
        }
        return role;
    }

    private SysRole mustGetCustom(Long roleId) {
        SysRole role = roleMapper.selectById(roleId);
        if (role == null) {
            throw new BizException(404, "角色不存在: " + roleId);
        }
        if (role.getTenantId() == null) {
            throw new BizException(403, "平台内置角色只读");
        }
        long currentTenantId = TenantContext.getOrDefault();
        if (currentTenantId > 0 && !role.getTenantId().equals(currentTenantId)) {
            throw new BizException(403, "无权操作其他租户的自定义角色");
        }
        return role;
    }

    private RoleView toView(SysRole role) {
        Set<Long> pids = new HashSet<>(rolePermissionMapper.selectList(
                        new LambdaQueryWrapper<SysRolePermission>()
                                .eq(SysRolePermission::getRoleId, role.getId()))
                .stream().map(SysRolePermission::getPermissionId).toList());
        List<String> perms = permissionMapper.selectList(null).stream()
                .filter(p -> pids.contains(p.getId()))
                .map(SysPermission::getCode).toList();
        return new RoleView(role.getId(), role.getCode(), role.getName(), role.getDescription(),
                role.getTenantId(), perms, role.getTenantId() == null);
    }
}

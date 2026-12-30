package com.gewu.module.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.auth.entity.SysPermission;
import com.gewu.module.auth.entity.SysRole;
import com.gewu.module.auth.entity.SysRolePermission;
import com.gewu.module.auth.entity.SysUserRole;
import com.gewu.module.auth.mapper.SysPermissionMapper;
import com.gewu.module.auth.mapper.SysRoleMapper;
import com.gewu.module.auth.mapper.SysRolePermissionMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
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

    @Transactional
    public RoleView update(Long roleId, String name, String description, List<Long> permissionIds) {
        SysRole role = mustGetCustom(roleId);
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

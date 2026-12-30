package com.gewu.module.auth.controller;

import com.gewu.common.R;
import com.gewu.module.auth.service.RoleManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 角色与权限点配置端点（V3.0.0 R4.5/T4.5.2）——settings:manage ∨ tenant:role:manage。
 * 平台内置共享角色只读；自定义角色租户管理员仅本租户。
 */
@RestController
@RequestMapping("/api/roles")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:role:manage')")
public class RoleAdminController {

    private final RoleManagementService roleService;

    private String callerUsername() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : null;
    }

    private boolean platformAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "settings:manage".equals(a.getAuthority()));
    }

    @GetMapping
    public R<List<RoleManagementService.RoleView>> list() {
        Long ctx = com.gewu.infrastructure.tenant.TenantContext.get();
        long tid = (ctx != null && ctx > 0) ? ctx
                : com.gewu.module.billing.service.TenantResolverService.DEFAULT_TENANT_ID;
        return R.success(roleService.list(platformAdmin(), tid));
    }

    /** 权限点全集（分配勾选候选；即「菜单/功能可见性」的数据源） */
    @GetMapping("/permissions")
    public R<List<Map<String, Object>>> permissions() {
        return R.success(roleService.listPermissions().stream()
                .map(p -> Map.<String, Object>of(
                        "id", p.getId(), "code", p.getCode(),
                        "name", p.getName() == null ? "" : p.getName(),
                        "urlPattern", p.getUrlPattern() == null ? "" : p.getUrlPattern()))
                .toList());
    }

    @PostMapping
    public R<RoleManagementService.RoleView> create(@RequestBody Map<String, Object> body) {
        String caller = callerUsername();
        List<Long> permissionIds = body.get("permissionIds") == null ? List.of()
                : ((List<?>) body.get("permissionIds")).stream()
                        .map(x -> Long.valueOf(String.valueOf(x))).toList();
        roleService.enforceGrantBoundary(caller, permissionIds);
        return R.success(roleService.create(
                (String) body.get("code"),
                (String) body.get("name"),
                (String) body.get("description"),
                permissionIds));
    }

    @PutMapping("/{id}")
    public R<RoleManagementService.RoleView> update(@PathVariable Long id,
                                                    @RequestBody Map<String, Object> body) {
        String caller = callerUsername();
        List<Long> permissionIds = body.get("permissionIds") == null ? null
                : ((List<?>) body.get("permissionIds")).stream()
                        .map(x -> Long.valueOf(String.valueOf(x))).toList();
        if (permissionIds != null) {
            roleService.enforceGrantBoundary(caller, permissionIds);
        }
        return R.success(roleService.update(id,
                (String) body.get("name"),
                (String) body.get("description"),
                permissionIds));
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        roleService.delete(id);
        return R.success(null);
    }
}

package com.gewu.module.user.controller;

import com.gewu.common.R;
import com.gewu.module.auth.service.RoleManagementService;
import com.gewu.module.billing.service.TenantResolverService;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.user.service.MemberManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 租户成员管理端点（V3.0.0 R4.5/T4.5.1）——settings:manage ∨ tenant:members:manage。
 * 平台管理员可跨租户（tenantId 参数）；租户管理员强制本租户（传入参数被覆盖）。
 */
@RestController
@RequestMapping("/api/user/members")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:members:manage')")
public class MemberAdminController {

    private final MemberManagementService memberService;
    private final AuditService auditService;

    private boolean platformAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "settings:manage".equals(a.getAuthority()));
    }

    private long resolveTenantId(Long requested) {
        if (platformAdmin() && requested != null && requested > 0) {
            return requested;
        }
        Long ctx = TenantContext.get();
        return (ctx != null && ctx > 0) ? ctx : TenantResolverService.DEFAULT_TENANT_ID;
    }

    @GetMapping
    public R<List<MemberManagementService.MemberView>> list(
            @RequestParam(required = false) Long tenantId) {
        // V3.0.0 用户账号管理：平台管理员不带 tenantId 且未进入租户视角 → 全量用户；否则按租户
        if (platformAdmin() && tenantId == null
                && (com.gewu.infrastructure.tenant.TenantContext.get() == null
                    || com.gewu.infrastructure.tenant.TenantContext.get() <= 0)) {
            return R.success(memberService.listAll());
        }
        return R.success(memberService.list(resolveTenantId(tenantId)));
    }

    @PostMapping
    public R<MemberManagementService.MemberView> create(@RequestBody Map<String, Object> body) {
        long tenantId = resolveTenantId(body.get("tenantId") == null ? null
                : Long.valueOf(String.valueOf(body.get("tenantId"))));
        List<Long> roleIds = body.get("roleIds") == null ? List.of()
                : ((List<?>) body.get("roleIds")).stream()
                        .map(x -> Long.valueOf(String.valueOf(x))).toList();
        MemberManagementService.MemberView view = memberService.create(
                tenantId,
                (String) body.get("username"),
                (String) body.get("nickname"),
                (String) body.get("email"),
                (String) body.get("password"),
                roleIds);
        auditService.record("member.create", "user", String.valueOf(view.id()),
                Map.of("username", String.valueOf(view.username()),
                        "tenantId", String.valueOf(tenantId)), true);
        return R.success(view);
    }

    @PostMapping("/{id}/enable")
    public R<Void> enable(@PathVariable Long id) {
        memberService.setStatus(id, true);
        auditService.record("member.status", "user", String.valueOf(id), Map.of("enabled", "true"), true);
        return R.success(null);
    }

    @PostMapping("/{id}/disable")
    public R<Void> disable(@PathVariable Long id) {
        memberService.setStatus(id, false);
        auditService.record("member.status", "user", String.valueOf(id), Map.of("enabled", "false"), true);
        return R.success(null);
    }

    @PostMapping("/{id}/reset-password")
    public R<Void> resetPassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        memberService.resetPassword(id, body != null ? body.get("password") : null);
        auditService.record("member.reset_password", "user", String.valueOf(id), Map.of(), true);
        return R.success(null);
    }

    @PutMapping("/{id}/roles")
    public R<Void> assignRoles(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        List<Long> roleIds = body.get("roleIds") == null ? List.of()
                : ((List<?>) body.get("roleIds")).stream()
                        .map(x -> Long.valueOf(String.valueOf(x))).toList();
        // 归属校验在服务层（成员租户判定 + 可分配角色集按成员租户解析）
        memberService.assignRolesChecked(id, TenantContext.getOrDefault(), platformAdmin(), roleIds);
        auditService.record("member.assign_roles", "user", String.valueOf(id),
                Map.of("roleIds", String.valueOf(roleIds)), true);
        return R.success(null);
    }
}

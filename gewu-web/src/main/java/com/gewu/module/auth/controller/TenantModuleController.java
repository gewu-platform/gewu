package com.gewu.module.auth.controller;

import com.gewu.common.R;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.auth.service.TenantModuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 租户模块开通端点（V3.0.0 R4.6）——settings:manage ∨ tenant:module:manage。
 * 平台管理员可管任意租户（tenantId 参数）与平台专属模块；租户管理员仅本租户非平台专属模块。
 */
@RestController
@RequestMapping("/api/tenant-modules")
@RequiredArgsConstructor
@PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:module:manage')")
public class TenantModuleController {

    private final TenantModuleService moduleService;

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
        return (ctx != null && ctx > 0) ? ctx : 1L;
    }

    /** 模块目录 + 指定租户开通状态 */
    @GetMapping
    public R<Map<String, Object>> catalog(@RequestParam(required = false) Long tenantId) {
        long tid = resolveTenantId(tenantId);
        return R.success(Map.of("tenantId", tid, "modules", moduleService.catalog(tid)));
    }

    /** 开通/关闭模块 */
    @PostMapping("/{code}/{action}")
    public R<Void> toggle(@PathVariable String code, @PathVariable String action,
                          @RequestParam(required = false) Long tenantId) {
        if (!"enable".equals(action) && !"disable".equals(action)) {
            return R.error(400, "action 仅支持 enable | disable");
        }
        moduleService.setModule(resolveTenantId(tenantId), code, "enable".equals(action), platformAdmin());
        return R.success(null);
    }
}

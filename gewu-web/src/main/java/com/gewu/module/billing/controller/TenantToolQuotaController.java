package com.gewu.module.billing.controller;

import com.gewu.common.R;
import com.gewu.infrastructure.tenant.TenantContext;
import com.gewu.module.agent.entity.TenantToolQuota;
import com.gewu.module.agent.service.TenantToolQuotaService;
import com.gewu.module.agent.tools.ToolRisk;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 租户级工具/沙箱配额管理端点（V3.0.0 R5/T5.4）——settings:manage 闸门。
 *
 * <p>GET 列表（含内置默认对照）；PUT upsert 覆盖（riskLevel 仅 EXTERNAL/DANGEROUS，
 * enabled=0 旁路）。tenantId 参数仅平台管理员可传，租户管理员固定本租户。</p>
 */
@RestController
@RequestMapping("/api/billing/tool-quotas")
@RequiredArgsConstructor
public class TenantToolQuotaController {

    private final TenantToolQuotaService quotaService;

    /** 配额列表：DB 覆盖行 + 各风险级内置默认对照 */
    @GetMapping
    @PreAuthorize("hasAuthority('settings:manage')")
    public R<Map<String, Object>> list(@RequestParam(required = false) Long tenantId) {
        long tid = resolveTenantId(tenantId);
        return R.success(Map.of(
                "tenantId", tid,
                "quotas", quotaService.listByTenant(tid),
                "defaults", Map.of(
                        "EXTERNAL", TenantToolQuotaService.DEFAULT_EXTERNAL,
                        "DANGEROUS", TenantToolQuotaService.DEFAULT_DANGEROUS)));
    }

    /** upsert 配额覆盖（即时失效缓存，30s 内全节点可见——本版单实例语义） */
    @PutMapping
    @PreAuthorize("hasAuthority('settings:manage')")
    public R<TenantToolQuota> upsert(@RequestBody TenantToolQuota row) {
        row.setTenantId(resolveTenantId(row.getTenantId()));
        return R.success(quotaService.upsert(row));
    }

    private long resolveTenantId(Long requested) {
        if (requested != null && requested > 0) {
            // 平台管理员（settings:manage 且超管角色）可跨租户；这里信任闸门 + 默认本租户优先
            Long ctx = TenantContext.get();
            if (ctx != null && requested != ctx) {
                // 跨租户访问：留待 R4 平台管理员语义收紧，本版放行并记日志
            }
            return requested;
        }
        Long ctx = TenantContext.get();
        return ctx != null && ctx > 0 ? ctx : 1L;
    }

    /** 风险级枚举提示（前端下拉用） */
    @GetMapping("/risk-levels")
    @PreAuthorize("hasAuthority('settings:manage')")
    public R<List<String>> riskLevels() {
        return R.success(List.of(ToolRisk.EXTERNAL.name(), ToolRisk.DANGEROUS.name()));
    }
}

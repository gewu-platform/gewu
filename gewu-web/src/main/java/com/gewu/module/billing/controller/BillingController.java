package com.gewu.module.billing.controller;

import com.gewu.common.R;
import com.gewu.module.billing.entity.BillingRecord;
import com.gewu.module.billing.entity.TenantBalance;
import com.gewu.module.billing.service.TenantBillingService;
import com.gewu.module.monitor.service.UsageQuotaService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 计费管理（V3.0.0 R1 T1.2/T1.3）。
 * 余额查询（登录用户查自己租户）；充值/流水（ADMIN，settings:manage）。
 */
@RestController
@RequestMapping("/api/billing")
@RequiredArgsConstructor
public class BillingController {

    private final TenantBillingService billingService;
    private final UsageQuotaService usageQuotaService;
    // V3.0.0 R4 T4.2：计费管理视图
    private final com.gewu.module.billing.service.BillingStatsService statsService;

    /** 当前租户余额（登录用户） */
    @GetMapping("/balance")
    public R<Map<String, Object>> balance() {
        long tenantId = billingService.currentTenantId();
        TenantBalance b = billingService.ensureBalance(tenantId);
        return R.success(Map.of(
                "tenantId", tenantId,
                "balance", b.getBalance(),
                "totalCharged", b.getTotalCharged(),
                "totalSpent", b.getTotalSpent()));
    }

    /** 充值（仅 ADMIN；入审计） */
    @PostMapping("/recharge")
    @PreAuthorize("hasAuthority('settings:manage')")  // 平台级动作：给租户充值仅平台管理员
    public R<Map<String, Object>> recharge(@RequestBody Map<String, Object> body) {
        long tenantId = billingService.currentTenantId();
        BigDecimal amount = body.get("amount") != null ? new BigDecimal(String.valueOf(body.get("amount"))) : null;
        String note = body.get("note") != null ? String.valueOf(body.get("note")) : null;
        BigDecimal balance = billingService.recharge(tenantId, amount, note);
        return R.success(Map.of("tenantId", tenantId, "balance", balance));
    }

    /** 计费流水（仅 ADMIN；对账/审计） */
    @GetMapping("/records")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:billing:manage')")
    public R<List<BillingRecord>> records(@RequestParam(defaultValue = "50") int limit) {
        long tenantId = billingService.currentTenantId();
        return R.success(billingService.records(tenantId, Math.min(limit, 200)));
    }

    /** V3.0.0 R4 T4.2：按模型统计（近 N 天） */
    @GetMapping("/stats/by-model")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:billing:manage')")
    public R<List<java.util.Map<String, Object>>> statsByModel(@RequestParam(defaultValue = "7") int days) {
        return R.success(statsService.byModel(days));
    }

    /** V3.0.0 R4 T4.2：按日统计（近 N 天） */
    @GetMapping("/stats/by-day")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:billing:manage')")
    public R<List<java.util.Map<String, Object>>> statsByDay(@RequestParam(defaultValue = "7") int days) {
        return R.success(statsService.byDay(days));
    }

    /** V3.0.0 R4 T4.2：待补录价格告警（chat 模型无定价——漏计费风险清单） */
    @GetMapping("/pricing-alerts")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:billing:manage')")
    public R<List<java.util.Map<String, Object>>> pricingAlerts() {
        return R.success(statsService.pricingAlerts());
    }

    /**
     * V3.0.1 B4.4：Admin 概览角标数据源——兑底价计费次数（审计事件 billing.fallback_pricing 计数）。
     * 平台管理员（settings:manage）可传 tenantId 过滤（缺省全平台）；
     * 租户侧（tenant:billing:manage）强制本租户（对齐 AuditLogController RBAC 覆写语义，杜绝跨租户读审计计数）。
     */
    @GetMapping("/stats/fallback-pricing")
    @PreAuthorize("hasAnyAuthority('settings:manage', 'tenant:billing:manage')")
    public R<java.util.Map<String, Object>> fallbackPricingCount(
            @RequestParam(required = false) Long tenantId,
            @RequestParam(defaultValue = "7") int days) {
        boolean platformAdmin = org.springframework.security.core.context.SecurityContextHolder.getContext()
                .getAuthentication() != null
                && org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                        .getAuthorities().stream().anyMatch(a -> "settings:manage".equals(a.getAuthority()));
        if (!platformAdmin) {
            Long ctx = com.gewu.infrastructure.tenant.TenantContext.get();
            tenantId = (ctx != null && ctx > 0) ? ctx
                    : Long.valueOf(com.gewu.module.billing.service.TenantResolverService.DEFAULT_TENANT_ID);
        }
        return R.success(statsService.fallbackPricingCount(tenantId, days));
    }
}

package com.gewu.module.billing.controller;

import com.gewu.common.R;
import com.gewu.module.billing.entity.Tenant;
import com.gewu.module.billing.service.TenantAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 租户管理（V3.0.0 R4 T4.1，平台 ADMIN：settings:manage）。
 * 建租户/启停/充值——一人一租户起步，成员管理在 T4.1 后续展开。
 */
@RestController
@RequestMapping("/api/billing/tenants")
@PreAuthorize("hasAuthority('settings:manage')")
@RequiredArgsConstructor
public class TenantAdminController {

    private final TenantAdminService tenantAdminService;

    @GetMapping
    public R<List<Map<String, Object>>> list() {
        return R.success(tenantAdminService.listWithBalance());
    }

    @PostMapping
    public R<Map<String, Object>> create(@RequestBody Map<String, String> body) {
        Tenant t = tenantAdminService.create(body.get("name"));
        // V3.0.0：建租户自动创建主账号——明文初始口令仅此一次透出给平台管理员
        TenantAdminService.PrimaryAccount account = tenantAdminService.lastPrimaryAccount();
        return R.success(Map.of(
                "tenant", t,
                "primaryAccount", account == null ? Map.of() : Map.of("username", account.username(), "password", account.password())));
    }

    @PostMapping("/{id}/status")
    public R<Void> setStatus(@PathVariable Long id, @RequestBody Map<String, String> body) {
        tenantAdminService.setStatus(id, body.get("status"));
        return R.success(null);
    }

    @PostMapping("/{id}/recharge")
    public R<BigDecimal> recharge(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        BigDecimal amount = body.get("amount") != null ? new BigDecimal(String.valueOf(body.get("amount"))) : null;
        String note = body.get("note") != null ? String.valueOf(body.get("note")) : null;
        return R.success(tenantAdminService.recharge(id, amount, note));
    }
}

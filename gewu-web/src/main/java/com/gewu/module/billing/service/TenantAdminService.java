package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.entity.Tenant;
import com.gewu.module.billing.mapper.TenantMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 租户管理（V3.0.0 R4 T4.1，平台 ADMIN）：建租户/启停/充值配额。
 * 首版"一人一租户"，此服务是平台管理面的写入口（复用 TenantBillingService.recharge 走审计）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantAdminService {

    private final TenantMapper tenantMapper;
    private final TenantBillingService billingService;
    private final com.gewu.module.auth.service.TenantModuleService tenantModuleService;
    private final AuditService auditService;

    /** 建租户（名唯一）；初始化余额行（0 元） */
    @Transactional
    public Tenant create(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "租户名必填");
        }
        Long dup = tenantMapper.selectCount(new LambdaQueryWrapper<Tenant>().eq(Tenant::getName, name.trim()));
        if (dup > 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "租户名已存在: " + name);
        }
        Tenant t = new Tenant();
        t.setName(name.trim());
        t.setStatus("active");
        t.setPlan("standard");
        tenantMapper.insert(t);
        billingService.ensureBalance(t.getId());
        // V3.0.0 R4.6：租户创建默认开通基础菜单模块集（对话/知识库/Prompt/监控/Agent/模型/工作流/调度/Bot/企业化管理）
        tenantModuleService.ensureDefaults(t.getId());
        auditService.record("billing.tenant_create", "tenant", String.valueOf(t.getId()),
                java.util.Map.of("name", t.getName()), true);
        log.info("[R4] 租户创建: id={}, name={}", t.getId(), t.getName());
        return t;
    }

    /** 启停（disabled 拒绝受理：TenantResolverService.assertActive） */
    @Transactional
    public void setStatus(Long tenantId, String status) {
        if (!"active".equals(status) && !"disabled".equals(status)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "status 必须为 active/disabled");
        }
        Tenant t = tenantMapper.selectById(tenantId);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "租户不存在: " + tenantId);
        }
        t.setStatus(status);
        tenantMapper.updateById(t);
        auditService.record("billing.tenant_status", "tenant", String.valueOf(tenantId),
                java.util.Map.of("status", status), true);
        log.info("[R4] 租户 {} 状态: {}", tenantId, status);
    }

    /** 租户清单（含余额概览） */
    public List<java.util.Map<String, Object>> listWithBalance() {
        List<Tenant> tenants = tenantMapper.selectList(new LambdaQueryWrapper<Tenant>()
                .orderByAsc(Tenant::getId));
        return tenants.stream().map(t -> {
            var b = billingService.ensureBalance(t.getId());
            java.util.Map<String, Object> m = new java.util.HashMap<>();
            m.put("id", t.getId());
            m.put("name", t.getName());
            m.put("status", t.getStatus());
            m.put("plan", t.getPlan());
            m.put("balance", b.getBalance());
            m.put("totalCharged", b.getTotalCharged());
            m.put("totalSpent", b.getTotalSpent());
            return m;
        }).toList();
    }

    /** 充值（复用 TenantBillingService.recharge：审计在底层） */
    @Transactional
    public BigDecimal recharge(Long tenantId, BigDecimal amount, String note) {
        Tenant t = tenantMapper.selectById(tenantId);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "租户不存在: " + tenantId);
        }
        return billingService.recharge(tenantId, amount, note);
    }
}

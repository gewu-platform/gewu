package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.billing.entity.BillingRecord;
import com.gewu.module.billing.entity.TenantBalance;
import com.gewu.module.billing.mapper.BillingRecordMapper;
import com.gewu.module.billing.mapper.TenantBalanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 租户计费服务（V3.0.0 R1 T1.2/T1.3）：
 *
 * <p>余额模型：{@link TenantBalance}（余额 + 累计两列对账）；扣减走条件 UPDATE（balance >= cost 才扣）
 * 防并发负余额——预检（受理时）与扣减（done 后）间的余额消耗竞态由此收敛，不做预扣-结算两段式（PLAN 取舍）。</p>
 *
 * <p>幂等：{@link BillingRecord#usageId} 唯一约束——同 usage 重复扣减被 DB 拒绝（DuplicateKey 静默跳过），
 * 防 token_usage.cost 历史字段与计费链路双重记账（PLAN T1.2 复核）。</p>
 *
 * <p>首版单租户：tenant_id 恒 = 默认租户 1（R2 多租户落地后按请求上下文解析）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantBillingService {

    /** 首版默认租户（R2 多租户前恒定） */
    public static final long DEFAULT_TENANT_ID = 1L;

    private final TenantBalanceMapper balanceMapper;
    private final BillingRecordMapper recordMapper;
    private final AuditService auditService;
    // V3.0.1 B4.4：兑底价判定——查 llm_model 是否配置定价（无配置 = 计费走默认兑底价路径）
    private final com.gewu.module.setting.mapper.LlmModelMapper llmModelMapper;

    /** 计费流水倒序（对账） */
    public List<BillingRecord> records(long tenantId, int limit) {
        return recordMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BillingRecord>()
                .eq(BillingRecord::getTenantId, tenantId)
                .orderByDesc(BillingRecord::getCreateTime)
                .last("LIMIT " + limit));
    }

    /** 默认租户 id（R2 前恒定；后续从请求上下文/租户解析器取） */
    public long currentTenantId() {
        // V3.0.0 冒烟实证修复：扣减归属取当前租户上下文（Bot/异步链路已按 R5 T5.2 显式快照传递，
        // 同步链路由 TenantContextFilter 设定）；未设时回退默认租户（后台旁路语义不变）
        Long t = com.gewu.infrastructure.tenant.TenantContext.get();
        return (t != null && t > 0) ? t : DEFAULT_TENANT_ID;
    }

    /** 余额行（不存在则初始化 0） */
    public TenantBalance ensureBalance(long tenantId) {
        TenantBalance b = balanceMapper.selectOne(new LambdaQueryWrapper<TenantBalance>()
                .eq(TenantBalance::getTenantId, tenantId));
        if (b != null) {
            return b;
        }
        TenantBalance created = new TenantBalance();
        created.setTenantId(tenantId);
        try {
            balanceMapper.insert(created);
        } catch (DuplicateKeyException e) {
            // 并发初始化：重读
            return balanceMapper.selectOne(new LambdaQueryWrapper<TenantBalance>()
                    .eq(TenantBalance::getTenantId, tenantId));
        }
        return created;
    }

    /** 预检（受理时）：余额 <= 0 拒绝并提示充值（PLAN T1.3） */
    public void precheck(long tenantId) {
        TenantBalance b = ensureBalance(tenantId);
        if (b.getBalance().signum() <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(),
                    "账户余额不足（余额 " + b.getBalance().setScale(2, RoundingMode.HALF_UP) + " 元），请充值后使用");
        }
    }

    /**
     * 充值（管理员操作，入审计）。
     */
    @Transactional
    public BigDecimal recharge(long tenantId, BigDecimal amount, String note) {
        if (amount == null || amount.signum() <= 0) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "充值金额必须为正数");
        }
        ensureBalance(tenantId);
        // 条件 UPDATE 原子累加
        balanceMapper.update(null, new LambdaUpdateWrapper<TenantBalance>()
                .eq(TenantBalance::getTenantId, tenantId)
                .setSql("balance = balance + " + amount.toPlainString())
                .setSql("total_charged = total_charged + " + amount.toPlainString())
                .setSql("update_time = CURRENT_TIMESTAMP"));
        recordEntry(tenantId, null, amount, "recharge", note);
        auditService.record("billing.recharge", "tenant_balance", String.valueOf(tenantId),
                java.util.Map.of("amount", amount, "note", note == null ? "" : note), true);
        log.info("[R1] 租户 {} 充值 {} 元", tenantId, amount);
        return ensureBalance(tenantId).getBalance();
    }

    private void recordEntry(long tenantId, Long usageId, BigDecimal amount, String kind, String note) {
        BillingRecord rec = new BillingRecord();
        rec.setTenantId(tenantId);
        rec.setUsageId(usageId);
        rec.setCost(amount);
        rec.setKind(kind);
        rec.setNote(note);
        try {
            recordMapper.insert(rec);
        } catch (DuplicateKeyException e) {
            log.info("[R1] 流水重复（幂等跳过）：usage={}", usageId);
        }
    }

    /**
     * 后扣（流式 done 后按实际 usage；幂等键 usageId）。
     * 返回本次扣减额；重复扣减（同 usageId）返回 BigDecimal.ZERO 并跳过。
     */
    @Transactional
    public BigDecimal chargeUsage(long tenantId, Long usageId, String runId, String modelRef,
                                  int inputTokens, int outputTokens, BigDecimal cost, String note) {
        if (cost == null || cost.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        ensureBalance(tenantId);
        BillingRecord rec = new BillingRecord();
        rec.setUsageId(usageId);
        rec.setTenantId(tenantId);
        rec.setRunId(runId);
        rec.setModelRef(modelRef);
        rec.setInputTokens(inputTokens);
        rec.setOutputTokens(outputTokens);
        rec.setCost(cost.setScale(6, RoundingMode.HALF_UP));
        rec.setKind("charge");
        rec.setNote(note);
        try {
            recordMapper.insert(rec);
        } catch (DuplicateKeyException e) {
            log.info("[R1] usage {} 已计费（幂等跳过）", usageId);
            return BigDecimal.ZERO;
        }
        // 条件 UPDATE：balance >= cost 才扣——余额不足时扣减失败（并发兜底；预检挡大部分）
        int updated = balanceMapper.update(null, new LambdaUpdateWrapper<TenantBalance>()
                .eq(TenantBalance::getTenantId, tenantId)
                .ge(TenantBalance::getBalance, cost)
                .setSql("balance = balance - " + cost.toPlainString())
                .setSql("total_spent = total_spent + " + cost.toPlainString())
                .setSql("update_time = CURRENT_TIMESTAMP"));
        if (updated == 0) {
            // 余额不足：流水留档为欠费（审计可见），余额不变——PLAN 取舍"不做透支"
            rec.setNote((note == null ? "" : note + " ") + "[余额不足未扣]");
            recordMapper.updateById(rec);
            log.warn("[R1] 租户 {} 余额不足以扣减 {}（usage {}）——已留档", tenantId, cost, usageId);
            return BigDecimal.ZERO;
        }
        // V3.0.1 B4.4：兑底价计费审计打标（pricing-alerts 通知化——防漏计费模型静默存在）
        recordFallbackPricingAudit(tenantId, usageId, modelRef, cost);
        return cost;
    }

    /**
     * V3.0.1 B4.4：兑底价计费发生（该模型无配置定价 → PricingResolver 默认价路径）时
     * 写审计事件 {@code billing.fallback_pricing}——Admin 概览角标数据源。
     * 审计是旁路：失败只 WARN 不阻断计费主链路。
     */
    private void recordFallbackPricingAudit(long tenantId, Long usageId, String modelRef, BigDecimal cost) {
        try {
            boolean configured = false;
            if (modelRef != null && !modelRef.isBlank()) {
                com.gewu.module.setting.entity.LlmModel m = llmModelMapper.selectOne(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.gewu.module.setting.entity.LlmModel>()
                                .eq(com.gewu.module.setting.entity.LlmModel::getModelRef, modelRef)
                                .last("LIMIT 1"));
                configured = m != null && m.getPricing() != null && !m.getPricing().isBlank()
                        && !"null".equals(m.getPricing());
            }
            if (!configured) {
                auditService.record("billing.fallback_pricing", "billing_record", String.valueOf(usageId),
                        java.util.Map.of("tenantId", tenantId,
                                "modelRef", modelRef == null ? "" : modelRef,
                                "cost", cost.toPlainString()), true);
            }
        } catch (Exception e) {
            log.warn("[B4.4] 兑底价计费审计失败（不阻断计费）：{}", e.getMessage());
        }
    }
}

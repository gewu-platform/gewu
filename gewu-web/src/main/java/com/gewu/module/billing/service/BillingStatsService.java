package com.gewu.module.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.billing.entity.BillingRecord;
import com.gewu.module.billing.mapper.BillingRecordMapper;
import com.gewu.module.setting.entity.LlmModel;
import com.gewu.module.setting.mapper.LlmModelMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 计费管理视图（V3.0.0 R4 T4.2）：按模型/时段统计 + 待补录价格告警。
 * 聚合在应用层（流水量级小），避免为报表引入 SQL。
 */
@Service
@RequiredArgsConstructor
public class BillingStatsService {

    private final BillingRecordMapper recordMapper;
    private final LlmModelMapper llmModelMapper;
    // V3.0.1 B4.4：兑底价计费角标计数（audit_log 全量表读）
    private final com.gewu.module.audit.mapper.AuditLogMapper auditLogMapper;

    /** 按模型统计（近 N 天 charge 流水）：{modelRef, calls, inputTokens, outputTokens, cost} */
    public List<Map<String, Object>> byModel(int days) {
        List<BillingRecord> rows = recent(days);
        Map<String, Map<String, Object>> agg = new LinkedHashMap<>();
        for (BillingRecord r : rows) {
            if (!"charge".equals(r.getKind())) {
                continue;
            }
            String key = r.getModelRef() != null ? r.getModelRef() : "(unknown)";
            Map<String, Object> m = agg.computeIfAbsent(key, k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("modelRef", k);
                x.put("calls", 0);
                x.put("inputTokens", 0);
                x.put("outputTokens", 0);
                x.put("cost", BigDecimal.ZERO);
                return x;
            });
            m.put("calls", (int) m.get("calls") + 1);
            m.put("inputTokens", (int) m.get("inputTokens") + (r.getInputTokens() != null ? r.getInputTokens() : 0));
            m.put("outputTokens", (int) m.get("outputTokens") + (r.getOutputTokens() != null ? r.getOutputTokens() : 0));
            m.put("cost", ((BigDecimal) m.get("cost")).add(r.getCost() != null ? r.getCost() : BigDecimal.ZERO));
        }
        return new ArrayList<>(agg.values());
    }

    /** 按日统计（近 N 天）：{date, calls, cost} */
    public List<Map<String, Object>> byDay(int days) {
        List<BillingRecord> rows = recent(days);
        Map<String, Map<String, Object>> agg = new LinkedHashMap<>();
        for (BillingRecord r : rows) {
            if (!"charge".equals(r.getKind()) || r.getCreateTime() == null) {
                continue;
            }
            String day = r.getCreateTime().toLocalDate().toString();
            Map<String, Object> m = agg.computeIfAbsent(day, k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("date", k);
                x.put("calls", 0);
                x.put("cost", BigDecimal.ZERO);
                return x;
            });
            m.put("calls", (int) m.get("calls") + 1);
            m.put("cost", ((BigDecimal) m.get("cost")).add(r.getCost() != null ? r.getCost() : BigDecimal.ZERO));
        }
        return new ArrayList<>(agg.values());
    }

    /**
     * 待补录价格告警（PLAN T4.2 + T1.1 复核原文"待补录价告警防漏计费"）：
     * chat 模型（llm_model 行 mode=chat 且 status=active）中 pricing 为空者——计费返 0 的漏计费风险清单。
     */
    public List<Map<String, Object>> pricingAlerts() {
        List<LlmModel> models = llmModelMapper.selectList(new LambdaQueryWrapper<LlmModel>()
                .eq(LlmModel::getMode, "chat")
                .eq(LlmModel::getStatus, "active"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (LlmModel m : models) {
            String pricing = m.getPricing();
            if (pricing == null || pricing.isBlank() || "null".equals(pricing)) {
                Map<String, Object> x = new HashMap<>();
                x.put("modelId", m.getId());
                x.put("modelRef", m.getModelRef());
                x.put("displayName", m.getDisplayName());
                x.put("remedy", "POST /api/settings/llm-models/" + m.getId() + "/pricing 补录单价");
                out.add(x);
            }
        }
        return out;
    }

    /**
     * V3.0.1 B4.4：兑底价计费次数（Admin 概览角标数据源）——审计事件 billing.fallback_pricing 计数。
     *
     * @param tenantId 租户过滤（null=全平台，平台管理员视角；audit_log 不在租户行拦截白名单，
     *                 租户侧调用必须显式传入本租户 id，由 Controller 层 RBAC 闸门约束）
     * @param days     统计窗口天数（1~90）
     * @return {count, days, tenantId}
     */
    public Map<String, Object> fallbackPricingCount(Long tenantId, int days) {
        int d = Math.max(1, Math.min(days, 90));
        LambdaQueryWrapper<com.gewu.module.audit.entity.AuditLog> qw =
                new LambdaQueryWrapper<com.gewu.module.audit.entity.AuditLog>()
                        .eq(com.gewu.module.audit.entity.AuditLog::getAction, "billing.fallback_pricing")
                        .ge(com.gewu.module.audit.entity.AuditLog::getCreateTime, LocalDateTime.now().minusDays(d));
        if (tenantId != null && tenantId > 0) {
            qw.eq(com.gewu.module.audit.entity.AuditLog::getTenantId, tenantId);
        }
        Long count = auditLogMapper.selectCount(qw);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", count != null ? count : 0L);
        out.put("days", d);
        out.put("tenantId", tenantId);
        return out;
    }

    private List<BillingRecord> recent(int days) {
        int d = Math.max(1, Math.min(days, 90));
        return recordMapper.selectList(new LambdaQueryWrapper<BillingRecord>()
                .ge(BillingRecord::getCreateTime, LocalDateTime.now().minusDays(d))
                .orderByAsc(BillingRecord::getCreateTime));
    }
}

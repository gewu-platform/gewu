package com.gewu.module.setting.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.setting.entity.LlmModel;
import com.gewu.module.setting.entity.ModelPricing;
import com.gewu.module.setting.mapper.LlmModelMapper;
import com.gewu.module.setting.mapper.ModelPricingMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型定价服务（V3.0.0 R1 T1.1）：调价留档（model_pricing 历史表）+ 读快照刷新（llm_model.pricing）。
 * 计费审计按当时价；生效价 = effective_from <= now 的最新行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelPricingService {

    private final LlmModelMapper llmModelMapper;
    private final ModelPricingMapper pricingMapper;
    private final AuditService auditService;

    /**
     * 调价：写历史行（effective_from=now）+ 刷新 llm_model.pricing 快照。
     * 价格校验：非负；输出价 ≥ 输入价不强制（部分模型输出确实更贵，方向由语义保证）。
     */
    @Transactional
    public ModelPricing setPrice(Long modelId, BigDecimal inputPrice, BigDecimal outputPrice,
                                 BigDecimal cachedInputPrice, String note) {
        LlmModel model = llmModelMapper.selectById(modelId);
        if (model == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "模型不存在: " + modelId);
        }
        if (inputPrice == null || outputPrice == null || inputPrice.signum() < 0 || outputPrice.signum() < 0
                || (cachedInputPrice != null && cachedInputPrice.signum() < 0)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "价格必须为非负数");
        }

        ModelPricing row = new ModelPricing();
        row.setModelId(modelId);
        row.setModelRef(model.getModelRef());
        row.setInputPrice(inputPrice);
        row.setOutputPrice(outputPrice);
        row.setCachedInputPrice(cachedInputPrice);
        row.setEffectiveFrom(LocalDateTime.now());
        row.setNote(note);
        pricingMapper.insert(row);

        // 刷新读快照（llm_model.pricing jsonb）
        Map<String, Object> snapshot = new HashMap<>();
        snapshot.put("input", inputPrice);
        snapshot.put("output", outputPrice);
        if (cachedInputPrice != null) {
            snapshot.put("cached_input", cachedInputPrice);
        }
        try {
            model.setPricing(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(snapshot));
            llmModelMapper.updateById(model);
        } catch (Exception e) {
            log.warn("[R1] pricing 快照刷新失败（历史行已落，快照待下次同步）：{}", e.getMessage());
        }

        // T1.5 计费操作审计：调价入 AuditService
        auditService.record("billing.pricing_update", "llm_model", String.valueOf(modelId),
                java.util.Map.of("input", inputPrice, "output", outputPrice, "note", note == null ? "" : note), true);
        log.info("[R1] 模型 {} 调价：input={} output={} cached={}", model.getModelRef(), inputPrice, outputPrice, cachedInputPrice);
        return row;
    }

    /**
     * 生效价查询（计费链路入口）：effective_from <= now 的最新行；无历史行回退 llm_model.pricing 快照。
     * 未配置定价 → null（调用方决定：PLAN 复核"未匹配价 → 告警防漏计费"，计费侧置零并打标）。
     */
    public ModelPricing effectivePrice(Long modelId) {
        List<ModelPricing> rows = pricingMapper.selectList(new LambdaQueryWrapper<ModelPricing>()
                .eq(ModelPricing::getModelId, modelId)
                .le(ModelPricing::getEffectiveFrom, LocalDateTime.now())
                .orderByDesc(ModelPricing::getEffectiveFrom)
                .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 模型的调价历史（倒序） */
    public List<ModelPricing> history(Long modelId) {
        return pricingMapper.selectList(new LambdaQueryWrapper<ModelPricing>()
                .eq(ModelPricing::getModelId, modelId)
                .orderByDesc(ModelPricing::getEffectiveFrom));
    }
}

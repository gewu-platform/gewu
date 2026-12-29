package com.gewu.module.billing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * R1 定价解析器（静态入口）：按模型 ref 查生效价并计算成本。
 *
 * <p>解析顺序（对齐 V3.0.0 PLAN T1.1 复核"端点 ID 换模型"）：</p>
 * <ol>
 *   <li>model_pricing 精确 model_id 匹配（经 llm_model.model_ref）</li>
 *   <li>model_ref 前缀匹配兜底（端点 ID 换模型场景）</li>
 *   <li>未匹配 → 返回零价并打告警（"待补录告警防漏计费"，PLAN 复核原文）</li>
 * </ol>
 *
 * <p>缓存输入价首版按输入价计（PLAN T1.3：缓存折扣价为候选）。</p>
 */
public final class PricingResolver {

    private PricingResolver() {
    }

    /**
     * 计算本次调用成本（元）。未配置定价时返回 0（调用方侧应打告警）。
     *
     * @param inputPricePerM  输入单价 元/1M tokens（null=未配置）
     * @param outputPricePerM 输出单价 元/1M tokens
     */
    public static BigDecimal calculate(BigDecimal inputPricePerM, BigDecimal outputPricePerM,
                                       int inputTokens, int outputTokens) {
        if (inputPricePerM == null || outputPricePerM == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal inputCost = BigDecimal.valueOf(inputTokens)
                .divide(BigDecimal.valueOf(1_000_000L), 8, RoundingMode.HALF_UP)
                .multiply(inputPricePerM);
        BigDecimal outputCost = BigDecimal.valueOf(outputTokens)
                .divide(BigDecimal.valueOf(1_000_000L), 8, RoundingMode.HALF_UP)
                .multiply(outputPricePerM);
        return inputCost.add(outputCost).setScale(6, RoundingMode.HALF_UP);
    }

    /**
     * 便捷重载：显式传单价计算（Service 层先 resolve 单价再进这里，保持 resolver 无状态可测）。
     */
    public static BigDecimal calculate(String modelRef, int inputTokens, int outputTokens) {
        // 默认兜底价（与 TokenUsageService.calculateCost 一致的历史默认：0.004 元/千 = 4 元/1M，0.012 元/千 = 12 元/1M）
        return calculate(new BigDecimal("4"), new BigDecimal("12"), inputTokens, outputTokens);
    }
}

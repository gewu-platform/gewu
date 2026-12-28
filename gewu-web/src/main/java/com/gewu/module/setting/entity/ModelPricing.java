package com.gewu.module.setting.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型定价历史（V3.0.0 R1 T1.1）：调价留档，计费审计按当时价。
 * 生效价 = effective_from <= now 的最新行；llm_model.pricing 为读快照。
 */
@Data
@TableName("model_pricing")
public class ModelPricing implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属模型（llm_model.id） */
    private Long modelId;

    /** 冗余模型 ref（端点 ID 换模型时的前缀匹配兜底，对齐 PLAN 复核补充） */
    private String modelRef;

    /** 输入价（元/1M tokens） */
    private BigDecimal inputPrice;

    /** 输出价（元/1M tokens） */
    private BigDecimal outputPrice;

    /** 缓存折扣输入价（可空=按输入价，PLAN 候选） */
    private BigDecimal cachedInputPrice;

    /** 生效时间 */
    private LocalDateTime effectiveFrom;

    /** 调价说明（入审计） */
    private String note;

    private LocalDateTime createTime;
}

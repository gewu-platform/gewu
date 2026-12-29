package com.gewu.module.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计费流水（V3.0.0 R1 T1.2）：usage_id 唯一幂等去重；充值/消费全程可审计。
 */
@Data
@TableName("billing_record")
public class BillingRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** token_usage.id（幂等键）——充值/调整行为 null */
    private Long usageId;

    private Long tenantId;

    /** 轮次 runId（V2.12.0 R2） */
    private String runId;

    private String modelRef;

    private Integer inputTokens;

    private Integer outputTokens;

    /** 本次金额（元；charge 为扣减额，recharge 为充值额） */
    private BigDecimal cost;

    /** charge/recharge/adjust */
    private String kind;

    private String note;

    private LocalDateTime createTime;
}

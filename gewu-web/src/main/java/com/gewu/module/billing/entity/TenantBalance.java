package com.gewu.module.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 租户余额（V3.0.0 R1 T1.2）：余额 + 累计两列对账；扣减走条件 UPDATE 防并发负余额。
 */
@Data
@TableName("tenant_balance")
public class TenantBalance implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 余额（元） */
    private BigDecimal balance;

    /** 累计充值 */
    private BigDecimal totalCharged;

    /** 累计消费 */
    private BigDecimal totalSpent;

    private LocalDateTime updateTime;
}

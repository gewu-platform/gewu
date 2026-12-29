package com.gewu.module.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户（V3.0.0 R2 T2.1）：一人一租户起步；隔离判定以库内查询为准（T2.3 复核修正）。
 */
@Data
@TableName("tenant")
public class Tenant implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** active/disabled */
    private String status;

    /** 套餐（预留：enterprise/standard） */
    private String plan;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

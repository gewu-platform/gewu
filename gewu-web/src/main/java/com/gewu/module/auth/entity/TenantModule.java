package com.gewu.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户模块开通（V3.0.0 R4.6）：tenant × module 的启用状态。
 */
@Data
@TableName("tenant_module")
public class TenantModule implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String moduleCode;

    private Integer enabled;

    private LocalDateTime createTime;
}

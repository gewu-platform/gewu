package com.gewu.module.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户级工具配额（V3.0.0 R5/T5.4.1）：按租户 × 工具风险级（EXTERNAL/DANGEROUS）限并发/每分钟频次/日额。
 * 无行时用内置默认值（{@code TenantToolQuotaService}）；enabled=0 旁路不限。
 */
@Data
@TableName("tenant_tool_quota")
public class TenantToolQuota implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** EXTERNAL / DANGEROUS */
    private String riskLevel;

    private Integer maxConcurrent;

    private Integer maxPerMinute;

    private Integer maxDaily;

    /** 预留：资源池（远程 runner，T5.4.2 本版不实现） */
    private String poolCode;

    /** 1=生效 0=旁路不限 */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

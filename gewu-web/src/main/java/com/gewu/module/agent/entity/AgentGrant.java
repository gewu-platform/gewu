package com.gewu.module.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 授权记录（V3.0.0 R9 T9.1）：受限 Agent 申请-审批-回收。
 * 判定查库不信任缓存/JWT（T9.3 对齐 R2.3）。
 */
@Data
@TableName("agent_grant")
public class AgentGrant implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** agent_definition.id */
    private String agentId;

    private Long tenantId;

    /** USER（username）/ ROLE（role code）；DEPT 首版不做（PLAN 非目标） */
    private String subjectType;

    /** username 或 role code */
    private String subjectId;

    /** pending/granted/revoked */
    private String status;

    private String requestNote;

    private String rejectReason;

    /** 审批人 username */
    private String approver;

    private LocalDateTime grantTime;

    private LocalDateTime revokeTime;

    private String requester;

    private LocalDateTime createTime;
}

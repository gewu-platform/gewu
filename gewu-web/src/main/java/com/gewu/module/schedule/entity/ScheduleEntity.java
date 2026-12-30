package com.gewu.module.schedule.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 定时调度行（V2.11.0 R2 T2.1，schedule 表）。
 *
 * <p>cron 与 intervalSeconds 二选一（校验在 {@code ScheduleService}）；
 * payloadType/payloadRef 绑定触发载荷——workflow_run = 运行工作流（本批次落地），
 * agent_message = Agent 消息（本批次仅预留枚举，执行器直接拒绝，避免与 agent 链路耦合过深）。</p>
 */
@Data
@TableName("schedule")
public class ScheduleEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 调度名称（唯一） */
    private String name;

    /** cron 表达式（Spring CronExpression，6 位秒开头）；与 intervalSeconds 二选一 */
    private String cron;

    /** 固定间隔秒数；与 cron 二选一 */
    private Long intervalSeconds;

    /** 载荷类型 - workflow_run | agent_message（本批次仅预留） */
    private String payloadType;

    /** 载荷引用 - workflow_run: 工作流 id；agent_message: agent+message JSON（预留） */
    private String payloadRef;

    /** 是否启用 - 1=启用 0=禁用 */
    private Integer enabled;

    /** 最近一次触发时间 */
    private LocalDateTime lastRunAt;

    /** 下次触发时间（禁用时为 null；每次触发后与启动时重算） */
    private LocalDateTime nextRunAt;

    /** 创建人（用户名） */
    /** V3.0.0 R5/T5.1：所属租户（创建时取请求上下文，兜底按创建者归属） */
    private Long tenantId;
    private String creatorId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

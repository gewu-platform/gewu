package com.gewu.module.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 通用任务运行时留档（V2.11.0 R1 T1.1，以 workflow_runtime 双表为地基抽象）。
 *
 * <p>承载子 Agent / 工作流两类运行的受理留档与状态机：
 * {@code queued → running → completed/failed}（终态不可再迁移；cancelled 为 R2 调度器预留）。</p>
 *
 * <p>核心串联约定：{@code runId} 是异步派发返回给父 Agent 的认领句柄，
 * 与 V2.10.0 子 Agent 生命周期事件（subagent_started/running/completed/failed）共用同一 runId。</p>
 */
@Data
@TableName("task_runtime")
public class TaskRuntimeEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 运行标识（UUID，全局唯一）：task_status/task_result 的认领查询键 */
    private String runId;

    /** 任务类型 - subagent/workflow（workflow 为 R2 调度器复用预留） */
    private String taskType;

    /** 任务状态 - queued/running/completed/failed/cancelled */
    private String status;

    /** 任务载荷摘要（task 截断 2000） */
    private String payloadDigest;

    /** 结果摘要（子 Agent finalAnswer 截断 2000，completed 时写入） */
    private String resultDigest;

    /** 发起派发的父会话 ID（树形关联） */
    private String parentSessionId;

    /** worker Agent 标识（task_type=subagent 时非空） */
    private String workerAgentId;

    /** 执行开始时间（queued→running 迁移时写入） */
    private LocalDateTime startedAt;

    /** 终态时间（completed/failed/cancelled 时写入） */
    private LocalDateTime endedAt;

    /** 执行耗时（毫秒，ended_at - started_at） */
    private Long durationMs;

    /** 失败原因（failed 时写入；重启恢复统一标记 server restart） */
    private String errorMsg;

    /**
     * 幂等键（V2.12.1 T1）：调度触发确定性键 schedule:{id}:{tick毫秒}，重试加 :attempt-N 后缀。
     * NULL=无幂等保护（既有行为零改变）；非 NULL 由唯一部分索引去重。
     */
    private String idempotencyKey;

    private LocalDateTime createTime;
}

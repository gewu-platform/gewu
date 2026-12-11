package com.gewu.module.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 工作流运行时留档（V2.9.0 R2 T2.4，借鉴 ruoyi WorkflowRuntime 双表模式）。
 * 每次执行一行：整体状态 + 输入/输出快照，逐节点轨迹见 WorkflowRuntimeNodeEntity。
 */
@Data
@TableName("workflow_runtime")
public class WorkflowRuntimeEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 工作流定义 ID（database/workflows/{id}.json） */
    private String workflowId;

    /** 统一 trace runId（工作流 SSE / 调度触发生成；3 参 run 兼容为 null） */
    private String runId;

    /** running / success / failed */
    private String status;

    /** 运行输入 JSON */
    private String inputJson;

    /** 最终输出（end 前最后一个节点产出）JSON */
    private String outputJson;

    /** 失败原因（success 时为 null） */
    private String errorMsg;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    private Long durationMs;

    /** P0/mid-06：触发用户 ID（NULL=历史遗留，仅 ADMIN 可见） */
    private Long triggeredBy;
}

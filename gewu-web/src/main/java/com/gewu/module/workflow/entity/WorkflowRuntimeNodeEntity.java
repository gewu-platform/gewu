package com.gewu.module.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 工作流运行时逐节点留档（V2.9.0 R2 T2.4）：每次执行每个节点一行，
 * 记录输入/输出快照与状态，支撑可观测与断点恢复（后续版本）。
 */
@Data
@TableName("workflow_runtime_node")
public class WorkflowRuntimeNodeEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关联 workflow_runtime.id */
    private Long runtimeId;

    /** 节点 ID（定义内唯一） */
    private String nodeId;

    /** 节点类型 */
    private String nodeType;

    /** success / failed / skipped */
    private String status;

    /** 节点输入快照 JSON（config + 渲染后关键输入） */
    private String inputJson;

    /** 节点输出快照 JSON */
    private String outputJson;

    /** 失败原因 */
    private String errorMsg;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    private Long durationMs;
}

package com.gewu.module.agent.tools;

import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * V2.11.0 R1 T1.3：异步任务认领工具（task_status / task_result）。
 *
 * <p>父 Agent 在 async=true 派发受理（agent_dispatch / agent_dispatch_batch 返回 runId）后的
 * 下一轮工具循环中调用：task_status 查询进度，task_result 认领结果。均只读 task_runtime，
 * 无副作用、无审批要求（SAFE 风险级）。</p>
 *
 * <p>与同步派发的关系：同步派发结果经工具返回值直接回流，本工具不参与——
 * 仅异步受理的 runId 需要认领通道。runId 同时是子 Agent 生命周期事件（V2.10.0 R1）的
 * 串联键，前端事件流与工具认领可互相印证。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskQueryTool {

    private final TaskRuntimeService taskRuntimeService;

    @Tool(name = "task_status",
            value = "查询异步任务状态（用于 agent_dispatch / agent_dispatch_batch 以 async=true 受理后返回的 runId）。"
                    + "返回任务当前状态（queued=排队中 / running=执行中 / completed=已完成 / failed=已失败 / cancelled=已取消）、"
                    + "worker、开始时间与耗时、失败原因。任务完成前可用本工具轮询进度。")
    public String taskStatus(
            @P(value = "异步受理时返回的任务运行标识 runId", required = false)
            String runId) {
        if (runId == null || runId.isBlank()) {
            return "[task_status] 缺少 runId 参数（异步受理返回值中获取）";
        }
        TaskRuntimeEntity task = taskRuntimeService.getByRunId(runId);
        if (task == null) {
            return "[task_status] 未找到任务：" + runId + "（请确认 runId 来自异步受理返回值）";
        }
        StringBuilder sb = new StringBuilder("[task_status] runId=").append(task.getRunId())
                .append("\n状态：").append(displayStatus(task.getStatus()))
                .append("\n任务类型：").append(task.getTaskType())
                .append("\nworker：").append(task.getWorkerAgentId() == null ? "-" : task.getWorkerAgentId());
        if (task.getStartedAt() != null) {
            sb.append("\n开始时间：").append(task.getStartedAt());
        }
        if (task.getDurationMs() != null) {
            sb.append("\n耗时：").append(task.getDurationMs()).append("ms");
        }
        if (task.getErrorMsg() != null) {
            sb.append("\n失败原因：").append(task.getErrorMsg());
        }
        if (TaskRuntimeService.STATUS_QUEUED.equals(task.getStatus())
                || TaskRuntimeService.STATUS_RUNNING.equals(task.getStatus())) {
            sb.append("\n（任务仍在进行中，可稍后再次 task_status 轮询；完成后用 task_result 认领结果）");
        }
        return sb.toString();
    }

    @Tool(name = "task_result",
            value = "认领异步任务结果（用于 async=true 派发受理的 runId）。任务完成时返回结果摘要；"
                    + "失败时返回失败原因；尚未完成时提示等待（可先用 task_status 轮询）。")
    public String taskResult(
            @P(value = "异步受理时返回的任务运行标识 runId", required = false)
            String runId) {
        if (runId == null || runId.isBlank()) {
            return "[task_result] 缺少 runId 参数（异步受理返回值中获取）";
        }
        TaskRuntimeEntity task = taskRuntimeService.getByRunId(runId);
        if (task == null) {
            return "[task_result] 未找到任务：" + runId + "（请确认 runId 来自异步受理返回值）";
        }
        return switch (task.getStatus() == null ? "" : task.getStatus()) {
            case TaskRuntimeService.STATUS_COMPLETED -> "[task_result] 任务 " + runId + " 已完成，结果如下：\n"
                    + (task.getResultDigest() == null || task.getResultDigest().isBlank()
                    ? "（子 Agent 未产出文本结果，可结合其子会话消息查看）"
                    : task.getResultDigest());
            case TaskRuntimeService.STATUS_FAILED -> "[task_result] 任务 " + runId + " 执行失败："
                    + (task.getErrorMsg() == null ? "未知原因" : task.getErrorMsg())
                    + "（可修正任务描述后用 agent_dispatch 重新派发）";
            case TaskRuntimeService.STATUS_QUEUED, TaskRuntimeService.STATUS_RUNNING ->
                    "[task_result] 任务 " + runId + " 尚未完成（当前状态：" + displayStatus(task.getStatus())
                            + "），请稍后再来认领；可先用 task_status 查询进度";
            default -> "[task_result] 任务 " + runId + " 已取消，无结果可认领";
        };
    }

    private static String displayStatus(String status) {
        return switch (status == null ? "" : status) {
            case TaskRuntimeService.STATUS_QUEUED -> "queued（排队中）";
            case TaskRuntimeService.STATUS_RUNNING -> "running（执行中）";
            case TaskRuntimeService.STATUS_COMPLETED -> "completed（已完成）";
            case TaskRuntimeService.STATUS_FAILED -> "failed（已失败）";
            case TaskRuntimeService.STATUS_CANCELLED -> "cancelled（已取消）";
            default -> status == null ? "-" : status;
        };
    }
}

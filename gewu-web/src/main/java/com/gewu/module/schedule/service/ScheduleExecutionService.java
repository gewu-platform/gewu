package com.gewu.module.schedule.service;

import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.workflow.engine.WorkflowEngine;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 调度载荷执行器（V2.11.0 R2 T2.2/触发执行 + T2.3 留档）。
 *
 * <p>职责：按 payloadType 分派执行，并以 task_runtime 留档每次调度执行
 * （task_type=workflow 首次落用；关联约定 parent_session_id='schedule:{调度 id}'）。
 * 执行结果无论成败均回写终态，调度器主循环不感知内部细节。</p>
 *
 * <p><b>agent_message 预留说明</b>：载荷类型枚举已落表落代码（schedule.payload_type +
 * {@link #TYPE_AGENT_MESSAGE}），但本批次不接入 agent 派发链路——避免与 agent/dispatch
 * 既有类耦合过深（V2.11.0-PLAN R2 取舍）。触发该类型载荷时按既定语义登记一行
 * failed 留档，errorMsg 统一为 {@link #AGENT_MESSAGE_RESERVED_MSG}，调度器继续推进。</p>
 */
@Slf4j
@Service
public class ScheduleExecutionService {

    /** 载荷类型：运行工作流（本批次落地） */
    public static final String TYPE_WORKFLOW_RUN = "workflow_run";
    /** 载荷类型：Agent 消息（本批次仅预留枚举与说明，不接入执行链路） */
    public static final String TYPE_AGENT_MESSAGE = "agent_message";

    /** agent_message 触发时的统一失败文案（预留占位，后续批次接入 agent 派发后移除） */
    public static final String AGENT_MESSAGE_RESERVED_MSG =
            "agent_message 载荷类型为 V2.11.0 R2 预留，执行链路待后续批次接入";

    /** agent_message 触发留档的 task_runtime.task_type（本批次新增枚举值，DB 列 VARCHAR(20) 无约束） */
    public static final String TYPE_AGENT_MESSAGE_TASK_TYPE = "agent_message";

    /** 调度触发的 task_runtime 受理来源标记（与 GET /api/schedules/{id}/runs 查询约定一致） */
    public static String scheduleOrigin(Long scheduleId) {
        return "schedule:" + scheduleId;
    }

    private final TaskRuntimeService taskRuntimeService;
    private final WorkflowDefinitionRegistry definitionRegistry;
    private final WorkflowEngine workflowEngine;

    public ScheduleExecutionService(TaskRuntimeService taskRuntimeService,
                                    WorkflowDefinitionRegistry definitionRegistry,
                                    com.gewu.module.workflow.node.StartNodeHandler startNodeHandler,
                                    com.gewu.module.workflow.node.LlmNodeHandler llmNodeHandler,
                                    com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler knowledgeRetrievalNodeHandler,
                                    com.gewu.module.workflow.node.EndNodeHandler endNodeHandler,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeMapper runtimeMapper,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper runtimeNodeMapper) {
        this.taskRuntimeService = taskRuntimeService;
        this.definitionRegistry = definitionRegistry;
        // 引擎组装对齐 WorkflowController（新节点类型注册处理器列表即生效，零改引擎）
        this.workflowEngine = new WorkflowEngine(
                java.util.List.of(startNodeHandler, llmNodeHandler, knowledgeRetrievalNodeHandler, endNodeHandler),
                runtimeMapper, runtimeNodeMapper);
    }

    /**
     * 执行一次调度触发：内部完成 task_runtime 受理→running→终态全链路。
     *
     * <p>不抛出异常——所有失败均以 failed 留档收尾；仅当受理留档前即异常（理论不可达）
     * 时返回 null（调度器侧只做计数日志）。</p>
     *
     * @return 留档 runId（未受理成功返回 null）
     */
    public String execute(com.gewu.module.schedule.entity.ScheduleEntity schedule) {
        String payloadType = schedule.getPayloadType();
        if (TYPE_WORKFLOW_RUN.equals(payloadType)) {
            return executeWorkflowRun(schedule);
        }
        if (TYPE_AGENT_MESSAGE.equals(payloadType)) {
            return executeAgentMessageReserved(schedule);
        }
        log.warn("[Schedule] 未知载荷类型（跳过执行）：schedule={}, payloadType={}",
                schedule.getId(), payloadType);
        return null;
    }

    /**
     * workflow_run：调用 WorkflowEngine 阻塞执行工作流，运行留档进 task_runtime（首次落用 task_type=workflow）。
     */
    private String executeWorkflowRun(com.gewu.module.schedule.entity.ScheduleEntity schedule) {
        String runId = java.util.UUID.randomUUID().toString();
        String origin = scheduleOrigin(schedule.getId());
        long startedAtMs = System.currentTimeMillis();
        try {
            var graph = definitionRegistry.get(schedule.getPayloadRef());
            if (graph == null) {
                // 受理前即失败：仍留一行 failed，保证触发历史完整
                recordFailedDirectly(runId, TaskRuntimeService.TYPE_WORKFLOW, origin,
                        "workflow:" + schedule.getPayloadRef(),
                        "工作流定义不存在: " + schedule.getPayloadRef(), startedAtMs);
                return runId;
            }
            taskRuntimeService.recordQueued(runId, TaskRuntimeService.TYPE_WORKFLOW, null, origin,
                    "workflow:" + schedule.getPayloadRef());
            taskRuntimeService.markRunning(runId);
            // 调度触发无 SSE 监听方，listener 传 null（引擎对 null 安全）
            var runtime = workflowEngine.run(graph, Map.of(), null);
            long durationMs = System.currentTimeMillis() - startedAtMs;
            if ("success".equals(runtime.getStatus())) {
                taskRuntimeService.markCompleted(runId, runtime.getOutputJson(), durationMs);
                log.info("[Schedule] 调度触发工作流完成：schedule={}, runId={}, workflow={}, durationMs={}",
                        schedule.getId(), runId, schedule.getPayloadRef(), durationMs);
            } else {
                taskRuntimeService.markFailed(runId,
                        runtime.getErrorMsg() == null ? "工作流执行失败（无错误详情）" : runtime.getErrorMsg(),
                        durationMs);
                log.warn("[Schedule] 调度触发工作流失败：schedule={}, runId={}, workflow={}",
                        schedule.getId(), runId, schedule.getPayloadRef());
            }
            return runId;
        } catch (Exception e) {
            // 执行链路任何异常以 failed 留档收尾，不外抛（失败隔离在调度器单任务粒度之上再兜一层）
            taskRuntimeService.markFailed(runId,
                    e.getMessage() == null ? "未知异常" : e.getMessage(),
                    System.currentTimeMillis() - startedAtMs);
            log.warn("[Schedule] 调度触发工作流异常：schedule={}, runId={}, err={}",
                    schedule.getId(), runId, e.getMessage());
            return runId;
        }
    }

    /**
     * agent_message（预留）：登记一行 failed 留档说明预留语义，错误文案见类注释。
     */
    private String executeAgentMessageReserved(com.gewu.module.schedule.entity.ScheduleEntity schedule) {
        String runId = java.util.UUID.randomUUID().toString();
        recordFailedDirectly(runId, TYPE_AGENT_MESSAGE_TASK_TYPE,
                scheduleOrigin(schedule.getId()), schedule.getPayloadRef(),
                AGENT_MESSAGE_RESERVED_MSG, System.currentTimeMillis());
        log.info("[Schedule] agent_message 为预留载荷类型，已按预留语义留档：schedule={}, runId={}",
                schedule.getId(), runId);
        return runId;
    }

    /** 未受理（queued）即失败的简化留档：直接落终态，不经过状态机 */
    private void recordFailedDirectly(String runId, String taskType, String origin,
                                      String payloadDigest, String errorMsg, long startedAtMs) {
        try {
            if (taskRuntimeService.recordQueued(runId, taskType, null, origin, payloadDigest)) {
                taskRuntimeService.markRunning(runId);
                taskRuntimeService.markFailed(runId, errorMsg, System.currentTimeMillis() - startedAtMs);
            }
        } catch (Exception e) {
            log.warn("[Schedule] 失败留档异常（不阻断调度）：runId={}, err={}", runId, e.getMessage());
        }
    }
}

package com.gewu.module.schedule.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.dispatch.AsyncTaskDispatcher;
import com.gewu.module.agent.dispatch.DispatchContext;
import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.service.UserService;
import com.gewu.module.workflow.engine.WorkflowEngine;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 调度载荷执行器（V2.11.0 R2 T2.2/触发执行 + T2.3 留档；V2.12.0 R5 接入 agent_message）。
 *
 * <p>职责：按 payloadType 分派执行，并以 task_runtime 留档每次调度执行
 * （关联约定 parent_session_id='schedule:{调度 id}'）。执行结果无论成败均回写终态，
 * 调度器主循环不感知内部细节。</p>
 *
 * <p><b>agent_message（V2.12.0 R5 T5.1/T5.2 真实接入）</b>：以<b>调度创建者身份</b>
 * 组装派发上下文（creator_id 用户名 → userId），message 取自 payloadRef JSON
 * （{@code {"agent": "agentId", "message": "..."}}），复用 {@link AsyncTaskDispatcher}
 * 异步受理链路（task_runtime 留档同款 task_type=agent_message，runId 与生命周期事件串联）。
 * 无人值守策略（T5.2）：DispatchContext.unattended=true——审批类工具自动跳过并留档，
 * 绝不挂死；token 消耗归属调度创建者（子会话/llm_call_log 均按 creator userId 落库）。</p>
 */
@Slf4j
@Service
public class ScheduleExecutionService {

    /** 载荷类型：运行工作流 */
    public static final String TYPE_WORKFLOW_RUN = "workflow_run";
    /** 载荷类型：Agent 消息（V2.12.0 R5 起真实执行） */
    public static final String TYPE_AGENT_MESSAGE = "agent_message";

    /** agent_message 触发留档的 task_runtime.task_type（DB 列 VARCHAR(20) 无约束） */
    public static final String TYPE_AGENT_MESSAGE_TASK_TYPE = "agent_message";

    /** 调度触发的 task_runtime 受理来源标记（与 GET /api/schedules/{id}/runs 查询约定一致） */
    public static String scheduleOrigin(Long scheduleId) {
        return "schedule:" + scheduleId;
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final TaskRuntimeService taskRuntimeService;
    private final WorkflowDefinitionRegistry definitionRegistry;
    private final WorkflowEngine workflowEngine;
    private final AsyncTaskDispatcher asyncTaskDispatcher;
    private final UserService userService;

    public ScheduleExecutionService(TaskRuntimeService taskRuntimeService,
                                    WorkflowDefinitionRegistry definitionRegistry,
                                    com.gewu.module.workflow.node.StartNodeHandler startNodeHandler,
                                    com.gewu.module.workflow.node.LlmNodeHandler llmNodeHandler,
                                    com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler knowledgeRetrievalNodeHandler,
                                    com.gewu.module.workflow.node.EndNodeHandler endNodeHandler,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeMapper runtimeMapper,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper runtimeNodeMapper,
                                    AsyncTaskDispatcher asyncTaskDispatcher,
                                    UserService userService) {
        this.taskRuntimeService = taskRuntimeService;
        this.definitionRegistry = definitionRegistry;
        // 引擎组装对齐 WorkflowController（新节点类型注册处理器列表即生效，零改引擎）
        this.workflowEngine = new WorkflowEngine(
                java.util.List.of(startNodeHandler, llmNodeHandler, knowledgeRetrievalNodeHandler, endNodeHandler),
                runtimeMapper, runtimeNodeMapper);
        this.asyncTaskDispatcher = asyncTaskDispatcher;
        this.userService = userService;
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
            return executeAgentMessage(schedule);
        }
        log.warn("[Schedule] 未知载荷类型（跳过执行）：schedule={}, payloadType={}",
                schedule.getId(), payloadType);
        return null;
    }

    /**
     * workflow_run：调用 WorkflowEngine 阻塞执行工作流，运行留档进 task_runtime。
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
            // 调度触发无 SSE 监听方，listener 传 null；runId 与 task_runtime 留档同值（两表同 runId）
            var runtime = workflowEngine.run(graph, Map.of(), null, runId);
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
     * agent_message（V2.12.0 R5 T5.1/T5.2 真实执行）：
     * 解析 payloadRef → 以调度创建者身份组装 DispatchContext →
     * 经 AsyncTaskDispatcher 异步受理派发（执行/终态留档由派发链路同 runId 串联）。
     *
     * <p>受理前失败（payload 非法 / 创建者不存在 / 未指定目标 Agent）仍留一行 failed，
     * 保证触发历史完整；受理后的一切执行成败由派发链路留档，本方法不感知。</p>
     */
    private String executeAgentMessage(com.gewu.module.schedule.entity.ScheduleEntity schedule) {
        String origin = scheduleOrigin(schedule.getId());
        long startedAtMs = System.currentTimeMillis();
        try {
            AgentMessagePayload payload = parseAgentMessagePayload(schedule.getPayloadRef());
            if (payload.agentId() == null || payload.agentId().isBlank()) {
                String runId = java.util.UUID.randomUUID().toString();
                recordFailedDirectly(runId, TYPE_AGENT_MESSAGE_TASK_TYPE, origin,
                        schedule.getPayloadRef(),
                        "agent_message 受理失败: payloadRef.agent 不能为空（须指定非 master 的目标 Agent）",
                        startedAtMs);
                return runId;
            }
            Long creatorUserId = resolveCreatorUserId(schedule);
            if (creatorUserId == null) {
                String runId = java.util.UUID.randomUUID().toString();
                recordFailedDirectly(runId, TYPE_AGENT_MESSAGE_TASK_TYPE, origin,
                        schedule.getPayloadRef(),
                        "agent_message 受理失败: 调度创建者不存在或已删除: " + schedule.getCreatorId(),
                        startedAtMs);
                return runId;
            }
            // 以调度创建者身份派发：parentUserId=creator（token 消耗归属创建者）、
            // parentSessionId=schedule:{id}（触发历史查询键，子会话同键挂父）、
            // unattended=true（T5.2：审批类工具自动跳过并留档，绝不挂死）
            DispatchContext ctx = DispatchContext.builder()
                    .parentUserId(creatorUserId)
                    .parentSessionId(origin)
                    .callerAgentId(payload.agentId())
                    .unattended(Boolean.TRUE)
                    .build();
            String runId = asyncTaskDispatcher.submit(TYPE_AGENT_MESSAGE_TASK_TYPE,
                    payload.agentId(), payload.message(), ctx);
            log.info("[Schedule] agent_message 已受理派发：schedule={}, runId={}, agent={}, creator={}(userId={})",
                    schedule.getId(), runId, payload.agentId(), schedule.getCreatorId(), creatorUserId);
            return runId;
        } catch (Exception e) {
            String runId = java.util.UUID.randomUUID().toString();
            recordFailedDirectly(runId, TYPE_AGENT_MESSAGE_TASK_TYPE, origin, schedule.getPayloadRef(),
                    "agent_message 受理失败: " + (e.getMessage() == null ? "未知异常" : e.getMessage()),
                    startedAtMs);
            log.warn("[Schedule] agent_message 受理异常：schedule={}, err={}", schedule.getId(), e.getMessage());
            return runId;
        }
    }

    /**
     * 解析 agent_message 载荷：{@code {"agent": "agentId", "message": "..."}}。
     * agent 键兼容 agentId；message 必填非空白。解析失败抛 IllegalArgumentException
     * （create/update 校验与执行受理共用）。
     */
    public static AgentMessagePayload parseAgentMessagePayload(String payloadRef) {
        if (payloadRef == null || payloadRef.isBlank()) {
            throw new IllegalArgumentException("payloadRef 不能为空");
        }
        JsonNode root;
        try {
            root = OBJECT_MAPPER.readTree(payloadRef);
        } catch (Exception e) {
            throw new IllegalArgumentException("payloadRef 不是合法 JSON: " + e.getMessage());
        }
        if (!root.isObject()) {
            throw new IllegalArgumentException("payloadRef 须为 JSON 对象 {\"agent\":\"...\",\"message\":\"...\"}");
        }
        String agent = root.path("agent").asText(root.path("agentId").asText(null));
        String message = root.path("message").asText(null);
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("payloadRef.message 不能为空");
        }
        return new AgentMessagePayload(agent, message);
    }

    /** agent_message 载荷结构：目标 Agent（必填非 master）+ 消息文本 */
    public record AgentMessagePayload(String agentId, String message) {
    }

    /** creator_id（用户名）→ userId；查无或查询异常返回 null（由受理留档失败收尾） */
    private Long resolveCreatorUserId(com.gewu.module.schedule.entity.ScheduleEntity schedule) {
        try {
            User user = userService.findByUsername(schedule.getCreatorId());
            return user == null ? null : user.getId();
        } catch (Exception e) {
            log.warn("[Schedule] 创建者解析失败：schedule={}, creator={}, err={}",
                    schedule.getId(), schedule.getCreatorId(), e.getMessage());
            return null;
        }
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

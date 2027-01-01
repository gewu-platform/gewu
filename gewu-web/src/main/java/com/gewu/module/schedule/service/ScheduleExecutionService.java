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
    // V3.0.0 R1 T1.4：调度入口余额预检
    private final com.gewu.module.billing.service.TenantBillingService billingService;
    private final AsyncTaskDispatcher asyncTaskDispatcher;
    private final UserService userService;
    // V3.0.1 B4.5：目标为 Bot 的 agent_message 走 invoke 统一触发语义（收件箱消费/Bot 主体/审计）
    private final com.gewu.module.agent.registry.AgentRegistry agentRegistry;
    private final com.gewu.module.agent.service.BotExecutionService botExecutionService;

    public ScheduleExecutionService(TaskRuntimeService taskRuntimeService,
                                    WorkflowDefinitionRegistry definitionRegistry,
                                    com.gewu.module.workflow.node.StartNodeHandler startNodeHandler,
                                    com.gewu.module.workflow.node.LlmNodeHandler llmNodeHandler,
                                    com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler knowledgeRetrievalNodeHandler,
                                    com.gewu.module.workflow.node.EndNodeHandler endNodeHandler,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeMapper runtimeMapper,
                                    com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper runtimeNodeMapper,
                                    AsyncTaskDispatcher asyncTaskDispatcher,
                                    UserService userService,
                                    com.gewu.module.billing.service.TenantBillingService billingService,
                                    com.gewu.module.agent.registry.AgentRegistry agentRegistry,
                                    com.gewu.module.agent.service.BotExecutionService botExecutionService) {
        this.taskRuntimeService = taskRuntimeService;
        this.definitionRegistry = definitionRegistry;
        // 引擎组装对齐 WorkflowController（新节点类型注册处理器列表即生效，零改引擎）
        this.workflowEngine = new WorkflowEngine(
                java.util.List.of(startNodeHandler, llmNodeHandler, knowledgeRetrievalNodeHandler, endNodeHandler),
                runtimeMapper, runtimeNodeMapper);
        this.asyncTaskDispatcher = asyncTaskDispatcher;
        this.userService = userService;
        this.billingService = billingService;
        this.agentRegistry = agentRegistry;
        this.botExecutionService = botExecutionService;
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
        return execute(schedule, null);
    }

    /**
     * V2.12.1 T2：带幂等键的触发执行重载。
     *
     * <p>幂等键由调度器生成：{@code schedule:{id}:{scheduledTick 毫秒}}（本轮 next_run_at
     * 时间戳，T4 重试加 {@code :attempt-N} 后缀）。同键重复投递（调度器重试/多实例双跳）
     * 命中幂等键时<b>不新建任务、不重复执行</b>，直接返回既有行 runId；
     * idempotencyKey 为 null 时行为与 1 参版本完全一致（零改变）。</p>
     */
    /**
     * V3.0.0 R5/T5.1：调度执行以租户上下文运行——上下文取调度行 tenant_id（显式快照，禁线程池继承）；
     * finally 清理避免调度线程串号。消耗记租户账（T5.1）。
     */
    public String execute(com.gewu.module.schedule.entity.ScheduleEntity schedule, String idempotencyKey) {
        long _tid = schedule.getTenantId() != null && schedule.getTenantId() > 0
                ? schedule.getTenantId() : 1L;
        com.gewu.infrastructure.tenant.TenantContext.set(_tid);
        try {
            return doExecute(schedule, idempotencyKey);
        } finally {
            com.gewu.infrastructure.tenant.TenantContext.clear();
        }
    }

    private String doExecute(com.gewu.module.schedule.entity.ScheduleEntity schedule, String idempotencyKey) {
        // V3.0.0 R1 T1.3/T1.4：调度触发消耗归属调度创建者所在租户——执行前预检该租户余额（不足记日志跳过本轮，
        // 不阻断调度器：下轮再试；与对话入口的"直接拒绝"不同，调度场景失败仅告警不抛）
        try {
            billingService.precheck(billingService.currentTenantId());
        } catch (Exception e) {
            log.warn("[Schedule] 余额预检未过（跳过本轮，下轮重试）：schedule={}, err={}", schedule.getId(), e.getMessage());
            return null;
        }
        String payloadType = schedule.getPayloadType();
        if (TYPE_WORKFLOW_RUN.equals(payloadType)) {
            return executeWorkflowRun(schedule, idempotencyKey);
        }
        if (TYPE_AGENT_MESSAGE.equals(payloadType)) {
            return executeAgentMessage(schedule, idempotencyKey);
        }
        log.warn("[Schedule] 未知载荷类型（跳过执行）：schedule={}, payloadType={}",
                schedule.getId(), payloadType);
        return null;
    }

    /**
     * workflow_run：调用 WorkflowEngine 阻塞执行工作流，运行留档进 task_runtime。
     *
     * <p>V2.12.1 T2：受理登记带确定性幂等键——同键重复投递命中时返回既有行 runId
     * 且不重复执行工作流；幂等键 null 时走既有 5 参受理（零改变）。</p>
     */
    private String executeWorkflowRun(com.gewu.module.schedule.entity.ScheduleEntity schedule,
                                      String idempotencyKey) {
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
            if (idempotencyKey == null) {
                // 无幂等键：既有受理路径零改变
                taskRuntimeService.recordQueued(runId, TaskRuntimeService.TYPE_WORKFLOW, null, origin,
                        "workflow:" + schedule.getPayloadRef());
            } else {
                // V2.12.1 T1/T2：幂等受理——同键重复投递返回既有 runId，不重复执行工作流
                String effectiveRunId = taskRuntimeService.recordQueued(runId,
                        TaskRuntimeService.TYPE_WORKFLOW, null, origin,
                        "workflow:" + schedule.getPayloadRef(), idempotencyKey);
                if (effectiveRunId == null) {
                    // 留档失败旁路：照常执行（与既有旁路语义一致）
                    log.warn("[Schedule] 幂等受理落库失败（旁路继续执行）：schedule={}, idemKey={}",
                            schedule.getId(), idempotencyKey);
                } else if (!effectiveRunId.equals(runId)) {
                    log.info("[Schedule] 幂等命中，跳过重复触发：schedule={}, idemKey={}, existingRunId={}",
                            schedule.getId(), idempotencyKey, effectiveRunId);
                    return effectiveRunId;
                }
            }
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
    private String executeAgentMessage(com.gewu.module.schedule.entity.ScheduleEntity schedule,
                                       String idempotencyKey) {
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
            // V3.0.1 B4.5：目标是 Bot（config.role=bot）→ 走 BotExecutionService.invoke 统一触发语义——
            // Bot 主体身份/余额预检/未读收件箱消费/agent.bot_triggered 审计；普通 Agent 保持既有直派路径。
            // invoke 返回 null（无任务文本且收件箱空）= 本轮跳过（调度器侧按未受理处理，不重试）。
            try {
                var targetDef = agentRegistry.get(payload.agentId());
                if (targetDef != null && targetDef.getConfig() != null
                        && "bot".equals(targetDef.getConfig().getRole())) {
                    return botExecutionService.invoke(payload.agentId(), origin, payload.message());
                }
            } catch (com.gewu.common.BizException botRejected) {
                String runId = java.util.UUID.randomUUID().toString();
                recordFailedDirectly(runId, TYPE_AGENT_MESSAGE_TASK_TYPE, origin,
                        schedule.getPayloadRef(),
                        "bot 调度受理失败: " + botRejected.getMessage(), startedAtMs);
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
            // V2.12.1 T1/T2：幂等键透传派发受理（同键重复投递不重复派发）；
            // null 时走 4 参既有入口（零改变）
            String runId;
            if (idempotencyKey == null) {
                runId = asyncTaskDispatcher.submit(TYPE_AGENT_MESSAGE_TASK_TYPE,
                        payload.agentId(), payload.message(), ctx);
            } else {
                runId = asyncTaskDispatcher.submit(TYPE_AGENT_MESSAGE_TASK_TYPE,
                        payload.agentId(), payload.message(), ctx, idempotencyKey);
            }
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

    /** V3.0.0 R10/TR2：agent_message 载荷序列化（BotTrigger 落调度行用） */
    public static String agentMessagePayload(String agentId, String message) {
        try {
            return OBJECT_MAPPER.writeValueAsString(java.util.Map.of("agentId", agentId, "message", message));
        } catch (Exception e) {
            throw new IllegalArgumentException("agent_message 载荷序列化失败: " + e.getMessage());
        }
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

    /**
     * V2.12.1 T4：判定一次触发的留档终态是否为 failed（调度重试判定用）。
     *
     * <p>语义：留档行 status=failed → true（受理前失败或同步工作流执行失败）；
     * runId 为 null（未受理）→ false（未留档，重试无法改善，不重试）；行缺失
     * （留档旁路失败）→ false（保守不重试，避免旁路 DB 异常放大为无限重试）。
     * agent_message 异步受理成功（queued）→ false（受理即触发成功，
     * 受理后的异步执行失败不做调度级重试，fire-and-forget 语义不变）。</p>
     */
    public boolean isTriggerFailed(String runId) {
        if (runId == null || runId.isBlank()) {
            return false;
        }
        try {
            var row = taskRuntimeService.getByRunId(runId);
            return row != null && TaskRuntimeService.STATUS_FAILED.equals(row.getStatus());
        } catch (Exception e) {
            log.warn("[Schedule] 触发终态判定失败（保守不重试）：runId={}, err={}", runId, e.getMessage());
            return false;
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

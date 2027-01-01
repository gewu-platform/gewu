package com.gewu.module.agent.controller;

import com.gewu.common.R;
import com.gewu.module.agent.dto.AgentChatRequest;
import com.gewu.module.agent.dto.AgentChatResponse;
import com.gewu.module.agent.dto.AgentStreamResponse;
import com.gewu.module.agent.service.AgentService.AgentIteration;
import com.gewu.module.agent.service.AgentService.AgentResult;
import com.gewu.module.agent.service.AgentService;
import com.gewu.module.chat.service.ChatSessionService;
import com.gewu.module.monitor.service.UsageQuotaService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Agent 对话入口 REST API（/api/agent）。
 *
 * <p>承载 5 个对话入口：同步（chat / simple / smart）与流式（stream / stream-session）。
 * 全部受 T6 配额闸门保护，流式端点使用 SseEmitter 直写事件流。</p>
 *
 * <p>V2.5.0 重构：原 AgentController（420 行 / 18 端点）按资源边界拆为三个：
 * {@link AgentChatController}（对话）、{@link AgentDefinitionController}（定义 CRUD）、
 * {@link AgentToolController}（工具/健康/审批）。共享 /api/agent 前缀，
 * (verb, path) 组合互不重叠，对外契约不变。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentChatController {

    private final AgentService agentService;
    private final ChatSessionService chatSessionService;
    private final UsageQuotaService usageQuotaService;
    // V3.0.0 R1 T1.3：余额预检
    private final com.gewu.module.billing.service.TenantBillingService billingService;
    // V3.0.0 R9 T9.4：Agent 授权闸门
    private final com.gewu.module.agent.service.AgentGrantService agentGrantService;
    private final com.gewu.module.agent.registry.AgentRegistry agentRegistry;
    // V3.0.0 R10/TR3：@提及收件箱投递
    private final com.gewu.module.agent.service.BotExecutionService botExecutionService;

    /**
     * Agent 对话（核心）：agentId 指定走定义，否则带全量工具
     */
    @PostMapping("/chat")
    public R<AgentChatResponse> chat(@RequestBody AgentChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return R.error(400, "消息内容不能为空");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检（<=0 拒绝并提示充值）
        billingService.precheck(billingService.currentTenantId());

        AgentResult result;
        if (request.getAgentId() != null && !request.getAgentId().isBlank()) {
            // V3.0.0 R9 T9.4：受限 Agent 授权闸门（查库判定，未授权拒绝）
            assertAgentGrant(request.getAgentId());
            result = agentService.chatWithAgent(request.getAgentId(), request.getMessage(), currentUserId);
        } else {
            result = agentService.chatSmart(request.getMessage(), request.getSystemPrompt(), request.getModelId(), currentUserId);
        }
        return R.success(toResponse(result));
    }

    /**
     * 简易对话（直答，不带工具）
     */
    @PostMapping("/chat/simple")
    public R<AgentChatResponse> chatSimple(@RequestBody AgentChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return R.error(400, "消息内容不能为空");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检（<=0 拒绝并提示充值）
        billingService.precheck(billingService.currentTenantId());
        AgentResult result = agentService.chatSimple(
                request.getMessage(), request.getSystemPrompt(), request.getModelId(), currentUserId);
        return R.success(toResponse(result));
    }

    /**
     * 智能对话（全量工具）
     */
    @PostMapping("/chat/smart")
    public R<AgentChatResponse> smartChat(@RequestBody AgentChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return R.error(400, "消息内容不能为空");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检（<=0 拒绝并提示充值）
        billingService.precheck(billingService.currentTenantId());
        // V3.0.0 R10/TR3：@提及唤起——消息中的 @agentId 投递收件箱（Bot 立即消费）
        deliverMentions(request.getMessage(), currentUserId);
        // V3.0.0 R9 T9.4：受限 Agent 授权闸门（smart 入口同样校验 agentId）
        assertAgentGrant(request.getAgentId());
        AgentResult result = agentService.chatSmart(
                request.getMessage(), request.getSystemPrompt(), request.getModelId(), currentUserId,
                request.getImageKeys(), request.getFileKeys());
        return R.success(toResponse(result));
    }

    /**
     * 流式对话（SSE）：事件链 iteration → thought → action → tool_result
     * （→ approval_required）→ done
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody AgentChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检（<=0 拒绝并提示充值）
        billingService.precheck(billingService.currentTenantId());
        log.info("Agent 流式请求：agentId={}, modelId={}, messageLength={}",
                request.getAgentId(), request.getModelId(), request.getMessage().length());
        // V3.0.0 R9 T9.4：受限 Agent 授权闸门（查库判定，未授权拒绝）
        assertAgentGrant(request.getAgentId());

        // P0/IDOR：携带 sessionId 的请求必须做归属校验（对齐 /chat/stream/session 闸门语义）
        if (request.getSessionId() != null && !request.getSessionId().isBlank()) {
            chatSessionService.ensureAccessible(request.getSessionId(),
                    currentUserId, usageQuotaService.isCurrentUserAdmin());
        }

        // SseEmitter 直写（对齐 chat 模块管道）：Flux 返回会被 MVC 整体缓冲，
        // 事件挤到 LLM 轮结束一次性冲出（实测 spread 55ms/171 事件），无流式体验
        SseEmitter emitter = new SseEmitter(300_000L);
        // subscribeOn：把整个 function-calling 循环挪到后台线程 —— 若在请求线程上直接 subscribe，
        // 所有 emitter.send 都发生在控制器 return 之前，会被 Spring 缓存到异步启动后一次性 flush
        // （实测 spread 103ms/161 事件）——挪后台后事件才逐个推送
        reactor.core.Disposable disposable = agentService.chatStream(
                request.getMessage(), request.getSystemPrompt(), request.getModelId(), request.getAgentId(),
                request.getSessionId(), currentUserId,
                request.getKnowledgeDocumentIds(), request.getKnowledgeBaseIds(),
                request.getImageKeys(), request.getFileKeys(), request.getRagTopK())
            .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
            .subscribe(
                event -> {
                    try {
                        emitter.send(SseEmitter.event().data(event));
                    } catch (Exception e) {
                        log.warn("SSE 发送失败（客户端断开）：{}", e.getMessage());
                    }
                },
                err -> emitter.completeWithError(err),
                emitter::complete
            );
        emitter.onCompletion(disposable::dispose);
        emitter.onTimeout(disposable::dispose);
        return emitter;
    }

    /**
     * 智能模式流式对话：会话记忆 + 工具循环 + 轨迹落库（编排层统一入口）
     * 与 /chat/stream 区别：sessionId 必填，历史注入 + 回复/工具轨迹落 chat_message
     */
    @PostMapping(value = "/chat/stream/session", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStreamSession(@RequestBody AgentChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检（<=0 拒绝并提示充值）
        billingService.precheck(billingService.currentTenantId());
        if (request.getSessionId() == null || request.getSessionId().isBlank()) {
            throw new IllegalArgumentException("会话模式下 sessionId 不能为空");
        }
        log.info("Agent 会话流式请求：sessionId={}, agentId={}, modelId={}, messageLength={}",
                request.getSessionId(), request.getAgentId(), request.getModelId(), request.getMessage().length());
        // V3.0.0 R9 T9.4：受限 Agent 授权闸门（查库判定，未授权拒绝）
        assertAgentGrant(request.getAgentId());

        // T1.3 会话存在性 + 归属闸门（owner 或 admin）
        chatSessionService.ensureAccessible(request.getSessionId(),
                currentUserId, usageQuotaService.isCurrentUserAdmin());

        // V2.17.x/M-7：steering——run 进行中则注入当前生成而非另起并发 run
        if (agentService.steerRunning(request.getSessionId(), request.getMessage(), currentUserId)) {
            SseEmitter steered = new SseEmitter(30_000L);
            try {
                steered.send(SseEmitter.event().data(com.gewu.module.agent.dto.AgentStreamResponse.thought(
                        "[已注入当前生成] 你的消息已加入进行中的任务上下文，模型将在下一步看到它", 0)));
                steered.send(SseEmitter.event().data(com.gewu.module.agent.dto.AgentStreamResponse.done(
                        "已注入当前生成中，将在本轮回答后生效", 0, java.util.List.of(), null, 0, 0)));
            } catch (Exception e) {
                log.warn("[M-7] steering 确认发送失败：{}", e.getMessage());
            }
            steered.complete();
            return steered;
        }

        SseEmitter emitter = new SseEmitter(300_000L);
        reactor.core.Disposable disposable = agentService.chatStream(
                request.getMessage(), request.getSystemPrompt(), request.getModelId(), request.getAgentId(),
                request.getSessionId(), currentUserId,
                request.getKnowledgeDocumentIds(), request.getKnowledgeBaseIds(),
                // V2.22.2：会话模式附件补齐——/chat/stream 已传（V2.22.1），session 端点漏传导致文档/图片丢失
                request.getImageKeys(), request.getFileKeys(), request.getRagTopK())
            .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
            .subscribe(
                event -> {
                    try {
                        emitter.send(SseEmitter.event().data(event));
                    } catch (Exception e) {
                        log.warn("SSE 发送失败（客户端断开）：{}", e.getMessage());
                    }
                },
                err -> emitter.completeWithError(err),
                emitter::complete
            );
        emitter.onCompletion(disposable::dispose);
        emitter.onTimeout(disposable::dispose);
        return emitter;
    }

    private AgentChatResponse toResponse(AgentResult result) {
        List<AgentChatResponse.IterationDetail> iterations = result.getIterations().stream()
                .map(it -> AgentChatResponse.IterationDetail.builder()
                        .iteration(it.getIteration())
                        .thought(it.getThought())
                        .toolName(it.getToolName())
                        .toolInput(it.getToolInput())
                        .observation(it.getObservation())
                        .build())
                .collect(Collectors.toList());

        return AgentChatResponse.builder()
                .finalAnswer(result.getFinalAnswer())
                .iterationCount(result.getIterationCount())
                .toolsUsed(result.getToolsUsed())
                .iterations(iterations)
                .modelId(result.getModelId())
                .build();
    }

    /**
     * V3.0.0 R10/TR3：@提及唤起——消息中 @agentId（存在且非当前目标）投递到其收件箱；
     * 目标为 Bot 时立即唤起消费（BotExecutionService.deliver 内建）。异常隔离不阻断主链路。
     */
    private void deliverMentions(String message, Long userId) {
        if (message == null || !message.contains("@")) {
            return;
        }
        try {
            String username = org.springframework.security.core.context.SecurityContextHolder
                    .getContext().getAuthentication() != null
                    ? org.springframework.security.core.context.SecurityContextHolder
                            .getContext().getAuthentication().getName() : "unknown";
            // COLL-01 修复（冒烟实证三缺陷）：① 正则禁数字开头导致 UUID 型 id（≈94%）永不匹配；
            // ② @名称（如 @t3-bot-01）不做名称→id 解析永不命中；③ 未命中静默跳过无日志。
            // 改为：@后宽松捕获 token（非空白），先按 id 直查、失败按名称查（registry 名称兜底），未命中 WARN。
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("@([^\\s@]{1,80})").matcher(message);
            java.util.Set<String> seen = new java.util.HashSet<>();
            while (m.find()) {
                String token = m.group(1);
                // 去尾标点（句读场景 "@t3-bot-01。"）
                token = token.replaceAll("[。，,.;！!？?：:)】\"']+$", "");
                if (token.isBlank() || !seen.add(token)) {
                    continue;
                }
                String agentId = token;
                if (agentRegistry.get(agentId) == null) {
                    String byName = agentRegistry.findIdByName(agentId);
                    if (byName != null) {
                        agentId = byName;
                    } else {
                        log.warn("[Mention] @{} 未匹配到任何 Agent（id 与名称均未命中），跳过投递", token);
                        continue;
                    }
                }
                String content = message.substring(m.start()).trim();
                botExecutionService.deliver(agentId, "user:" + username, content, null);
            }
        } catch (Exception e) {
            log.warn("[Mention] @提及投递失败（隔离）：{}", e.getMessage());
        }
    }

    /**
     * V3.0.0 R9 T9.4：受限 Agent 授权闸门（未授权拒绝，查库判定不信任缓存/JWT）。
     * 未受限（存量默认）或平台管理员直接放行；申请流程见 /api/agent/grants/request。
     */
    private void assertAgentGrant(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return;
        }
        if (!agentRegistry.isRestricted(agentId)) {
            return;
        }
        var auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        String username = auth != null ? auth.getName() : null;
        boolean admin = usageQuotaService.isCurrentUserAdmin();
        var state = agentGrantService.stateOf(agentId, username, admin);
        if (state != com.gewu.module.agent.service.AgentGrantService.GrantState.GRANTED) {
            throw new com.gewu.common.BizException(403,
                    state == com.gewu.module.agent.service.AgentGrantService.GrantState.PENDING
                            ? "Agent 「" + agentId + "」 的授权申请待管理员审批中"
                            : "无权使用受限 Agent 「" + agentId + "」，请先申请授权（POST /api/agent/grants/request/" + agentId + "）");
        }
    }

}

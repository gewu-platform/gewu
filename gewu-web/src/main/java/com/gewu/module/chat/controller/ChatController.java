package com.gewu.module.chat.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.client.LangChain4jConfig;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.common.R;
import com.gewu.module.chat.dto.*;
import com.gewu.module.chat.service.ChatAttachmentService;
import com.gewu.module.chat.service.CommandService;
import com.gewu.module.chat.service.ContextCompactService;
import com.gewu.module.chat.service.ConversationService;
import com.gewu.module.chat.service.StreamProgressService;
import com.gewu.module.monitor.service.UsageQuotaService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 聊天主链路 REST API（/api/chat）。
 *
 * <p>承载消息发送（同步 + SSE 流式）、斜杠命令执行、图片附件上传、健康探活四类端点。</p>
 *
 * <p>V2.5.0 重构：本类原为 586 行 / 27 端点的 God Controller，按资源边界拆为三个：
 * {@link ChatController}（消息收发）、{@link ChatSessionController}（会话生命周期）、
 * {@link ChatSettingsController}（压缩设置与模式/模型管理）。三者共享 /api/chat 前缀，
 * (verb, path) 组合互不重叠，对外契约完全不变。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    private final ConversationService conversationService;
    private final ContextCompactService contextCompactService;
    private final CommandService commandService;
    private final LangChain4jConfig langChain4jConfig;
    // V3.0.0 R1 T1.3：余额预检
    private final com.gewu.module.billing.service.TenantBillingService billingService;
    private final UsageQuotaService usageQuotaService;
    // V2.13.1：流式生成进度登记（刷新后前端查询「正在生成」状态）
    private final StreamProgressService streamProgressService;
    /** V2.5.0 M1.1：对话图片附件上传（写 MinIO，返回预签名 URL） */
    private final ChatAttachmentService attachmentService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * V2.5.0 M1.3：图片能力门禁。
     *
     * <p>纯文本模型收到图片时在此拦下并给可读提示——否则图片会被发到模型侧，
     * 换来一句晦涩的 API 报错或静默忽略，用户无法判断是“没传上去”还是“模型不看图”。</p>
     *
     * @param model      本次使用的模型 ID
     * @param imageKeys  图片 object key 列表
     */
    void assertImageCapability(String model, List<String> imageKeys) {
        if (imageKeys == null || imageKeys.isEmpty()) {
            return;
        }
    LangChain4jConfig.ModelConfig config = langChain4jConfig.getModels().get(model);
        if (config != null && config.supportsImage()) {
            return;
        }
        throw new BizException(ErrorCode.BAD_REQUEST.getCode(),
                "当前模型「" + model + "」不支持图片输入，请切换到视觉模型（或在模型管理中为其声明 image 能力）");
    }

    /**
     * 发送聊天消息
     */
    @PostMapping("/message")
    public R<ChatResponse> sendMessage(@RequestBody ChatRequest request) {
        log.info("收到聊天请求：sessionId={}, messageLength={}, model={}",
                request.getSessionId(),
                request.getMessage() != null ? request.getMessage().length() : 0,
                request.getModel());

        if (!StringUtils.hasText(request.getMessage())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "消息内容不能为空");
        }
        // V2.17.5/F-幂等：同步路径补齐 clientMsgId 去重（此前仅流式路径有——外部重放
        // 双 POST 同消息在同步路同样会双写 user 消息）。语义与流式一致：窗口内同 ID 拒收、
        // 未携带 ID 放行（向后兼容）、重复拒收不耗配额（在配额闸门前）
        if (!streamProgressService.tryRegisterClientMsgId(request.getClientMsgId())) {
            log.warn("clientMsgId 重复请求拒收（同步）：sessionId={}, clientMsgId={}, messageLength={}",
                    request.getSessionId(), request.getClientMsgId(),
                    request.getMessage() != null ? request.getMessage().length() : 0);
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "重复的请求，请勿重复发送");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检
        billingService.precheck(billingService.currentTenantId());

        // 如果没有会话 ID，创建新会话
        String sessionId = request.getSessionId();
        if (!StringUtils.hasText(sessionId)) {
            sessionId = conversationService.createSession();
            log.info("自动创建新会话：sessionId={}", sessionId);
        } else {
            // P0/IDOR：携带 sessionId 的请求必须做归属校验（对齐 /command/stream 闸门语义）
            conversationService.ensureAccessible(sessionId, currentUserId, usageQuotaService.isCurrentUserAdmin());
        }

        // 解析模型：请求指定 > 当前激活
        String model = StringUtils.hasText(request.getModel())
                ? request.getModel()
                : langChain4jConfig.getActiveModel();

        if (!langChain4jConfig.getModels().containsKey(model)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "未知模型 ID: " + model);
        }

        // V2.5.0 M1.3：图片能力门禁（纯文本模型发图给可读提示）
        assertImageCapability(model, request.getImageKeys());

        // T3.4 自动压缩：发送前估算超阈值则先压缩（失败不阻断对话）
        autoCompactIfNeeded(sessionId, currentUserId);

        // 多模态：图片已由 M1.2 链路消费（imageKeys → base64 → 模型）
        if (request.getImageKeys() != null && !request.getImageKeys().isEmpty()) {
            log.info("多模态请求：携带图片 {} 张（model={}）", request.getImageKeys().size(), model);
        }

        String response = conversationService.sendTextMessage(
                sessionId, request.getMessage(), request.getSystemPrompt(), model, currentUserId,
                request.getImageKeys(), request.getFileKeys());

        log.info("聊天响应成功：sessionId={}, responseLength={}, model={}",
                sessionId, response.length(), model);
        return R.success(ChatResponse.success(sessionId, response, model, false));
    }

    /**
     * 流式发送聊天消息（SSE 流式输出）
     */
    @PostMapping(value = "/message/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sendMessageStream(@RequestBody ChatRequest request) {
        log.info("收到流式聊天请求：sessionId={}, messageLength={}, model={}",
                request.getSessionId(),
                request.getMessage() != null ? request.getMessage().length() : 0,
                request.getModel());

        if (!StringUtils.hasText(request.getMessage())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "消息内容不能为空");
        }
        // V2.13.2 配套：clientMsgId 幂等去重——窗口内同 ID 重复 POST（外部重放/双触发）直接拒收，
        // 防 user 消息双写；未携带 ID 的旧客户端放行（向后兼容）
        if (!streamProgressService.tryRegisterClientMsgId(request.getClientMsgId())) {
            log.warn("clientMsgId 重复请求拒收：sessionId={}, clientMsgId={}, messageLength={}",
                    request.getSessionId(), request.getClientMsgId(),
                    request.getMessage() != null ? request.getMessage().length() : 0);
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "重复的请求，请勿重复发送");
        }
        // T6 配额闸门：超限 BizException(429)，不做预扣
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        usageQuotaService.checkQuota(currentUserId);
        // V3.0.0 R1 T1.3：余额预检
        billingService.precheck(billingService.currentTenantId());

        String sessionId = request.getSessionId();
        if (!StringUtils.hasText(sessionId)) {
            sessionId = conversationService.createSession();
        } else {
            // P0/IDOR：携带 sessionId 的请求必须做归属校验（对齐 /command/stream 闸门语义）
            conversationService.ensureAccessible(sessionId, currentUserId, usageQuotaService.isCurrentUserAdmin());
        }
        final String sessionIdFinal = sessionId;

        String model = StringUtils.hasText(request.getModel())
                ? request.getModel()
                : langChain4jConfig.getActiveModel();

        if (!langChain4jConfig.getModels().containsKey(model)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "未知模型 ID: " + model);
        }

        // V2.5.0 M1.3：图片能力门禁（纯文本模型发图给可读提示）
        assertImageCapability(model, request.getImageKeys());

        // T3.4 自动压缩：发送前估算超阈值则先压缩（失败不阻断对话）
        autoCompactIfNeeded(sessionIdFinal, currentUserId);

        // SSE emitter，超时 5 分钟
        SseEmitter emitter = new SseEmitter(5 * 60 * 1000L);

        StringBuilder fullReply = new StringBuilder();
        AtomicInteger inputTokens = new AtomicInteger(0);
        AtomicInteger outputTokens = new AtomicInteger(0);

        try {
            reactor.core.Disposable disposable = conversationService.streamTextMessage(sessionIdFinal, request.getMessage(),
                            request.getSystemPrompt(), model, currentUserId,
                            request.getImageKeys(), request.getFileKeys())
                    .doOnNext(chunk -> {
                        try {
                            if (chunk != null) {
                                fullReply.append(chunk);
                            }
                            String json = objectMapper.writeValueAsString(
                                    ChatStreamResponse.chunk(sessionIdFinal, chunk));
                            emitter.send(SseEmitter.event().name("message").data(json));
                        } catch (Exception e) {
                            log.error("SSE 发送失败：{}", e.getMessage());
                        }
                    })
                    .doOnError(err -> {
                        try {
                            String json = objectMapper.writeValueAsString(
                                    ChatStreamResponse.error(sessionIdFinal, err.getMessage()));
                            emitter.send(SseEmitter.event().name("error").data(json));
                        } catch (Exception e) {
                            log.error("SSE 错误发送失败：{}", e.getMessage());
                        }
                        emitter.completeWithError(err);
                    })
                    .doOnComplete(() -> {
                        try {
                            String reply = fullReply.toString();
                            outputTokens.set(reply.length() / 4);
                            inputTokens.set(request.getMessage().length() / 4);
                            String json = objectMapper.writeValueAsString(
                                    ChatStreamResponse.done(sessionIdFinal, reply, model,
                                            inputTokens.get(), outputTokens.get()));
                            emitter.send(SseEmitter.event().name("done").data(json));
                        } catch (Exception e) {
                            log.error("SSE 完成事件发送失败：{}", e.getMessage());
                        }
                        emitter.complete();
                    })
                    .subscribe();
            // P1/mid-01：客户端断开/超时即取消上游——模型调用停止，不再继续计费落库
            emitter.onCompletion(disposable::dispose);
            emitter.onTimeout(disposable::dispose);
            emitter.onError(t -> disposable.dispose());
        } catch (Exception e) {
            emitter.completeWithError(e);
        }

        return emitter;
    }

    /**
     * 流式执行斜杠命令（SSE：chunk 逐步过程 + done 收尾；/reset 的 done 带 newSessionId）
     */
    @PostMapping(value = "/command/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public reactor.core.publisher.Flux<String> executeCommand(@RequestBody ChatRequest request) {
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        String sessionId = request.getSessionId();
        if (!StringUtils.hasText(sessionId)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "命令需要会话上下文");
        }
        conversationService.ensureAccessible(sessionId, currentUserId, usageQuotaService.isCurrentUserAdmin());
        // 直接返回 Flux：Spring MVC 原生按 SSE data: 流式输出（SseEmitter 同步 subscribe 会在连接建立前丢事件）
        return commandService.execute(sessionId, request.getMessage(), currentUserId);
    }

    /**
     * 命令清单（前端 / 补全提示用）
     */
    @GetMapping("/commands")
    public R<List<com.gewu.module.chat.service.CommandService.CommandSpec>> listCommands() {
        return R.success(commandService.listCommands());
    }

    /**
     * V2.5.0 M1.1 / M2：上传对话附件（图片或文档，写 MinIO）
     *
     * <p>按扩展名分流：
     * 图片（jpg/jpeg/png/webp/gif）→ 返回预签名 URL，前端回填 imageKeys；
     * 文档（pdf/docx/txt/md）→ 返回 { key, url, name }，前端回填 fileKeys。
     * 单文件 ≤10MB。</p>
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<Map<String, Object>> uploadAttachment(@RequestParam("file") MultipartFile file) {
        Long currentUserId = usageQuotaService.resolveCurrentUserId();
        if (currentUserId == null) {
            throw new BizException(401, "请先登录");
        }

        String name = file.getOriginalFilename();
        String ext = ChatAttachmentService.extensionOf(name);
        Map<String, Object> result = new HashMap<>();

        if (ChatAttachmentService.allowedDocExtensions().contains(ext)) {
            Map<String, String> doc = attachmentService.uploadDocument(file);
            result.put("type", "document");
            result.put("key", doc.get("key"));
            result.put("url", doc.get("url"));
            result.put("name", doc.get("name"));
            result.put("maxSizeBytes", ChatAttachmentService.maxSizeBytes());
            return R.success("上传成功", result);
        }

        String url = attachmentService.uploadImage(file);
        result.put("type", "image");
        result.put("url", url);
        result.put("maxSizeBytes", ChatAttachmentService.maxSizeBytes());
        return R.success("上传成功", result);
    }

    /**
     * V2.13.1：流式生成状态查询——刷新后前端检测「尾部 user 无 assistant」时调用，
     * inFlight=true 显示"正在生成"占位并轮询，避免误导性的永久 typing 点。
     */
    @GetMapping("/stream-status")
    public R<Map<String, Object>> streamStatus(@RequestParam String sessionId) {
        Map<String, Object> result = new HashMap<>();
        result.put("inFlight", streamProgressService.isInFlight(sessionId));
        result.put("startedAt", streamProgressService.startedAt(sessionId));
        return R.success(result);
    }

    /**
     * 健康检查
     */
    @GetMapping("/health")
    public R<Map<String, Object>> health() {
        Map<String, Object> result = new HashMap<>();
        String activeModelId = langChain4jConfig.getActiveModel();
        LangChain4jConfig.ModelConfig activeConfig = langChain4jConfig.getModels().get(activeModelId);

        result.put("status", "UP");
        result.put("activeModel", activeModelId);
        result.put("activeModelName", activeConfig != null ? activeConfig.getModelName() : "unknown");
        result.put("activeProvider", activeConfig != null ? activeConfig.getProvider() : "unknown");
        result.put("apiKeyConfigured", activeConfig != null && StringUtils.hasText(activeConfig.getApiKey()));
        result.put("currentMode", "text");
        result.put("timestamp", System.currentTimeMillis());
        return R.success(result);
    }

    /**
     * T3.4 自动压缩钩子：autoCompact 开且估算 token 超阈值时，先压缩再放行发送。
     * 压缩失败仅记日志不阻断（对话可用性优先）。
     */
    private void autoCompactIfNeeded(String sessionId, Long userId) {
        try {
            if (contextCompactService.shouldAutoCompact(sessionId, userId)) {
                java.util.Map<String, Object> conf = contextCompactService.loadUserSettings(userId);
                int keep = ((Number) conf.get("keepRecent")).intValue();
                log.info("[T3.4] 自动压缩触发：sessionId={}, keepRecent={}", sessionId, keep);
                contextCompactService.compact(sessionId, userId, keep);
            }
        } catch (Exception e) {
            log.warn("[T3.4] 自动压缩失败（不阻断对话）：sessionId={}, err={}", sessionId, e.getMessage());
        }
    }

}

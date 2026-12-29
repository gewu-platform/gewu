package com.gewu.module.chat.service;

import com.gewu.client.LangChain4jConfig;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.infrastructure.storage.FileStorage;
import com.gewu.module.chat.entity.ChatMessage;
import com.gewu.module.knowledge.service.DocumentParseService;
import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.monitor.service.LlmMonitorService;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * 会话上下文管理服务（数据库版本）
 * LangChain4j 实现：从数据库加载历史消息构建上下文
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationService {

    private final LangChain4jConfig langChain4jConfig;
    private final ChatSessionService sessionService;
    private final ChatMessageService messageService;
    private final TokenUsageService tokenUsageService;
    // V3.0.0 R1 T1.4：chat 入口计费
    private final com.gewu.module.billing.service.TenantBillingService billingService;
    private final LlmMonitorService llmMonitorService;
    /** V2.23.0 MA2：记忆候选提交钩子（写路径与回复路径分离，失败永不阻塞） */
    private final MemoryCandidateHook memoryCandidateHook;
    private final StreamProgressService streamProgressService;
    /** V2.5.0 M1.2：图片从 MinIO 读出后以 base64 传入模型（云端无法访问自部署地址） */
    private final FileStorage fileStorage;
    /** V2.5.0 M2：文档文本抽取（复用知识库解析器，不新建重复实现） */
    private final DocumentParseService documentParseService;

    /** V2.22.1 P1：附件预算/扫描件降级配置（chat.attachment.*，运营可配） */
    private final ChatAttachmentService chatAttachmentService;
    /** V2.16.0 T2：会话标题异步生成（@Resource by-name 注入 memoryExecutor；轻量池，失败静默） */
    @jakarta.annotation.Resource
    private java.util.concurrent.Executor memoryExecutor;

    /** V2.16.0 T2：标题生成 prompt——只输出标题文本（≤12 字、无引号、无标点结尾） */
    static final String TITLE_PROMPT_TEMPLATE =
            "请为下面的对话拟一个不超过12个字的标题。只输出标题文本本身：不要引号、不要书名号、"
                    + "不要'标题：'前缀、不要句末标点。\\n\\n用户：%s\\n\\n助手：%s";

    /** V2.16.0 T2：标题生成 LLM 请求超时（秒）——超时/失败静默保留占位名 */
    static final long TITLE_TIMEOUT_SECONDS = 10;

    /**
     * 创建新会话
     */
    @Transactional
    public String createSession() {
        return createSession(null, null, null);
    }

    /**
     * 创建新会话（带参数）
     */
    @Transactional
    public String createSession(String mode, String model, String systemPrompt) {
        return createSession(mode, model, systemPrompt, null);
    }

    /**
     * T1.1：创建会话（仅归属，mode/model 走默认）
     */
    @Transactional
    public String createSession(Long userId) {
        return createSession(null, null, null, userId);
    }

    /**
     * T1.1：创建会话（带归属）——userId 来自服务端解析的当前登录账号
     */
    @Transactional
    public String createSession(String mode, String model, String systemPrompt, Long userId) {
        String sessionId = UUID.randomUUID().toString();

        if (mode == null) {
            mode = "text";
        }
        if (model == null) {
            model = langChain4jConfig.getActiveModel();
        }

        sessionService.createSession(sessionId, mode, model, systemPrompt, userId);
        log.info("创建会话成功：sessionId={}, mode={}, model={}, userId={}", sessionId, mode, model, userId);
        return sessionId;
    }


    /**
     * V1.1.0 C1/T1.2：派生子会话——克隆父 systemPrompt + context_summary 作为起点，父子独立演进。
     * 编排树仅一层：父会话已是派生子会话时禁止再派生（对齐 V2.0.0 Non-Goals）。
     */
    @Transactional
    public String deriveSession(String parentSessionId, Long userId) {
        ChatSession parent = sessionService.getSession(parentSessionId);
        if (parent == null) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "父会话不存在：" + parentSessionId);
        }
        if (StringUtils.hasText(parent.getParentSessionId())) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "仅支持一层派生：当前会话已是子会话");
        }
        // 无压缩摘要时，取最近 N 条未压缩消息做机械摘录（预算截断）作为派生起点
        String summary = parent.getContextSummary();
        if (!StringUtils.hasText(summary)) {
            summary = buildRecentDigest(parentSessionId, 10, 2000);
        }
        String childId = createSession(parent.getMode(), parent.getModel(), parent.getSystemPrompt(), userId);
        ChatSession child = sessionService.getSession(childId);
        child.setParentSessionId(parentSessionId);
        // V2.7.0 P23：子会话继承父会话分组（否则派生会话落入默认组，与父会话分离）
        child.setGroupName(parent.getGroupName());
        if (StringUtils.hasText(summary)) {
            child.setContextSummary(summary);
        }
        sessionService.updateSession(child);
        log.info("派生子会话成功：childId={}, parentId={}, userId={}", childId, parentSessionId, userId);
        return childId;
    }

    /**
     * V1.1.0 C1/T1.2：最近消息机械摘录（无 context_summary 时的派生起点）
     */
    private String buildRecentDigest(String sessionId, int limit, int budgetChars) {
        List<ChatMessage> all = messageService.getMessagesBySessionId(sessionId);
        if (all == null || all.isEmpty()) {
            return null;
        }
        int from = Math.max(0, all.size() - limit);
        StringBuilder sb = new StringBuilder();
        for (ChatMessage m : all.subList(from, all.size())) {
            if (m.getCompressed() != null && m.getCompressed() == 1) {
                continue;
            }
            String role = "user".equals(m.getRole()) ? "用户" : "助手";
            String c = m.getContent() == null ? "" : m.getContent().replaceAll("\\s+", " ").trim();
            if (c.isEmpty()) {
                continue;
            }
            if (c.length() > 200) {
                c = c.substring(0, 200) + "…";
            }
            sb.append(role).append("：").append(c).append('\n');
            if (sb.length() > budgetChars) {
                break;
            }
        }
        String s = sb.toString().trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * V1.1.0 C1/T1.4：子会话完成后自动回传结果摘要到父会话（只向上一层，防循环）。
     * 落库为 user 角色 + 「[子会话结果]」前缀：历史构建只映射 user/assistant，
     * user 角色确保父会话下一轮 LLM 上下文自然包含结论（system 角色会被历史构建跳过）。
     * 回传消息不走 saveExchangeAndStats，天然不触发对祖父会话的再回传。
     */
    public void propagateToParent(String childSessionId, String finalAnswer) {
        try {
            ChatSession child = sessionService.getSession(childSessionId);
            if (child == null || !StringUtils.hasText(child.getParentSessionId())) {
                return;
            }
            ChatSession parent = sessionService.getSession(child.getParentSessionId());
            if (parent == null) {
                return;
            }
            String digest = finalAnswer == null ? "" : finalAnswer.trim();
            if (digest.length() > 2000) {
                digest = digest.substring(0, 2000) + "…（已截断）";
            }
            String title = StringUtils.hasText(child.getRemark()) ? child.getRemark() : childSessionId;
            String content = "[子会话结果] 来自子会话「" + title + "」：" + digest;
            messageService.saveMessage(parent.getId(), "user", content, "text", null,
                    child.getModel(), content.length() / 4, 0, null,
                    UUID.randomUUID().toString(), null);
            sessionService.incrementMessageCount(parent.getId());
            log.info("子会话结果已回传父会话：child={}, parent={}", childSessionId, parent.getId());
        } catch (Exception e) {
            log.warn("子会话结果回传失败（不阻断主流程）：child={}, err={}", childSessionId, e.getMessage());
        }
    }

    /**
     * V2.5.0 M1.2：构造用户消息——无图时纯文本，有图时图文混合。
     *
     * <p>为何必须 base64：预签名 URL 指向自部署 MinIO，云端视觉模型无法访问，
     * 只能由后端读出字节后随请求传入。MIME 从对象键扩展名推导。</p>
     *
     * @param text      文本内容
     * @param imageKeys object key 列表（可为 null/空）
     */
    UserMessage buildUserMessage(String text, java.util.List<String> imageKeys) {
        if (imageKeys == null || imageKeys.isEmpty()) {
            return UserMessage.from(text);
        }
        java.util.List<dev.langchain4j.data.message.Content> contents = new ArrayList<>();
        contents.add(dev.langchain4j.data.message.TextContent.from(text));
        int attached = 0;
        for (String key : imageKeys) {
            if (!StringUtils.hasText(key)) {
                continue;
            }
            try (var in = fileStorage.get(key)) {
                byte[] bytes = in.readAllBytes();
                String mime = mimeTypeOf(key);
                contents.add(ImageContent.from(Base64.getEncoder().encodeToString(bytes), mime));
                attached++;
            } catch (Exception e) {
                // 单张图失败不阻断对话（与 RAG 检索失败的降级口径一致）
                log.warn("图片附件读取失败（已跳过）：key={}, err={}", key, e.getMessage());
            }
        }
        log.info("[Multimodal] 本次请求携带图片 {} / {} 张", attached, imageKeys.size());
        return UserMessage.from(contents);
    }

    /** 由 object key 推导 MIME（仅覆盖白名单内的图片类型） */
    public static String mimeTypeOf(String key) {
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }

    /**
     * V2.5.0 M2：读取文档附件并抽取文本，拼接为上下文注入块。
     *
     * <p>与知识库 RAG 的区别：RAG 是「切片 + 向量检索 + 命中片段注入」，
     * 本方法是「全文抽取 + 直接注入本次对话」——适合用户只想让模型读这一两份文件的场景，
     * 不进向量库、不产生 KnowledgeDocument 记录、不污染后续检索。</p>
     *
     * <p>体积控制：总注入字符数有限额（见 maxInjectChars），超出截断并告知模型。</p>
     *
     * @param fileKeys 文档 object key 列表
     * @return 注入块（无有效文档时返回 null）
     */
    String buildDocumentContext(java.util.List<String> fileKeys) {
        return buildDocumentAttachments(fileKeys).context();
    }

    /**
     * V2.22.1 P1：文档附件注入结果——文本上下文 + 扫描件页图 keys + 解析失败清单（disposition）。
     *
     * @param context       注入块（可为 null）
     * @param pageImageKeys 扫描件 PDF 页图 object keys（并入多模态 imageKeys 链路）
     * @param failed        解析失败/被跳过的文档描述（用户可见的 disposition）
     */
    public record DocAttachmentInjection(String context, java.util.List<String> pageImageKeys,
                                  java.util.List<String> failed) {
    }

    public DocAttachmentInjection buildDocumentAttachments(java.util.List<String> fileKeys) {
        if (fileKeys == null || fileKeys.isEmpty()) {
            return new DocAttachmentInjection(null, java.util.List.of(), java.util.List.of());
        }
        StringBuilder sb = new StringBuilder();
        int budget = chatAttachmentService.configuredMaxInjectChars();
        int included = 0;
        java.util.List<String> pageImageKeys = new java.util.ArrayList<>();
        java.util.List<String> failed = new java.util.ArrayList<>();
        java.util.List<String> scanNotes = new java.util.ArrayList<>();

        for (String key : fileKeys) {
            if (!StringUtils.hasText(key) || budget <= 0) {
                continue;
            }
            String fileName = fileNameOf(key);
            try (var in = fileStorage.get(key)) {
                String text = documentParseService.extractText(fileName, in);
                boolean scannedPdf = false;
                // P1 扫描件降级：PDF 文本不足（< minPdfTextChars）→ 页图走 vision 链路
                if (fileName.toLowerCase().endsWith(".pdf")
                        && (text == null || text.isBlank()
                            || text.length() < chatAttachmentService.minPdfTextChars())) {
                    try (var pdfIn = fileStorage.get(key)) {
                        var pages = documentParseService.renderPdfPagesAsBase64Png(
                                pdfIn, chatAttachmentService.scanPdfMaxPages());
                        for (var page : pages) {
                            String pngKey = "chat/files/" + java.time.LocalDate.now()
                                    .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                                    + "/" + java.util.UUID.randomUUID() + "-p" + page.page() + ".png";
                            byte[] png = java.util.Base64.getDecoder().decode(page.pngBase64());
                            fileStorage.put(pngKey,
                                    new java.io.ByteArrayInputStream(png), (long) png.length, "image/png");
                            pageImageKeys.add(pngKey);
                        }
                        scannedPdf = !pages.isEmpty();
                    } catch (Exception pe) {
                        log.warn("扫描件页图渲染失败（跳过）：key={}, err={}", key, pe.getMessage());
                    }
                }
                if ((text == null || text.isBlank()) && !scannedPdf) {
                    log.warn("文档解析结果为空（已跳过）：key={}", key);
                    failed.add(fileName + (fileName.toLowerCase().endsWith(".pdf")
                            ? "（解析结果为空——可能是扫描件，页图渲染失败）"
                            : "（解析结果为空）"));
                    continue;
                }
                if (text != null && !text.isBlank()) {
                    String trimmed = text.length() > budget ? text.substring(0, budget) : text;
                    String truncated = text.length() > budget ? "，文本已截断" : "";
                    sb.append("\n--- 附件：").append(fileName).append(truncated).append(" ---\n")
                      .append(trimmed).append('\n');
                    budget -= trimmed.length();
                    included++;
                    log.info("文档附件已注入：key={}, chars={}, 剩余预算={}", key, trimmed.length(), budget);
                }
                if (scannedPdf) {
                    // P1：扫描件提示独立于文本块（included=0 时也要可见）
                    scanNotes.add("[附件 " + fileName
                            + " 为扫描件：文本不足，已将 " + pageImageKeys.size()
                            + " 页渲染为图片供视觉模型阅读]");
                }
            } catch (Exception e) {
                // 单片失败不阻断对话（与图片附件、RAG 检索的降级口径一致），但显式上报
                log.warn("文档附件读取/解析失败（已跳过）：key={}, err={}", key, e.getMessage());
                failed.add(fileName + "（解析失败：" + e.getMessage() + "）");
            }
        }

        if (included == 0 && pageImageKeys.isEmpty() && failed.isEmpty() && scanNotes.isEmpty()) {
            return new DocAttachmentInjection(null, java.util.List.of(), java.util.List.of());
        }
        StringBuilder head = new StringBuilder();
        if (included > 0) {
            head.append("以下是用户本次随对话上传的文档内容（仅供参考，不要虚构未提及的内容）：\n").append(sb);
        }
        for (String note : scanNotes) {
            head.append("\n").append(note).append('\n');
        }
        // P1 disposition：解析失败清单显式告知模型与用户
        if (!failed.isEmpty()) {
            head.append("\n[注意] 以下附件未能解析，请在回复中告知用户：\n");
            for (String f : failed) {
                head.append("- ").append(f).append('\n');
            }
        }
        return new DocAttachmentInjection(head.isEmpty() ? null : head.toString(),
                java.util.List.copyOf(pageImageKeys), java.util.List.copyOf(failed));
    }

    /** 从 object key 取文件名（末段）用于展示与扩展名判定 */
    public static String fileNameOf(String key) {
        if (key == null) {
            return "";
        }
        int i = key.lastIndexOf('/');
        return i >= 0 ? key.substring(i + 1) : key;
    }

    /**
     * V2.22.2：fileKeys → 原始文件名列表（用户消息 doc_names 落库用）。
     * key 末段即上传时保留的原始文件名（ChatAttachmentService 上传时以原名建 key）。
     */
    public static java.util.List<String> docNamesOf(java.util.List<String> fileKeys) {
        if (fileKeys == null || fileKeys.isEmpty()) {
            return null;
        }
        return fileKeys.stream().map(ConversationService::fileNameOf)
                .filter(n -> n != null && !n.isBlank()).collect(java.util.stream.Collectors.toList());
    }

    /**
     * 图片 object key 列表 → JSON 数组字符串（存入 chat_message.image_urls 列）。
     *
     * <p>该列是历史遗留命名（原名 image_urls），V2.5.0 起存 object key 而非 URL；
     * 前端展示时按需换取预签名链接。手写序列化避免为一个字段引入 Jackson 依赖。</p>
     */
    public static String toJsonArray(java.util.List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"')
              .append(keys.get(i).replace("\\", "\\\\").replace("\"", "\\\""))
              .append('"');
        }
        return sb.append(']').toString();
    }

    /**
     * 发送文本消息并获取回复（支持指定模型）
     */
    @Transactional
    public String sendTextMessage(String sessionId, String message, String systemPrompt, String modelId, Long userId) {
        return sendTextMessage(sessionId, message, systemPrompt, modelId, userId, null);
    }

    /**
     * 发送消息（支持图片附件，V2.5.0 M1.2）
     */
    @Transactional
    public String sendTextMessage(String sessionId, String message, String systemPrompt, String modelId,
                                  Long userId, java.util.List<String> imageKeys) {
        return sendTextMessage(sessionId, message, systemPrompt, modelId, userId, imageKeys, null);
    }

    /**
     * 发送消息（支持图片 + 文档附件，V2.5.0 M2）。
     *
     * <p>P1/mid-04：移除方法级 @Transactional——原事务把 LLM HTTP 调用（可达数十秒）包进
     * 事务内，长时间占用 Hikari 连接（默认池 20），高并发下连接池耗尽拖垮全站。
     * 拆分后：读历史/构建上下文无事务（只读安全），LLM 调用无事务，
     * 落库由 {@code ChatMessageService.saveMessage} 的方法级短事务各自保证；
     * user/assistant 两条消息的原子性放宽为独立短事务（LLM 中断时用户消息已留痕——
     * 与流式路径 V2.13.1 的落库语义一致）。</p>
     */
    public String sendTextMessage(String sessionId, String message, String systemPrompt, String modelId,
                                  Long userId, java.util.List<String> imageKeys,
                                  java.util.List<String> fileKeys) {
        if (!StringUtils.hasText(sessionId)) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话 ID 不能为空");
        }

        ChatSession session = sessionService.getSession(sessionId);
        if (session == null) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话不存在：" + sessionId);
        }

        // 从数据库加载历史消息，构建 LangChain4j 上下文（T3：跳过 compressed，摘要置顶）
        List<ChatMessage> historyEntities = messageService.getMessagesBySessionId(sessionId);
        List<dev.langchain4j.data.message.ChatMessage> messages = new ArrayList<>();

        String compactSummary = session.getContextSummary();
        if (StringUtils.hasText(compactSummary)) {
            messages.add(SystemMessage.from("【早前对话摘要】\n" + compactSummary));
        }
        for (ChatMessage entity : historyEntities) {
            if (entity.getCompressed() != null && entity.getCompressed() == 1) {
                continue; // T3 上下文压缩：已并入摘要的消息不进 LLM 上下文
            }
            if ("user".equals(entity.getRole())) {
                messages.add(UserMessage.from(entity.getContent()));
            } else if ("assistant".equals(entity.getRole())) {
                messages.add(AiMessage.from(entity.getContent()));
            }
        }

        // 新对话且提供系统提示词时，插入系统消息
        if (messages.isEmpty() && StringUtils.hasText(systemPrompt)) {
            messages.add(0, SystemMessage.from(systemPrompt));
        }

        // V2.22.1 P1：文档附件注入（文本上下文 + 扫描件页图 + 失败 disposition）
        var docAttach = buildDocumentAttachments(fileKeys);
        if (docAttach.context() != null) {
            messages.add(SystemMessage.from(docAttach.context()));
        }
        // P1 扫描件页图并入多模态 imageKeys 链路（模型需 vision 能力；capability 校验仍在入口层）
        java.util.List<String> effectiveImageKeys = new java.util.ArrayList<>(imageKeys == null ? java.util.List.of() : imageKeys);
        effectiveImageKeys.addAll(docAttach.pageImageKeys());

        // 添加用户消息（V2.5.0 M1.2：有图时构造图文混合消息）
        messages.add(buildUserMessage(message, effectiveImageKeys));

        // 调用 AI（LangChain4j ChatModel）
        String replyText;
        long startTime = System.currentTimeMillis();
        try {
            replyText = langChain4jConfig.getChatModel(modelId).chat(messages).aiMessage().text();
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - startTime;
            log.error("AI 调用失败：modelId={}, latency={}ms, error={}", modelId, latency, e.getMessage(), e);
            throw new BizException(ErrorCode.API_RESPONSE_ERROR.getCode(),
                    "调用 " + modelId + " 失败：" + e.getMessage());
        }
        long latency = System.currentTimeMillis() - startTime;

        if (!StringUtils.hasText(replyText)) {
            throw new BizException(ErrorCode.API_RESPONSE_ERROR.getCode(), "AI 服务返回空响应");
        }

        return saveExchangeAndStats(sessionId, message, replyText, modelId, latency, userId);
    }

    /**
     * 流式发送文本消息（SSE 流式输出）
     */
    public Flux<String> streamTextMessage(String sessionId, String message, String systemPrompt, String modelId, Long userId) {
        return streamTextMessage(sessionId, message, systemPrompt, modelId, userId, null);
    }

    /**
     * 流式发送消息（支持图片 + 文档附件，V2.5.0 M2）
     */
    public Flux<String> streamTextMessage(String sessionId, String message, String systemPrompt, String modelId,
                                          Long userId, java.util.List<String> imageKeys) {
        return streamTextMessage(sessionId, message, systemPrompt, modelId, userId, imageKeys, null);
    }

    /**
     * 流式发送消息（完整参数版）
     */
    public Flux<String> streamTextMessage(String sessionId, String message, String systemPrompt, String modelId,
                                          Long userId, java.util.List<String> imageKeys,
                                          java.util.List<String> fileKeys) {
        if (!StringUtils.hasText(sessionId)) {
            return Flux.error(new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话 ID 不能为空"));
        }

        ChatSession session = sessionService.getSession(sessionId);
        if (session == null) {
            return Flux.error(new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话不存在：" + sessionId));
        }

        // 从数据库加载历史消息（T3：跳过 compressed，摘要置顶）
        List<ChatMessage> historyEntities = messageService.getMessagesBySessionId(sessionId);
        List<dev.langchain4j.data.message.ChatMessage> messages = new ArrayList<>();

        String compactSummary = session.getContextSummary();
        if (StringUtils.hasText(compactSummary)) {
            messages.add(SystemMessage.from("【早前对话摘要】\n" + compactSummary));
        }
        for (ChatMessage entity : historyEntities) {
            if (entity.getCompressed() != null && entity.getCompressed() == 1) {
                continue; // T3 上下文压缩：已并入摘要的消息不进 LLM 上下文
            }
            if ("user".equals(entity.getRole())) {
                messages.add(UserMessage.from(entity.getContent()));
            } else if ("assistant".equals(entity.getRole())) {
                messages.add(AiMessage.from(entity.getContent()));
            }
        }

        if (messages.isEmpty() && StringUtils.hasText(systemPrompt)) {
            messages.add(0, SystemMessage.from(systemPrompt));
        }

        // V2.22.1 P1：文档附件注入（文本上下文 + 扫描件页图 + 失败 disposition）
        var docAttach = buildDocumentAttachments(fileKeys);
        if (docAttach.context() != null) {
            messages.add(SystemMessage.from(docAttach.context()));
        }
        // P1 扫描件页图并入多模态 imageKeys 链路（模型需 vision 能力；capability 校验仍在入口层）
        java.util.List<String> effectiveImageKeys = new java.util.ArrayList<>(imageKeys == null ? java.util.List.of() : imageKeys);
        effectiveImageKeys.addAll(docAttach.pageImageKeys());

        // V2.5.0 M1.2：有图时构造图文混合消息
        messages.add(buildUserMessage(message, effectiveImageKeys));

        // V2.13.1 修复：流式入口先落 user（即使 LLM 中断也留痕），完成时 saveExchangeAndStats
        // 只补 assistant + 统计——避免同一次发送写两条 user（刷新后由 1 条变 2 条）
        messageService.saveMessage(
                sessionId, "user", message, imageKeys != null && !imageKeys.isEmpty() ? "multimodal" : "text",
                imageKeys != null && !imageKeys.isEmpty() ? toJsonArray(imageKeys) : null,
                modelId, message.length() / 4, 0, null,
                UUID.randomUUID().toString(), userId
        );

        // V2.16.0 T1：流式路径占位名在入口写（同步）——用户发送瞬间会话列表即显示有意义的名字；
        // LLM 标题升级在 onCompleteResponse 的 saveExchangeAndStats 里触发（此处 assistantReply 尚不存在）
        writePlaceholderIfNeeded(sessionId, message);

        Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
        // V2.13.1：登记在途生成——刷新后前端可查询「正在生成」状态（流完成/失败时注销）
        streamProgressService.start(sessionId);
        StringBuilder fullReply = new StringBuilder();
        long startTime = System.currentTimeMillis();

        // LangChain4j StreamingChatModel 流式调用
        ChatRequest chatRequest = ChatRequest.builder().messages(messages).build();
        langChain4jConfig.getStreamingChatModel(modelId).chat(chatRequest, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                if (partialResponse != null) {
                    fullReply.append(partialResponse);
                }
                sink.tryEmitNext(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                String replyText = fullReply.toString();
                long latency = System.currentTimeMillis() - startTime;

                if (StringUtils.hasText(replyText)) {
                    try {
                        saveExchangeAndStats(sessionId, message, replyText, modelId, latency, userId, false);
                    } catch (Exception e) {
                        log.error("流式完成后保存统计失败：{}", e.getMessage(), e);
                    }
                } else {
                    // V2.13.1：空回复可观测——上游（NewAPI/GLM 实测偶发）返回 200 空流时静默成功，
                    // 用户侧只见空白回答无任何痕迹；补 WARN + 监控埋点（status=empty_reply）
                    log.warn("流式回复为空：sessionId={}, modelId={}, latency={}ms（上游返回空流，未落库）",
                            sessionId, modelId, latency);
                    llmMonitorService.asyncRecordCall(
                            sessionId, modelId, null,
                            message.length() / 4, 0, latency,
                            "empty_reply", "上游返回空流（reply 为空），未落库",
                            message, "", userId, null
                    );
                }
                sink.tryEmitComplete();
                streamProgressService.finish(sessionId);
            }

            @Override
            public void onError(Throwable error) {
                sink.tryEmitError(error);
                streamProgressService.finish(sessionId);
            }
        });

        return sink.asFlux();
    }

    /**
     * 保存一轮对话（user + assistant 消息）并更新统计
     */
    private String saveExchangeAndStats(String sessionId, String userMessage, String replyText,
                                        String modelId, long latency, Long userId) {
        return saveExchangeAndStats(sessionId, userMessage, replyText, modelId, latency, userId, true);
    }

    /**
     * V2.13.1：saveUserMessage=false 用于流式路径——user 已在入口落库，此处只补 assistant + 统计。
     */
    private String saveExchangeAndStats(String sessionId, String userMessage, String replyText,
                                        String modelId, long latency, Long userId, boolean saveUserMessage) {
        int inputTokens = userMessage.length() / 4;
        int outputTokens = replyText.length() / 4;

        if (saveUserMessage) {
            messageService.saveMessage(
                    sessionId, "user", userMessage, "text", null,
                    modelId, inputTokens, 0, null,
                    UUID.randomUUID().toString(), userId
            );
        }

        // 保存 AI 回复
        ChatMessage aiMessage = messageService.saveMessage(
                sessionId, "assistant", replyText, "text", null,
                modelId, 0, outputTokens, "stop",
                UUID.randomUUID().toString(), null
        );

        // 更新会话统计
        sessionService.incrementMessageCount(sessionId);
        sessionService.updateTokenStats(sessionId, inputTokens, outputTokens);

        // 记录 Token 使用（V2.12.0 R2/T2.1：chat 链路无轮次 runId 来源，传 null 保持兼容，行为零改变）
        if (aiMessage.getId() != null) {
            tokenUsageService.recordUsage(
                    sessionId, aiMessage.getId(), modelId,
                    inputTokens, outputTokens, 0, null
            );
            // V3.0.0 R1 T1.3/T1.4：chat 入口计费（后扣，幂等键 usage.id；失败旁路）
            try {
                java.math.BigDecimal cost = com.gewu.module.billing.service.PricingResolver.calculate(
                        modelId, inputTokens, outputTokens);
                if (cost.signum() > 0) {
                    billingService.chargeUsage(billingService.currentTenantId(), aiMessage.getId(), null,
                            modelId, inputTokens, outputTokens, cost, "chat session " + sessionId);
                }
            } catch (Exception billError) {
                log.warn("[R1] chat 计费旁路失败（不阻断）：{}", billError.getMessage());
            }
        }

        // 异步记录 LLM 调用日志（P6 监控埋点，不阻塞主流程；sync/stream 两路在此汇合）
        llmMonitorService.asyncRecordCall(
                sessionId, modelId, null,
                inputTokens, outputTokens, latency,
                "success", null,
                userMessage, replyText, userId, null
        );

        log.info("对话完成：sessionId={}, latency={}ms, in={}, out={}",
                sessionId, latency, inputTokens, outputTokens);
        // V1.1.0 C1/T1.4：子会话完成后自动回传结果摘要到父会话（sync/stream 两路汇合点，只向上一层）
        propagateToParent(sessionId, replyText);
        // V2.16.0 T1/T2：标题升级（sync 路径 saveUserMessage=true；流式路径入口已处理占位名，
        // 此处 saveUserMessage=false 会话 remark 已有占位名，maybeWrite 幂等跳过）
        maybeWritePlaceholderAndScheduleUpgrade(sessionId, userMessage, replyText, modelId);
        // V2.23.0 MA2：记忆候选提交（写路径与回复路径分离——钩子只入暂存表，永不阻塞回复；
        // 失败静默降级；cron/子Agent 会话在 MemoryCandidateService 内被 session-kind 门控拦截）
        memoryCandidateHook.onExchangeCompleted(sessionId, userId, userMessage, replyText);
        return replyText;
    }

    /**
     * V2.16.0 T1：占位名写入（幂等）——remark 为空时写首条用户消息前 12 码点。
     * 已有标题（占位名已写/用户已改名/历史会话）跳过，零开销。
     *
     * @return 本次是否新写了占位名（写过的轮次返回 false）
     */
    private boolean writePlaceholderIfNeeded(String sessionId, String userMessage) {
        try {
            ChatSession session = sessionService.getSession(sessionId);
            if (session == null || org.springframework.util.StringUtils.hasText(session.getRemark())) {
                return false;
            }
            sessionService.renameSession(sessionId, ChatSessionService.buildPlaceholderTitle(userMessage));
            return true;
        } catch (Exception e) {
            log.info("会话标题占位写入失败（不影响主流程）：sessionId={}, err={}", sessionId, e.getMessage());
            return false;
        }
    }

    /**
     * V2.16.0 T1/T2：标题升级编排（saveExchangeAndStats 汇合点调用）。
     *
     * <p>占位名缺失时先补写（LlmTitle 升级需要占位名做 CAS 锚点——历史存量会话 remark 为
     * NULL 也会在首条回复完成后获得占位名，再升级为 LLM 标题）；已有标题则幂等跳过。</p>
     */
    private void maybeWritePlaceholderAndScheduleUpgrade(String sessionId, String userMessage,
                                                         String assistantReply, String modelId) {
        writePlaceholderIfNeeded(sessionId, userMessage);
        scheduleTitleUpgrade(sessionId, userMessage, assistantReply, modelId);
    }

    /**
     * V2.16.0：标题升级编排公开入口（Agent 会话模式挂点用）——占位名缺失时用首条
     * 用户消息补写（从消息表回查），再异步 LLM 升级；已有标题幂等跳过。
     * AgentService 侧经 Consumer 接线避免模块反向依赖。
     */
    public void upgradeSessionTitle(String sessionId) {
        try {
            if (!StringUtils.hasText(sessionId)) {
                return;
            }
            ChatSession session = sessionService.getSession(sessionId);
            if (session == null) {
                return;
            }
            if (StringUtils.hasText(session.getRemark())) {
                return; // 已有标题（占位/已升级/用户已改名），幂等跳过
            }
            // 从消息表回查首条用户消息生成占位名（Agent 链路拿不到当前消息文本，回查最稳）
            List<ChatMessage> msgs = messageService.getMessagesBySessionId(sessionId);
            String firstUser = msgs.stream()
                    .filter(m -> "user".equals(m.getRole()))
                    .map(ChatMessage::getContent)
                    .filter(StringUtils::hasText)
                    .findFirst().orElse(null);
            String placeholder = ChatSessionService.buildPlaceholderTitle(firstUser);
            sessionService.renameSession(sessionId, placeholder);
            String replyHint = msgs.stream()
                    .filter(m -> "assistant".equals(m.getRole()))
                    .map(ChatMessage::getContent)
                    .filter(StringUtils::hasText)
                    .findFirst().orElse(null);
            scheduleTitleUpgrade(sessionId, firstUser != null ? firstUser : placeholder, replyHint, session.getModel());
        } catch (Exception e) {
            log.info("Agent 会话标题升级编排失败（不影响主流程）：sessionId={}, err={}", sessionId, e.getMessage());
        }
    }

    /** V2.16.0 T2：异步 LLM 标题生成 + T3 CAS 写入（10s 超时，失败/超时静默保留占位名） */
    private void scheduleTitleUpgrade(String sessionId, String userMessage,
                                      String assistantReply, String modelId) {
        ChatSession session = sessionService.getSession(sessionId);
        if (session == null || !org.springframework.util.StringUtils.hasText(session.getRemark())) {
            return; // 无占位名基准（理论不可达，防御）——CAS 无锚点
        }
        String placeholder = session.getRemark();
        memoryExecutor.execute(() -> {
            java.util.concurrent.ExecutorService worker =
                    java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                String prompt = String.format(TITLE_PROMPT_TEMPLATE,
                        truncateForPrompt(userMessage), truncateForPrompt(assistantReply));
                java.util.concurrent.Future<String> future = worker.submit(() ->
                        langChain4jConfig.getChatModel(modelId)
                                .chat(dev.langchain4j.data.message.SystemMessage.from(prompt))
                                .aiMessage().text());
                String raw = future.get(TITLE_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
                String title = ChatSessionService.sanitizeLlmTitle(raw);
                if (title == null) {
                    log.info("标题生成结果清洗后为空，保留占位名：sessionId={}", sessionId);
                    return;
                }
                sessionService.upgradeTitleIfPlaceholder(sessionId, placeholder, title);
            } catch (java.util.concurrent.TimeoutException e) {
                log.info("标题生成超时（>{}s，静默保留占位名）：sessionId={}", TITLE_TIMEOUT_SECONDS, sessionId);
            } catch (Exception e) {
                log.info("标题生成失败（静默保留占位名）：sessionId={}, err={}", sessionId, e.getMessage());
            } finally {
                worker.shutdownNow();
            }
        });
    }

    /** V2.16.0：标题 prompt 输入截断（首条消息/回复过长时只取前 500 字符，控制 token） */
    private static String truncateForPrompt(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() > 500 ? t.substring(0, 500) : t;
    }

    /**
     * 清除会话历史
     */
    @Transactional
    public void clearSession(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话 ID 不能为空");
        }

        ChatSession session = sessionService.getSession(sessionId);
        if (session == null) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话不存在：" + sessionId);
        }

        messageService.deleteBySessionId(sessionId);

        // 重置会话统计
        session.setMessageCount(0);
        session.setInputTokens(0L);
        session.setOutputTokens(0L);
        sessionService.updateSession(session);

        log.info("清除会话历史：sessionId={}", sessionId);
    }

    /**
     * 删除会话（V2.13.1 修复：级联改递归）。
     *
     * <p>旧实现仅删一层（注释假设「子会话无子级」），agent 派生链路若产生多层父子
     * （子会话再派发/再派生）会漏删孙级。改用循环逐层收集与删除：支持任意深度，
     * 并防御性处理环状引用（visited 集合）。对标参考实现仓「子随父生命周期归档」语义。</p>
     */
    @Transactional
    public void deleteSession(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话 ID 不能为空");
        }

        ChatSession session = sessionService.getSession(sessionId);
        if (session == null) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话不存在：" + sessionId);
        }

        // V2.13.1：递归级联删除（BFS 逐层收集，支持多层树；visited 防环）
        java.util.Deque<String> queue = new java.util.ArrayDeque<>();
        java.util.Set<String> visited = new java.util.HashSet<>();
        queue.add(sessionId);
        visited.add(sessionId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            java.util.List<ChatSession> children = sessionService.getSessionsByParentId(current);
            for (ChatSession child : children) {
                if (visited.add(child.getId())) {
                    queue.add(child.getId());
                }
            }
            messageService.deleteBySessionId(current);
            sessionService.deleteSession(current);
            if (!current.equals(sessionId)) {
                log.info("级联删除子会话：childSessionId={}（根 {}）", current, sessionId);
            }
        }

        log.info("删除会话（含递归级联）：sessionId={}", sessionId);
    }

    /**
     * 分页获取会话
     */
    public List<ChatSession> getSessionsByPage(Integer page, Integer size) {
        return sessionService.getSessionsByPage(page, size);
    }

    /**
     * 获取会话总数
     */
    public long getSessionCount() {
        return sessionService.getSessionCount();
    }

    /**
     * 获取会话详情
     */
    public ChatSession getSession(String sessionId) {
        return sessionService.getSession(sessionId);
    }

    /**
     * 获取会话消息列表
     */
    public List<ChatMessage> getSessionMessages(String sessionId) {
        ChatSession session = getSession(sessionId);
        if (session == null) {
            return List.of();
        }
        return messageService.getMessagesBySessionId(sessionId);
    }

    /**
     * 获取或创建会话（用于会话复用）
     */
    @Transactional
    public String getOrCreateSession() {
        return sessionService.getOrCreateSession(null);
    }

    /**
     * T1.1：获取或创建会话（带归属）——复用判定限定在当前用户名下
     */
    public String getOrCreateSession(Long userId) {
        return sessionService.getOrCreateSession(userId);
    }

    /**
     * T1.2：当前用户的会话列表（替代全库分页拉取）
     */
    public List<ChatSession> getSessionsByUserId(Long userId) {
        return sessionService.getSessionsByUserId(userId);
    }

    public long getSessionCountByUserId(Long userId) {
        return sessionService.getSessionCountByUserId(userId);
    }

    /**
     * T1.3：会话访问闸门透传
     */
    public ChatSession ensureAccessible(String sessionId, Long userId, boolean adminBypass) {
        return sessionService.ensureAccessible(sessionId, userId, adminBypass);
    }

    // ==================== T2 会话管理：重命名 / 分组 ====================

    public void renameSession(String sessionId, String remark) {
        sessionService.renameSession(sessionId, remark);
    }

    public void setSessionGroup(String sessionId, String groupName) {
        sessionService.setSessionGroup(sessionId, groupName);
    }

    public int dissolveGroup(String groupName, Long userId) {
        return sessionService.dissolveGroup(groupName, userId);
    }

    public List<String> listGroups(Long userId) {
        return sessionService.listGroups(userId);
    }
}

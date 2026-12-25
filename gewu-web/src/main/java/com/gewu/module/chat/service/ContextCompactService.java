package com.gewu.module.chat.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.chat.entity.ChatMessage;
import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.chat.mapper.ChatMessageMapper;
import com.gewu.module.chat.mapper.ChatSessionMapper;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import com.gewu.module.user.service.UserSettingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * T3 上下文压缩服务（v1.0.1 B3）
 *
 * <p>compact = 把会话内未压缩的旧消息交给当前激活 chat 模型生成滚动摘要：</p>
 * <ul>
 *   <li>摘要写入 chat_session.context_summary（旧摘要一并喂入，迭代式合并）</li>
 *   <li>被摘要的消息打 compressed=1（构建 LLM 上下文时跳过，数据不删）</li>
 *   <li>保留最近 N 条原文不压缩（keepRecent，保证细节上下文）</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContextCompactService {

    private final ChatSessionMapper sessionMapper;
private final LlmCallLogMapper lastCallMapper;
    private final ChatMessageMapper messageMapper;
    /** V2.23.0 CP2：压缩前记忆 flush（先落候选再压缩，压缩永不吃掉未沉淀事实） */
    private final com.gewu.module.memory.service.MemoryFlushService memoryFlushService;
    private final com.gewu.client.LangChain4jConfig langChain4jConfig;
    private final UserSettingService userSettingService;

    /** V2.17.2/A5：自身代理（@Lazy 避免循环依赖），用于同类内调用 @Transactional 方法 */
    @org.springframework.context.annotation.Lazy
    @org.springframework.beans.factory.annotation.Autowired
    private ContextCompactService selfProxy;

    /** 默认配置（用户未设置时） */
    public static final boolean DEFAULT_AUTO_COMPACT = true;
    public static final int DEFAULT_THRESHOLD = 8000;
    public static final int DEFAULT_KEEP_RECENT = 20;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 用户压缩配置（委托 UserSettingService；键名映射 compactThreshold→threshold 等）
     */
    public Map<String, Object> loadUserSettings(Long userId) {
        Map<String, Object> raw = userSettingService.loadSettings(userId);
        Map<String, Object> conf = new HashMap<>();
        conf.put("autoCompact", raw.getOrDefault("autoCompact", DEFAULT_AUTO_COMPACT));
        conf.put("threshold", raw.getOrDefault("compactThreshold", DEFAULT_THRESHOLD));
        conf.put("keepRecent", raw.getOrDefault("compactKeepRecent", DEFAULT_KEEP_RECENT));
        return conf;
    }

    /**
     * 生成滚动摘要（同步调用当前激活 chat 模型）
     *
     * @return 新的 context_summary 全文
     */
    public String compact(String sessionId, Long userId, int keepRecent) {
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw new com.gewu.common.BizException(com.gewu.common.ErrorCode.NOT_FOUND);
        }

        List<ChatMessage> messages = messageMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .orderByAsc(ChatMessage::getId));
        List<ChatMessage> active = messages.stream()
                .filter(m -> m.getCompressed() == null || m.getCompressed() != 1)
                .toList();
        if (active.size() <= keepRecent) {
            return session.getContextSummary(); // 没有可压缩的余量
        }
        List<ChatMessage> toCompact = active.subList(0, active.size() - keepRecent);

        // V2.23.0 CP2：压缩前 memory flush——待压缩消息中的偏好/约定类事实先提交记忆候选，
        // 再生成摘要；压缩摘要失败或质量不足时事实仍可沉淀（压缩永不吃掉未沉淀记忆）
        memoryFlushService.flushBeforeCompact(sessionId, userId,
                toCompact.stream()
                        .filter(m -> "user".equals(m.getRole()))
                        .map(ChatMessage::getContent)
                        .filter(java.util.Objects::nonNull)
                        .toList());

        String oldSummary = session.getContextSummary();
        // V2.23.0 CP1：结构化预算分桶（对标 OpenClaw compaction）——用户消息携带诉求/决策/纠正，
        // 是压缩最不能丢的内容：逐条保留（裁剪），AI 消息均匀抽样，缺口标注省略数
        String transcript = buildBudgetedTranscript(toCompact, oldSummary);

        String prompt = "请把以下对话内容压缩成一份结构化的上下文交接摘要（中文），严格按以下四段组织（用【】标题）：\n"
                + "【任务目标】用户在这段对话中要完成什么\n"
                + "【已做决策】已确定的关键结论与选择\n"
                + "【未完事项】尚未完成的步骤与下一步\n"
                + "【关键工具结果】工具调用的关键返回值与产出（对话已附工具调用轨迹，优先保留对后续有用的结果）\n"
                + "若已有旧摘要，将新增对话合并进对应段落而不是简单拼接；全文控制在 500 字以内：\n\n"
                + transcript;

        String summary;
        try {
            // V2.23.0 CP3：质量 safeguard——失败重试一次，再失败保留原状不压缩（绝不丢消息）。
            // 原实现直接抛 BizException：自动压缩链路吞异常后本轮压缩跳过，但手动压缩会 500。
            // 降级语义统一：两轮都失败 → 返回旧摘要 + 不打 compressed 标记，消息原样保留。
            Exception last = null;
            summary = null;
            for (int attempt = 1; attempt <= 2 && summary == null; attempt++) {
                try {
                    var model = langChain4jConfig.getActiveChatModel();
                    var reply = model.chat(dev.langchain4j.data.message.UserMessage.from(prompt));
                    String s = reply.aiMessage().text();
                    // 结构校验：空摘要视为失败（防止压缩标记推进但摘要丢失）
                    if (s != null && !s.isBlank()) {
                        summary = s;
                    } else {
                        last = new IllegalStateException("empty summary");
                    }
                } catch (Exception e) {
                    last = e;
                    log.warn("[CP3] compact 摘要生成第 {} 次失败：sessionId={}, err={}", attempt, sessionId, e.getMessage());
                }
            }
            if (summary == null) {
                log.error("[CP3] compact 两轮均失败，保原状不压缩：sessionId={}", sessionId, last);
                return session.getContextSummary(); // 旧摘要原样返回，消息不打 compressed，下轮重试
            }
        } catch (Exception e) {
            log.error("[T3] compact 摘要生成异常：sessionId={}", sessionId, e);
            throw new com.gewu.common.BizException(500, "压缩失败：" + e.getMessage());
        }
        if (summary != null && summary.length() > 4000) {
            summary = summary.substring(0, 4000);
        }

        // V2.17.2/A5：写阶段（摘要 + 压缩标记 + 时间线标记）拆入独立事务方法——
        // 原先三条写库各自自动提交，中断时摘要与标记可能不一致（摘要已写、消息未标）。
        // selfProxy = 自身代理（@Lazy 注入），规避同类自调用事务不生效
        selfProxy.applyCompactWrites(sessionId, userId, summary, toCompact);
        log.info("[T3] compact 完成：sessionId={}, compressed={}, kept={}, summaryLen={}",
                sessionId, toCompact.size(), keepRecent, summary == null ? 0 : summary.length());
        return summary;
    }

    /**
     * V2.23.0 CP1：结构化预算分桶 transcript（对标 OpenClaw compaction 预算分配）。
     *
     * <p>桶分配（基于 160k 字符输入预算的既验证比例）：</p>
     * <ul>
     *   <li>用户消息（诉求/决策/纠正载体）：逐条保留，每条裁至 2000 码点，占约 1/2 预算</li>
     *   <li>AI 消息：均匀抽样保留，每条裁至 6000 码点，占约 2/5 预算</li>
     *   <li>工具轨迹行：随消息附加，占约 1/10 预算</li>
     * </ul>
     * <p>桶满后均匀跳过并在缺口标注「…[省略 N 条]」；全部放得下时不省略（行为与旧版一致）。</p>
     */
    private String buildBudgetedTranscript(List<ChatMessage> toCompact, String oldSummary) {
        final int BUDGET = 40_000;             // transcript 总字符预算（≈10k token，摘要器输入护栏）
        final int USER_BUDGET = BUDGET / 2;    // 1/2：用户消息
        final int AI_BUDGET = BUDGET * 2 / 5;  // 2/5：AI 消息
        final int TOOL_BUDGET = BUDGET / 10;   // 1/10：工具轨迹

        StringBuilder head = new StringBuilder();
        if (oldSummary != null && !oldSummary.isBlank()) {
            head.append("【已有摘要】\n").append(oldSummary).append("\n\n【新增对话】\n");
        }
        int headLen = head.length();

        List<ChatMessage> users = toCompact.stream()
                .filter(m -> "user".equals(m.getRole())).toList();
        List<ChatMessage> ais = toCompact.stream()
                .filter(m -> !"user".equals(m.getRole())).toList();

        StringBuilder body = new StringBuilder();
        int usedUser = 0, usedAi = 0, usedTool = 0;

        // 用户桶：预算内逐条全保留（超预算才均匀抽样）
        List<ChatMessage> keptUsers = fitMessages(users, USER_BUDGET, 2000);
        usedUser = keptUsers.stream().mapToInt(m -> plainLen(m)).sum();

        // AI 桶：预算内均匀抽样
        List<ChatMessage> keptAis = fitMessages(ais, AI_BUDGET, 6000);
        usedAi = keptAis.stream().mapToInt(m -> plainLen(m)).sum();

        // 合并时间序输出（两条流各自保序，按原列表下标归并）
        java.util.Map<ChatMessage, Integer> order = new java.util.HashMap<>();
        for (int i = 0; i < toCompact.size(); i++) {
            order.put(toCompact.get(i), i);
        }
        List<ChatMessage> keptAll = new java.util.ArrayList<>(keptUsers);
        keptAll.addAll(keptAis);
        keptAll.sort(java.util.Comparator.comparingInt(order::get));

        // 省略标注：按原顺序找连续缺口
        java.util.Set<ChatMessage> keptSet = new java.util.HashSet<>(keptAll);
        int gap = 0;
        for (ChatMessage m : toCompact) {
            if (keptSet.contains(m)) {
                if (gap > 0) {
                    body.append("…[省略 ").append(gap).append(" 条]\n");
                    gap = 0;
                }
                String role = "assistant".equals(m.getRole()) ? "AI" : "用户";
                String content = m.getContent() == null ? "" : m.getContent();
                int cap = "user".equals(m.getRole()) ? 2000 : 6000;
                if (content.length() > cap) content = content.substring(0, cap) + "…";
                if (usedTool < TOOL_BUDGET) {
                    String toolLine = compactToolTrace(m);
                    if (!toolLine.isEmpty()) {
                        usedTool += toolLine.length();
                        body.append(toolLine);
                    }
                }
                body.append(role).append(": ").append(content).append("\n");
            } else {
                gap++;
            }
        }
        if (gap > 0) {
            body.append("…[省略 ").append(gap).append(" 条]\n");
        }
        return head.append(body).toString();
    }

    /** 预算内尽量多保留消息（每条按裁剪后长度计）；预算不足时均匀抽样 */
    private List<ChatMessage> fitMessages(List<ChatMessage> msgs, int budget, int capPerMsg) {
        if (msgs.isEmpty()) return msgs;
        int total = 0;
        for (ChatMessage m : msgs) {
            String c = m.getContent() == null ? "" : m.getContent();
            total += Math.min(c.length(), capPerMsg) + 8; // 8 ≈ 角色前缀与换行
        }
        if (total <= budget) {
            return msgs; // 全保留（旧版行为的超集）
        }
        // 均匀抽样：按预算比例取步长
        double keepRatio = (double) budget / total;
        int keep = Math.max(1, (int) Math.round(msgs.size() * keepRatio));
        double step = (double) msgs.size() / keep;
        List<ChatMessage> out = new java.util.ArrayList<>();
        for (int i = 0; i < keep; i++) {
            out.add(msgs.get((int) Math.min(msgs.size() - 1, Math.round(i * step))));
        }
        return out;
    }

    /** 消息裁剪后估算长度（与 fitMessages 口径一致） */
    private int plainLen(ChatMessage m) {
        String c = m.getContent() == null ? "" : m.getContent();
        return Math.min(c.length(), 6000) + 8;
    }

    /**
     * V2.17.x/M-10：单条消息的工具轨迹压缩为摘要行（工具输出感知压缩）。
     * toolCalls JSON：[{iteration, tool, input, result(写入时已截 500)}]；
     * 每条消息最多取前 3 次调用、输入 200 字、结果 400 字（头部 300 + 尾部 80，工具输出尾部
     * 常含最终状态/错误信息）。解析失败静默跳过（不阻断压缩主流程）。
     */
    private String compactToolTrace(ChatMessage m) {
        String json = m.getToolCalls();
        if (json == null || json.isBlank() || !json.trim().startsWith("[")) {
            return "";
        }
        try {
            List<java.util.Map<String, Object>> list = objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, java.util.Map.class));
            if (list.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (java.util.Map<String, Object> item : list) {
                if (count >= 3) {
                    sb.append("  （其余 ").append(list.size() - 3).append(" 次工具调用略）\n");
                    break;
                }
                String inputStr = String.valueOf(item.get("input"));
                if (inputStr.length() > 200) {
                    inputStr = inputStr.substring(0, 200) + "…";
                }
                String resultStr = String.valueOf(item.get("result"));
                if (resultStr.length() > 400) {
                    resultStr = resultStr.substring(0, 300) + "…[省略]…"
                            + resultStr.substring(resultStr.length() - 80);
                }
                sb.append("  工具[").append(item.get("tool")).append("] 输入:").append(inputStr)
                  .append(" 结果:").append(resultStr).append("\n");
                count++;
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("[M-10] 工具轨迹解析失败（跳过）：{}", e.getMessage());
            return "";
        }
    }

    /**
     * V2.17.2/A5：压缩写阶段（摘要 + 逐条标记 + 时间线 marker）在同一事务内——
     * 摘要与消息标记原子生效，中断回滚后不会出现「摘要已写但消息未标」的不一致。
     * LLM 调用在前置方法内（不在事务中，不占连接池，与 mid-04 事务语义一致）。
     *
     * <p>实现注：Spring @Transactional 不支持同类自调用（self-invocation 不走代理），
     * 因此通过 {@code selfProxy}（注入自身代理）调用，确保事务真正生效。</p>
     */
    @org.springframework.transaction.annotation.Transactional
    public void applyCompactWrites(String sessionId, Long userId, String summary, List<ChatMessage> toCompact) {
        // 1) 写摘要
        sessionMapper.update(null, new LambdaUpdateWrapper<ChatSession>()
                .eq(ChatSession::getId, sessionId)
                .set(ChatSession::getContextSummary, summary));
        // 2) 打压缩标记
        for (ChatMessage m : toCompact) {
            messageMapper.update(null, new LambdaUpdateWrapper<ChatMessage>()
                    .eq(ChatMessage::getId, m.getId())
                    .set(ChatMessage::getCompressed, 1));
        }
        // V2.8.0 R2/T2.3：压缩事件落时间线标记（role=system，构建上下文时被过滤，仅前端展示）
        try {
            com.gewu.module.chat.entity.ChatMessage marker = new com.gewu.module.chat.entity.ChatMessage();
            marker.setSessionId(sessionId);
            marker.setUserId(userId);
            marker.setRole("system");
            marker.setContent("[上下文已压缩] " + java.time.LocalDateTime.now().toLocalTime().withNano(0)
                    + " · " + toCompact.size() + " 条消息并入摘要（摘要 " + summary.length() / 4 + " tokens）");
            marker.setContentType("compact");
            messageMapper.insert(marker);
        } catch (Exception e) {
            log.warn("[T2.3] 压缩标记消息落库失败（不影响压缩本身）：{}", e.getMessage());
        }
    }

    /**
     * 是否应自动压缩（发送前调用）：autoCompact 开且（摘要为空 ? 未压缩消息 token 估算 : 累计估算）超阈值
     */
    public boolean shouldAutoCompact(String sessionId, Long userId) {
        Map<String, Object> conf = loadUserSettings(userId);
        if (!Boolean.TRUE.equals(conf.get("autoCompact"))) {
            return false;
        }
        int threshold = ((Number) conf.get("threshold")).intValue();
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session == null) {
            return false;
        }
        List<ChatMessage> messages = messageMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .orderByAsc(ChatMessage::getId));
        long est = 0;
        for (ChatMessage m : messages) {
            if (m.getCompressed() != null && m.getCompressed() == 1) continue;
            est += (m.getContent() == null ? 0 : m.getContent().length()) / 4;
        }
        String summary = session.getContextSummary();
        if (summary != null) est += summary.length() / 4;
        return est > threshold;
    }

    /**
     * T5 上下文用量估算（前端环形指示）：未压缩消息字符/4 + 摘要字符/4，对照用户阈值
     */
    public Map<String, Object> getContextUsage(String sessionId, Long userId) {
        Map<String, Object> conf = loadUserSettings(userId);
        int threshold = ((Number) conf.get("threshold")).intValue();
        ChatSession session = sessionMapper.selectById(sessionId);
        long used = 0;
        if (session != null) {
            String summary = session.getContextSummary();
            if (summary != null) used += summary.length() / 4;
            List<ChatMessage> messages = messageMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChatMessage>()
                            .eq(ChatMessage::getSessionId, sessionId));
            for (ChatMessage m : messages) {
                if (m.getCompressed() != null && m.getCompressed() == 1) continue;
                used += (m.getContent() == null ? 0 : m.getContent().length()) / 4;
            }
        }
        int percent = threshold > 0 ? (int) Math.min(100, used * 100L / threshold) : 0;
        // U2.1 最近一次运行的词元数与费用（该会话最新一条调用日志）
        LlmCallLog lastCall = lastCallMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LlmCallLog>()
                        .eq(LlmCallLog::getSessionId, sessionId)
                        .orderByDesc(LlmCallLog::getCreateTime)
                        .last("LIMIT 1"));
        Map<String, Object> r = new HashMap<>();
        r.put("lastPromptTokens", lastCall == null ? 0L : lastCall.getPromptTokens());
        r.put("lastCompletionTokens", lastCall == null ? 0L : lastCall.getCompletionTokens());
        r.put("lastCost", lastCall == null ? java.math.BigDecimal.ZERO : lastCall.getCost());
        r.put("used", used);
        r.put("threshold", threshold);
        r.put("percent", percent);
        r.put("autoCompact", Boolean.TRUE.equals(conf.get("autoCompact")));
        return r;
    }
}

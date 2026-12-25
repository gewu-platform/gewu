package com.gewu.module.memory.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.memory.entity.MemoryCandidate;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.mapper.MemoryCandidateMapper;
import com.gewu.module.memory.mapper.MemoryEntryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 记忆 consolidation 服务（V2.23.0 MA4/MA5/MA6，gewu 版 dreaming consolidation pass）。
 *
 * <p>单一主写入者：auto 记忆晋级 memory_entry 的唯一路径。定时批量跑（{@link MemoryPipelineScheduler}
 * 触发），写路径与回复路径彻底分离；失败/超时只降级本轮质量，绝不阻塞任何回复。</p>
 *
 * <p>三重兜底：每 sweep 候选总量上限（模型成本）、结构校验不过退 append-only、
 * 候选终态必为 promoted/rejected（不留悬空 pending）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryConsolidationService {

    /** 每 sweep 每 用户候选处理上限（模型成本兜底） */
    static final int MAX_CANDIDATES_PER_SWEEP = 20;
    /** 模型调用超时外置到 LangChain4j 客户端既有配置；本服务内再设护栏 */
    private static final int MAX_PROMPT_CHARS = 8000;

    private final MemoryCandidateService candidateService;
    private final MemoryCandidateMapper candidateMapper;
    private final MemoryEntryMapper entryMapper;
    private final MemoryService memoryService;
    private final com.gewu.client.LangChain4jConfig langChain4jConfig;
    private final ObjectMapper objectMapper;

    /**
     * 执行一轮 consolidation：规则门 → 模型合并（替代/去重）→ 晋级主表。
     *
     * @return 处理统计（consumed/promoted/rejected）
     */
    public Map<String, Integer> consolidateUser(Long userId) {
        Map<String, Integer> stat = new HashMap<>();
        stat.put("consumed", 0);
        stat.put("promoted", 0);
        stat.put("rejected", 0);
        List<MemoryCandidate> batch = candidateService.pendingBatch(userId, MAX_CANDIDATES_PER_SWEEP);
        if (batch.isEmpty()) {
            return stat;
        }
        // 规则门（固定代码）：去重 + 文本归一合并候选
        List<MemoryCandidate> gated = ruleGate(batch, stat);
        if (gated.isEmpty()) {
            return stat;
        }
        try {
            String merged = modelConsolidate(gated);
            // 结构校验：模型返回 JSON 数组；失败退 append-only（原始候选逐条晋级）
            List<ConsolidatedFact> facts = parseMerged(merged);
            if (facts == null) {
                log.warn("[MA4] consolidation 输出结构校验失败，退 append-only：userId={}", userId);
                for (MemoryCandidate c : gated) {
                    promote(userId, c.getCategory(), c.getContent(), c.getSupersessionKey(), c, stat);
                }
                return stat;
            }
            for (ConsolidatedFact f : facts) {
                promote(userId, f.category, f.content, f.supersessionKey, null, stat);
            }
            // 未被合并结果覆盖的候选统一晋级（保守：不丢候选）
            markCovered(gated, facts, stat);
        } catch (Exception e) {
            log.error("[MA4] consolidation 模型调用失败，退 append-only：userId={}, err={}", userId, e.getMessage());
            for (MemoryCandidate c : gated) {
                promote(userId, c.getCategory(), c.getContent(), c.getSupersessionKey(), c, stat);
            }
        }
        return stat;
    }

    /** 规则门：完全重复文本直接否决，归一化后相同的保留最新一条 */
    private List<MemoryCandidate> ruleGate(List<MemoryCandidate> batch, Map<String, Integer> stat) {
        List<MemoryCandidate> keep = new ArrayList<>();
        Map<String, MemoryCandidate> seen = new HashMap<>();
        for (MemoryCandidate c : batch) {
            stat.put("consumed", stat.get("consumed") + 1);
            String norm = normalize(c.getContent());
            MemoryCandidate prev = seen.get(norm);
            if (prev != null) {
                candidateMapper.markRejected(c.getId());
                stat.put("rejected", stat.get("rejected") + 1);
                continue;
            }
            seen.put(norm, c);
            keep.add(c);
        }
        return keep;
    }

    /** 模型合并：候选拼 prompt → LLM 输出 JSON 数组 [{category, content, supersessionKey}] */
    private String modelConsolidate(List<MemoryCandidate> gated) {
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (MemoryCandidate c : gated) {
            if (used > MAX_PROMPT_CHARS) break;
            String one = "- [" + c.getCategory() + "] " + c.getContent() + "\n";
            sb.append(one);
            used += one.length();
        }
        String prompt = "以下是用户与 AI 助手对话中提取的记忆候选。请合并去重、修正表述为简洁的第三人称陈述句，"
                + "同类主题合并为一条。输出 JSON 数组，每项 {\"category\":\"fact|preference|decision\","
                + "\"content\":\"记忆内容\",\"supersessionKey\":\"主题英文短词或 null\"}。"
                + "只输出 JSON，不要解释：\n\n" + sb;
        var model = langChain4jConfig.getActiveChatModel();
        var reply = model.chat(dev.langchain4j.data.message.UserMessage.from(prompt));
        return reply.aiMessage().text();
    }

    /** 结构校验 + 解析；返回 null 表示校验失败（触发 append-only 退化） */
    private List<ConsolidatedFact> parseMerged(String merged) {
        if (merged == null || merged.isBlank()) {
            return null;
        }
        try {
            String s = merged.trim();
            if (s.startsWith("```")) {
                s = s.replaceAll("^```[\\w]*\\n?", "").replaceAll("\\n?```$", "");
            }
            JsonNode arr = objectMapper.readTree(s);
            if (!arr.isArray() || arr.isEmpty()) {
                return null;
            }
            List<ConsolidatedFact> out = new ArrayList<>();
            for (JsonNode n : arr) {
                String content = n.path("content").asText(null);
                if (content == null || content.isBlank()) {
                    return null;
                }
                ConsolidatedFact f = new ConsolidatedFact();
                f.category = n.path("category").asText("fact");
                if (!List.of("fact", "preference", "decision").contains(f.category)) {
                    f.category = "fact";
                }
                f.content = content.length() > 500 ? content.substring(0, 500) : content;
                String key = n.path("supersessionKey").asText(null);
                f.supersessionKey = key == null || key.isBlank() || "null".equals(key) ? null : key;
                out.add(f);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 晋级主表：替代扫描（同 supersession_key 的既有条目 → 禁用并关联新条目） */
    private void promote(Long userId, String category, String content, String supersessionKey,
                         MemoryCandidate source, Map<String, Integer> stat) {
        try {
            // MA5 替代：同锚既有条目停用（protected 不动——V22 硬闸；替代走禁用而非删除）
            if (supersessionKey != null) {
                List<MemoryEntry> olds = candidateMapper.selectBySupersessionKeys(userId, List.of(supersessionKey));
                for (MemoryEntry old : olds) {
                    if (Integer.valueOf(1).equals(old.getProtectedFlag())) {
                        continue; // 手写条目不可被 auto 替代（V22 契约）
                    }
                    entryMapper.update(null, new LambdaUpdateWrapper<MemoryEntry>()
                            .eq(MemoryEntry::getId, old.getId())
                            .set(MemoryEntry::getEnabled, 0));
                }
            }
            MemoryEntry e = new MemoryEntry();
            e.setUserId(userId);
            e.setContent(content);
            e.setCategory(category);
            e.setSource("auto");
            e.setOrigin("agent");
            e.setSupersessionKey(supersessionKey);
            e.setEnabled(1);
            e.setProtectedFlag(0);
            e.setEmbeddingStatus("pending");
            entryMapper.insertEntry(e);
            memoryService.submitEmbeddingRecalc(e.getId());
            if (source != null) {
                candidateMapper.markPromoted(source.getId(), e.getId());
            }
            stat.put("promoted", stat.get("promoted") + 1);
        } catch (Exception ex) {
            log.warn("[MA4] 晋级失败（本轮跳过）：userId={}, err={}", userId, ex.getMessage());
            if (source != null) {
                candidateMapper.markRejected(source.getId());
            }
            stat.put("rejected", stat.get("rejected") + 1);
        }
    }

    /** 合并结果覆盖判定：候选文本被某合并条目涵盖（归一化包含）即否决，否则保守晋级 */
    private void markCovered(List<MemoryCandidate> gated, List<ConsolidatedFact> facts, Map<String, Integer> stat) {
        for (MemoryCandidate c : gated) {
            boolean covered = facts.stream().anyMatch(f ->
                    normalize(f.content).contains(normalize(c.getContent()))
                            || normalize(c.getContent()).contains(normalize(f.content)));
            if (!covered) {
                promote(c.getUserId(), c.getCategory(), c.getContent(), c.getSupersessionKey(), c, stat);
            } else {
                candidateMapper.markRejected(c.getId());
                stat.put("rejected", stat.get("rejected") + 1);
            }
        }
    }

    /** 归一化：小写 + 去空白标点，供去重/覆盖判定 */
    static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase().replaceAll("[\\s，。、；：！？,.;:!?'\"“”]", "");
    }

    /** 合并产物载体 */
    static class ConsolidatedFact {
        String category;
        String content;
        String supersessionKey;
    }
}

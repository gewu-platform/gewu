package com.gewu.module.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import com.gewu.module.knowledge.search.ReciprocalRankFusion;
import com.gewu.module.memory.dto.MemorySearchResult;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.mapper.MemoryEntryMapper;
import com.gewu.module.memory.search.MemoryRecency;
import com.gewu.module.setting.service.ModelProviderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * V2.11.0 R4：长期记忆服务（存储 + 双路检索 + 注入上下文）
 *
 * <p>检索双路与知识库 hybridSearch 同构：向量路（query 嵌入 → pgvector 余弦 Top-K）
 * 和关键词路（jieba 分词 ILIKE OR，命中词数 × 7 天半衰时间衰减）各取 topN*2 候选，
 * 复用 {@link ReciprocalRankFusion}（k=60）融合后取 topN。
 * 两路异常互相隔离：嵌入服务 401（未充值）时向量路降级空集，关键词路照常返回。</p>
 *
 * <p>条目增/改后置 embeddingStatus=pending 并提交轻量线程池异步重算；
 * 失败标 failed 且不抛给主流程。删除条目即物理移除，无重算对象。</p>
 */
@Slf4j
@Service
public class MemoryService {

    /** 合法类别 */
    public static final List<String> CATEGORIES = List.of("fact", "preference", "decision");

    /** 合法来源（auto 为会话结束 LLM 抽取，本批次仅预留） */
    public static final List<String> SOURCES = List.of("manual", "auto");

    /** 注入默认预算（字符数）与条数 */
    public static final int INJECT_TOP_N = 5;
    public static final int INJECT_MAX_CHARS = 800;

    private final MemoryEntryMapper mapper;
    private final ModelProviderService modelProviderService;
    private final Executor memoryExecutor;

    /** 与知识库同款相似度配置，默认放宽至 0.2（短陈述文本相似度普遍偏低） */
    @Value("${gewu.memory.similarity-threshold:0.2}")
    private double similarityThreshold = 0.2;

    public MemoryService(MemoryEntryMapper mapper, ModelProviderService modelProviderService,
                         @Qualifier("memoryExecutor") Executor memoryExecutor) {
        this.mapper = mapper;
        this.modelProviderService = modelProviderService;
        this.memoryExecutor = memoryExecutor;
    }

    // ==================== 增删改查 ====================

    /** 手动新增（source=manual）；auto 由后续会话沉淀批次使用，接口保留参数 */
    public MemoryEntry create(Long userId, String content, String category, String source,
                              String agentId, String sessionId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        String cleanContent = normalizeContent(content);
        String cleanCategory = normalizeEnum(category, "fact", CATEGORIES);
        String cleanSource = normalizeEnum(source, "manual", SOURCES);

        LocalDateTime now = LocalDateTime.now();
        MemoryEntry entry = new MemoryEntry();
        entry.setUserId(userId);
        entry.setAgentId(blankToNull(agentId));
        entry.setContent(cleanContent);
        entry.setCategory(cleanCategory);
        entry.setSource(cleanSource);
        entry.setSessionId(blankToNull(sessionId));
        entry.setEmbedding(null);
        entry.setEmbeddingStatus("pending");
        // V2.17.x/M-8：两档信任——manual（用户手写）受保护，auto（LLM 沉淀，未来启用）可演化
        entry.setProtectedFlag("manual".equals(cleanSource) ? 1 : 0);
        entry.setEnabled(1);
        entry.setCreateTime(now);
        entry.setUpdateTime(now);
        mapper.insertEntry(entry);

        submitEmbeddingRecalc(entry.getId());
        return entry;
    }

    /** 修改正文/类别（本人维度）；正文变更触发向量异步重算 */
    public boolean updateContent(Long userId, Long id, String content, String category) {
        String cleanContent = normalizeContent(content);
        String cleanCategory = normalizeEnum(category, "fact", CATEGORIES);
        int rows = mapper.updateContent(id, userId, cleanContent, cleanCategory);
        if (rows > 0) {
            submitEmbeddingRecalc(id);
        }
        return rows > 0;
    }

    /** 启用/禁用（禁用条目不参与检索与注入） */
    public boolean updateEnabled(Long userId, Long id, boolean enabled) {
        return mapper.updateEnabled(id, userId, enabled ? 1 : 0) > 0;
    }

    /** 删除（仅本人条目） */
    public boolean delete(Long userId, Long id) {
        if (userId == null || id == null) {
            return false;
        }
        return mapper.deleteByUser(id, userId) > 0;
    }

    /**
     * 列表（本人维度，enabled=null 不过滤）。
     * 不返回 embedding 列，避免 2048 维向量文本撑爆响应体。
     */
    public List<MemoryEntry> list(Long userId, String category, Boolean enabled) {
        if (userId == null) {
            return List.of();
        }
        LambdaQueryWrapper<MemoryEntry> qw = new LambdaQueryWrapper<MemoryEntry>()
                .select(MemoryEntry.class, f -> !"embedding".equals(f.getColumn()))
                .eq(MemoryEntry::getUserId, userId)
                .eq(category != null && !category.isBlank(), MemoryEntry::getCategory, category)
                .eq(enabled != null, MemoryEntry::getEnabled, enabled != null && enabled ? 1 : 0)
                .orderByDesc(MemoryEntry::getCreateTime);
        return mapper.selectList(qw);
    }

    public MemoryEntry getById(Long userId, Long id) {
        if (userId == null || id == null) {
            return null;
        }
        MemoryEntry entry = mapper.selectById(id);
        return entry != null && userId.equals(entry.getUserId()) ? entry : null;
    }

    // ==================== 检索双路 ====================

    /** 用户维度检索（Agent 无关）；topN<=0 时取 5 */
    public List<MemorySearchResult> search(Long userId, String query, int topN) {
        return search(userId, query, null, topN);
    }

    /**
     * 双路检索 + RRF 融合。
     *
     * @param agentId 为 null 时仅召回用户全局记忆；非 null 时召回全局 + 该 Agent 记忆
     */
    public List<MemorySearchResult> search(Long userId, String query, String agentId, int topN) {
        if (userId == null || query == null || query.isBlank()) {
            return List.of();
        }
        int limit = topN > 0 ? topN : INJECT_TOP_N;
        int candidateLimit = limit * 2;

        // 向量路（与知识库 hybridSearch 同款异常隔离：401/超时均降级空集）
        List<MemorySearchResult> vectorHits = List.of();
        try {
            float[] vector = modelProviderService.getEmbeddingModel().embed(query).content().vector();
            // V2.17.x/C8：query 维度过滤——无 typmod 列允许多维度混存，混维 <=> 比较会直接报错
            vectorHits = mapper.searchSimilarInMemory(toVectorLiteral(vector), userId,
                    blankToNull(agentId), similarityThreshold, candidateLimit, vector.length);
        } catch (Exception e) {
            log.warn("[R4] 记忆向量路降级（query='{}'）：{}", query, e.getMessage());
        }

        // 关键词路：ILIKE 命中词数 + 时间衰减；异常同样降级空集
        List<MemorySearchResult> keywordHits = List.of();
        try {
            List<String> tokens = tokenize(query);
            if (!tokens.isEmpty()) {
                keywordHits = MemoryRecency.rankByDecay(
                        mapper.searchByKeyword(userId, blankToNull(agentId), tokens, candidateLimit),
                        LocalDateTime.now());
            }
        } catch (Exception e) {
            log.warn("[R4] 记忆关键词路降级（query='{}'）：{}", query, e.getMessage());
        }

        // 复用知识库 RRF：chunkId 承载 memory id，chunkIndex 承载命中词数（仅用于去重排序，不外泄）
        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(
                toKnowledgeHits(vectorHits), toKnowledgeHits(keywordHits), limit);
        Map<Long, MemorySearchResult> hitById = new LinkedHashMap<>();
        for (MemorySearchResult hit : vectorHits) {
            if (hit != null && hit.getId() != null) {
                hitById.put(hit.getId(), hit);
            }
        }
        for (MemorySearchResult hit : keywordHits) {
            if (hit != null && hit.getId() != null) {
                hitById.putIfAbsent(hit.getId(), hit);
            }
        }
        List<MemorySearchResult> results = new ArrayList<>(fused.size());
        for (KnowledgeSearchResult f : fused) {
            MemorySearchResult original = hitById.get(f.getChunkId());
            if (original != null) {
                results.add(original);
            }
        }
        log.info("[R4] memory search userId={} vectorHits={} keywordHits={} fused={}",
                userId, vectorHits.size(), keywordHits.size(), results.size());
        return results;
    }

    // ==================== 注入上下文（T4.3） ====================

    /**
     * 会话开始时按首条消息取 Top-N 记忆，格式化为 systemPrompt 上下文。
     * 仅当用户存在 enabled 记忆时返回非空串；预算 ≤ maxChars 字，超出截断。
     *
     * @return 可直接作为 SystemMessage 的上下文；无记忆/无 userId 时返回 null
     */
    public String buildInjectionContext(Long userId, String firstUserMessage, String agentId,
                                        int topN, int maxChars) {
        if (userId == null || firstUserMessage == null || firstUserMessage.isBlank()) {
            return null;
        }
        // 用户尚无启用记忆时不做检索，避免为所有新会话白调一次嵌入服务（401 状态尤其噪音大）
        try {
            if (mapper.countEnabled(userId) == 0) {
                return null;
            }
        } catch (Exception e) {
            log.warn("[R4] 记忆计数失败（跳过注入）：{}", e.getMessage());
            return null;
        }

        List<MemorySearchResult> hits = search(userId, firstUserMessage, agentId, topN);
        if (hits.isEmpty()) {
            return null;
        }
        int budget = maxChars > 0 ? maxChars : INJECT_MAX_CHARS;
        StringBuilder sb = new StringBuilder("【长期记忆】以下是该用户的历史记忆（事实/偏好/决策），相关时参考，不要虚构：\n");
        for (int i = 0; i < hits.size(); i++) {
            MemorySearchResult hit = hits.get(i);
            // V2.17.x/M-8 + V2.23.0 MA7：溯源标注升级为 origin 三态（manual/agent/untrusted）——
            // 外部推导（untrusted）显式标「待验证」，注入的已验证与外部内容区分；旧 source 字段口径回退兼容
            String o = hit.getOrigin();
            String origin = switch (o == null ? "" : o) {
                case "manual" -> "手动";
                case "untrusted" -> "外部·待验证";
                case "agent" -> "自动沉淀 " + (hit.getCreateTime() != null
                        ? hit.getCreateTime().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd")) : "");
                default -> "manual".equals(hit.getSource()) ? "手动"
                        : "自动沉淀 " + (hit.getCreateTime() != null
                        ? hit.getCreateTime().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd")) : "");
            };
            String line = String.format("%d. [%s·%s] %s%n", i + 1,
                    hit.getCategory() != null ? hit.getCategory() : "fact", origin, hit.getContent());
            if (sb.length() + line.length() > budget) {
                int remain = budget - sb.length() - 1;
                if (remain > 20) {
                    sb.append(line, 0, remain).append('…');
                }
                break;
            }
            sb.append(line);
        }
        return sb.toString();
    }

    // ==================== 异步向量重算 ====================

    /**
     * 提交轻量线程池重算：任务内部兜住所有异常，失败标 failed，不阻断主流程。
     * 提交本身失败（线程池关闭/拒绝）也兜住并标 failed。
     */
    public void submitEmbeddingRecalc(Long entryId) {
        if (entryId == null) {
            return;
        }
        try {
            memoryExecutor.execute(() -> {
                try {
                    MemoryEntry entry = mapper.selectById(entryId);
                    if (entry == null || !Integer.valueOf(1).equals(entry.getEnabled())) {
                        return; // 已删除或已禁用，无重算对象
                    }
                    float[] vector = modelProviderService.getEmbeddingModel()
                            .embed(entry.getContent()).content().vector();
                    // V2.17.x/C8：写入时钉死维度（检索按 query 维度过滤，防混维比较）
                    mapper.updateEmbedding(entryId, toVectorLiteral(vector), vector.length);
                } catch (Exception e) {
                    log.warn("[R4] 记忆 embedding 重算失败（标 failed）：id={}, err={}", entryId, e.getMessage());
                    markFailedQuietly(entryId);
                }
            });
        } catch (Exception e) {
            log.warn("[R4] 记忆 embedding 任务提交失败（不阻断）：id={}, err={}", entryId, e.getMessage());
            markFailedQuietly(entryId);
        }
    }

    /**
     * V2.17.x/M-8：auto 写入契约守卫——auto 沉淀流程是否可改写/删除指定条目。
     * 防投毒核心：protected=1（用户手写）的条目对 auto 流程只读；
     * 用户经 UI 手动修改/删除自己的条目不受此限（走既有本人维度方法）。
     */
    public boolean canAutoRewrite(Long userId, Long entryId) {
        if (entryId == null) {
            return false;
        }
        try {
            MemoryEntry entry = mapper.selectById(entryId);
            return entry != null
                    && Integer.valueOf(1).equals(entry.getEnabled())
                    && !Integer.valueOf(1).equals(entry.getProtectedFlag());
        } catch (Exception e) {
            log.warn("[M-8] 守卫查询失败（保守拒绝）：id={}, err={}", entryId, e.getMessage());
            return false;
        }
    }

    /**
     * V2.17.x/C8：启动恢复——应用就绪后提交 pending 条目重算（迁移清空向量/历史失败遗留）。
     * 单次提交后不阻塞；嵌入服务故障时各自标 failed，不影响启动。
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void recalcPendingOnStartup() {
        recalcPendingEntries();
    }

    /**
     * V2.17.x/C8：pending 条目批量重算（启动恢复 ApplicationReadyEvent + 手动触发点共用）。
     * 覆盖两源：V21 迁移清空的存量向量（维度切换语义）+ 历史上重算失败/服务中断遗留的 pending。
     */
    public int recalcPendingEntries() {
        try {
            var entries = mapper.selectPendingEntries();
            for (var e : entries) {
                submitEmbeddingRecalc(e.getId());
            }
            if (!entries.isEmpty()) {
                log.info("[C8] pending 记忆条目已提交重算：{} 条", entries.size());
            }
            return entries.size();
        } catch (Exception e) {
            log.warn("[C8] pending 重算巡检失败（不影响主流程）：{}", e.getMessage());
            return 0;
        }
    }

    private void markFailedQuietly(Long entryId) {
        try {
            mapper.markEmbeddingFailed(entryId);
        } catch (Exception ignored) {
            // 连状态都写不进去时不抛：主流程不因嵌入服务故障失败
        }
    }

    // ==================== 内部工具 ====================

    private List<String> tokenize(String text) {
        String[] parts = ChineseTokenizer.tokenize(text).split("\\s+");
        List<String> tokens = new ArrayList<>();
        for (String p : parts) {
            if (!p.isBlank() && !tokens.contains(p)) {
                tokens.add(p);
            }
        }
        // 纯符号等无有效分词时，退回原文（去掉 SQL 通配符，避免匹配全表）
        if (tokens.isEmpty()) {
            String raw = text.replace("%", "").replace("_", "").trim();
            if (!raw.isBlank()) {
                tokens.add(raw);
            }
        }
        return tokens;
    }

    private String normalizeContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        String cleaned = content.trim();
        if (cleaned.length() > 4000) {
            throw new IllegalArgumentException("记忆内容过长（上限 4000 字）");
        }
        return cleaned;
    }

    private String normalizeEnum(String value, String defaultVal, List<String> allowed) {
        if (value == null || value.isBlank()) {
            return defaultVal;
        }
        String lower = value.toLowerCase();
        if (!allowed.contains(lower)) {
            throw new IllegalArgumentException("取值必须是 " + allowed + " 之一：" + value);
        }
        return lower;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private String toVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vec[i]);
        }
        return sb.append(']').toString();
    }

    private List<KnowledgeSearchResult> toKnowledgeHits(List<MemorySearchResult> hits) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<KnowledgeSearchResult> out = new ArrayList<>(hits.size());
        for (MemorySearchResult h : hits) {
            if (h == null || h.getId() == null) {
                continue;
            }
            KnowledgeSearchResult r = new KnowledgeSearchResult();
            r.setChunkId(h.getId());
            r.setContent(h.getContent());
            r.setSimilarity(h.getSimilarity());
            out.add(r);
        }
        return out;
    }
}

package com.gewu.module.memory.service;

import com.gewu.module.memory.entity.MemoryCandidate;
import com.gewu.module.memory.mapper.MemoryCandidateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 记忆候选收集服务（V2.23.0 MA2/MA3，对标 OpenClaw episodic 写入层）。
 *
 * <p>写路径与回复路径分离：{@link #submit} 只做轻量 INSERT + 门控过滤，异常静默降级——
 * 记忆子系统故障允许降低沉淀质量，绝不阻塞回复（OpenClaw 设计原则 5）。</p>
 *
 * <p>MA3 session-kind 门控：cron/子Agent 会话产物结构性不产候选——生产审计实证
 * auto 记忆大多数是运行时指令复述与心跳噪声，门控在写入端执行而非靠后台过滤。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryCandidateService {

    /** 候选正文上限（与主表条目口径一致，防长文本进管线） */
    private static final int MAX_CONTENT_LENGTH = 500;

    private final MemoryCandidateMapper candidateMapper;

    /**
     * 提交候选（会话收尾钩子 / CP2 压缩前 flush 调用）。
     *
     * @param sessionKind 会话类型：interactive | cron | subagent——非 interactive 结构性拒绝
     * @param origin      推导来源闭集：manual | agent | untrusted——system 拒绝
     * @return 入库候选 id；被门控拦截或失败返回 null（调用方无需感知）
     */
    public Long submit(Long userId, String agentId, String sessionId, String sessionKind,
                       String origin, String content, String category, String supersessionKey) {
        // MA3 门控：非交互会话不产候选（结构性防线，不依赖后台过滤）
        if (!"interactive".equals(sessionKind)) {
            return null;
        }
        // origin 门控：system 类内容结构性禁止成为记忆候选
        if ("system".equals(origin)) {
            return null;
        }
        if (userId == null || content == null || content.isBlank()) {
            return null;
        }
        try {
            MemoryCandidate c = new MemoryCandidate();
            c.setUserId(userId);
            c.setAgentId(agentId);
            c.setSessionId(sessionId);
            c.setSessionKind("interactive");
            // 分类保守：来源不明按 untrusted，绝不默认 agent（OpenClaw provenance 原则）
            c.setOrigin(origin == null || origin.isBlank() ? "untrusted" : origin);
            String trimmed = content.trim();
            if (trimmed.length() > MAX_CONTENT_LENGTH) {
                trimmed = trimmed.substring(0, MAX_CONTENT_LENGTH);
            }
            c.setContent(trimmed);
            c.setCategory(category == null || category.isBlank() ? "fact" : category);
            c.setSupersessionKey(supersessionKey);
            c.setStatus("pending");
            candidateMapper.insert(c);
            return c.getId();
        } catch (Exception e) {
            // 失败永不阻塞回复：只告警
            log.warn("[MA2] 记忆候选写入失败（静默降级）：userId={}, err={}", userId, e.getMessage());
            return null;
        }
    }

    /** MA4 消费入口：取 pending 候选批（consolidation 服务调用） */
    public List<MemoryCandidate> pendingBatch(Long userId, int limit) {
        return candidateMapper.selectPendingByUser(userId, limit);
    }
}

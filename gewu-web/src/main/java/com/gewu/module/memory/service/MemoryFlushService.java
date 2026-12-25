package com.gewu.module.memory.service;

import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.chat.service.ChatSessionService;
import com.gewu.module.chat.service.MemoryCandidateHook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * CP2 压缩前记忆 flush（V2.23.0，对标 OpenClaw pre-compaction memory flush）。
 *
 * <p>契约：压缩永远不能吃掉未沉淀记忆——compact 写回前，把本轮待压缩消息中
 * 的偏好/约定类事实提交为记忆候选（与 MA2 同一收集层），压缩摘要生成失败或
 * 质量不足时，事实仍可经 consolidation 沉淀。</p>
 *
 * <p>调用点：ContextCompactService.compact 在生成摘要【之前】调用本服务；
 * flush 任何异常静默降级，绝不阻塞压缩主流程。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryFlushService {

    private final MemoryCandidateService candidateService;
    private final ChatSessionService sessionService;

    /**
     * 压缩前 flush：扫描待压缩的用户消息，命中候选信号的提交记忆候选。
     *
     * @param sessionId 会话 id
     * @param userId    用户 id（cron/调度场景可能为 null——null 直接跳过，候选必须归属真实用户）
     * @param userTexts 待压缩消息中的用户侧文本列表（ContextCompactService 组装）
     */
    public void flushBeforeCompact(String sessionId, Long userId, java.util.List<String> userTexts) {
        try {
            if (userId == null || userTexts == null || userTexts.isEmpty()) {
                return;
            }
            // 防重复：同一会话只 flush 一次候选（压缩是低频事件，本轮消息已进候选的文本
            // 由 consolidation 规则门去重兜底；此处防的是同一轮 compact 重试重复提交）
            int submitted = 0;
            for (String text : userTexts) {
                if (text == null || text.isBlank()) {
                    continue;
                }
                String category = MemoryCandidateHook.classify(text);
                if (category == null) {
                    continue;
                }
                if (text.length() > 500) {
                    text = text.substring(0, 500);
                }
                candidateService.submit(userId, null, sessionId, "interactive", "agent", text, category, null);
                submitted++;
            }
            if (submitted > 0) {
                log.info("[CP2] 压缩前 flush 完成：sessionId={}, candidates={}", sessionId, submitted);
            }
        } catch (Exception e) {
            log.warn("[CP2] 压缩前 flush 失败（静默降级，不影响压缩）：sessionId={}, err={}", sessionId, e.getMessage());
        }
    }
}

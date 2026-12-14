package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 知识索引孤儿恢复（P1/mid-02）
 *
 * <p>问题：索引走 @Async 进程内线程池，无持久队列——进程崩溃/重启后
 * status=1（processing）的文档无人认领，永久卡死。</p>
 *
 * <p>策略（不引消息队列，复用表状态机 + 定时补偿，与 TaskRuntimeRecovery 同款取舍）：
 * <ul>
 *   <li><b>启动恢复</b>：ApplicationReadyEvent 时把全部 processing 文档重置为 failed
 *       （附恢复说明，用户可删除重传或后续接入自动重试）；崩溃前已插入的部分 chunk
 *       由重传路径的 {@code deleteByDocumentId} 级联清理（deleteDocument 先清 chunk）。</li>
 *   <li><b>周期巡检</b>：每 10 分钟扫描 processing 超过 30 分钟的行——@Async 线程被杀
 *       （kill -9 / OOM）不会走启动恢复，靠巡检兜底；正常处理大文档不会超过该窗口。</li>
 * </ul></p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeIndexRecovery {

    /** processing 状态值（KnowledgeDocument.status：1=处理中） */
    private static final int STATUS_PROCESSING = 1;
    private static final int STATUS_FAILED = 3;

    /** 巡检窗口：processing 超过该时长视为孤儿 */
    private static final long STALE_WINDOW_MINUTES = 30;

    private final KnowledgeDocumentMapper documentMapper;

    /** 启动恢复：崩溃时在途的 processing 文档标记 failed（附可读说明） */
    @EventListener(ApplicationReadyEvent.class)
    public int recoverOnStartup() {
        List<KnowledgeDocument> orphans = documentMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDocument>()
                        .eq(KnowledgeDocument::getStatus, STATUS_PROCESSING));
        if (orphans.isEmpty()) {
            return 0;
        }
        for (KnowledgeDocument doc : orphans) {
            markOrphanFailed(doc, "服务重启时索引中断（原状态 processing）——请删除后重新上传");
        }
        log.info("[mid-02] 启动恢复：{} 个索引孤儿文档已标记 failed", orphans.size());
        return orphans.size();
    }

    /** 周期巡检：兜底 @Async 线程被强杀（不走启动钩子）的场景 */
    @Scheduled(fixedDelay = 600_000L, initialDelay = 120_000L)
    public void sweepStaleProcessing() {
        try {
            List<KnowledgeDocument> stale = documentMapper.selectList(
                    new LambdaQueryWrapper<KnowledgeDocument>()
                            .eq(KnowledgeDocument::getStatus, STATUS_PROCESSING)
                            .lt(KnowledgeDocument::getUpdateTime,
                                    java.time.LocalDateTime.now().minusMinutes(STALE_WINDOW_MINUTES)));
            if (stale.isEmpty()) {
                return;
            }
            for (KnowledgeDocument doc : stale) {
                markOrphanFailed(doc, "索引处理超时（>" + STALE_WINDOW_MINUTES + " 分钟仍 processing）——疑似线程异常终止，请删除后重新上传");
            }
            log.warn("[mid-02] 巡检发现 {} 个超时 processing 文档，已标记 failed", stale.size());
        } catch (Exception e) {
            // 巡检失败不抛出（定时任务隔离语义）
            log.error("[mid-02] 巡检失败：{}", e.getMessage());
        }
    }

    private void markOrphanFailed(KnowledgeDocument doc, String reason) {
        try {
            doc.setStatus(STATUS_FAILED);
            doc.setErrorMsg(reason);
            documentMapper.updateById(doc);
        } catch (Exception e) {
            log.error("[mid-02] 标记孤儿失败：docId={}, err={}", doc.getId(), e.getMessage());
        }
    }
}

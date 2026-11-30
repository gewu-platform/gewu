package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * V2.10.0 R2：历史 chunk content_tokens 后台重索引服务
 *
 * <p>V2.9.0 R1 引入 BM25（content_tokens + to_tsvector(simple)）时，存量 chunk 的
 * content_tokens 为 NULL（迁出未回填），BM25 对旧文档不生效。本服务按 id 游标分批
 * （每 {@value #BATCH_SIZE} 条）用 jieba 补分词回填，避免长事务阻塞。</p>
 *
 * <p>独立成类是为了让 @Async 通过 Spring 代理生效（同类内直接调用会短路走本地栈）。
 * 只处理 content_tokens IS NULL 的行（游标查询天然过滤），不重复索引已有 tokens 的行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChunkTokenReindexService {

    static final int BATCH_SIZE = 200;

    private final DocumentChunkMapper chunkMapper;

    /** 防并发重入：同一时刻只允许一个重索引任务 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    public boolean isRunning() {
        return running.get();
    }

    /**
     * 待回填的 chunk 数量（content_tokens IS NULL）
     */
    public long countPending() {
        return chunkMapper.countWithoutTokens();
    }

    /**
     * 后台重索引：按 id 游标每批 {@value #BATCH_SIZE} 条，回填后批量提交（逐条 update，无显式长事务）。
     * 所有异常内部兜住，不向上抛（异步异常不会传播到调用方）。
     */
    @Async("knowledgeExecutor")
    public void reindexAsync() {
        if (!running.compareAndSet(false, true)) {
            log.info("[reindex-tokens] task already running, skip");
            return;
        }
        try {
            long start = System.currentTimeMillis();
            long total = 0;
            long lastId = 0;
            while (true) {
                // 游标分批：回填后 content_tokens 非空，行自然退出查询结果集
                List<DocumentChunk> batch = chunkMapper.selectWithoutTokens(lastId, BATCH_SIZE);
                if (batch.isEmpty()) {
                    break;
                }
                int updated = 0;
                for (DocumentChunk chunk : batch) {
                    String tokens = ChineseTokenizer.tokenize(chunk.getContent());
                    // 带 content_tokens IS NULL 守卫：并发期间若被别处回填则不覆盖
                    updated += chunkMapper.updateContentTokens(chunk.getId(), tokens);
                    lastId = chunk.getId();
                }
                total += updated;
                log.info("[reindex-tokens] batch done: lastId={}, updated={}, cumulative={}",
                        lastId, updated, total);
            }
            log.info("[reindex-tokens] finished: total={}, elapsedMs={}",
                    total, System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.error("[reindex-tokens] failed", e);
        } finally {
            running.set(false);
        }
    }
}

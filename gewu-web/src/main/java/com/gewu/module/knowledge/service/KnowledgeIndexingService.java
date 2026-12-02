package com.gewu.module.knowledge.service;

import com.gewu.infrastructure.storage.FileStorage;
import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import com.gewu.module.setting.service.ModelProviderService;

/**
 * 知识库后台索引服务
 *
 * 独立成类是为了让 @Async 通过 Spring 代理生效
 * （同类内直接调用异步方法会短路走本地栈，拿不到代理）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeIndexingService {

    private static final int EMBEDDING_BATCH = 5;

    private final DocumentParseService parseService;
    private final ModelProviderService modelProviderService;
    private final DocumentChunkMapper chunkMapper;
    private final KnowledgeDocumentMapper documentMapper;
    /** V2.5.0 M1.1.1：文档本体在 MinIO，解析时经存储抽象取流 */
    private final FileStorage fileStorage;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 后台处理：解析 → 分块 → embed → 插 chunk → 更新 status。
     *
     * 不加类级 @Transactional——异步事务过长会长时间持连接；
     * 状态推进按需短事务或单条 update 即可。
     * 所有异常内部兜住，不向上抛（异步异常不会传播到调用方）。
     */
    @Async("knowledgeExecutor")
    public void processDocumentAsync(Long docId) {
        KnowledgeDocument doc = documentMapper.selectById(docId);
        if (doc == null) {
            log.warn("processDocumentAsync: document not found, id={}", docId);
            return;
        }

        String fileName = doc.getFileName();

        try {
            log.info("[async] parsing document: {}", fileName);
            // V2.5.0 M1.1.1：filePath 字段存 object key，从 MinIO 取流解析
            String text;
            try (var in = fileStorage.get(doc.getFilePath())) {
                text = parseService.extractText(fileName, in);
            }
            doc.setContent(text);

            log.info("[async] chunking document: {}", fileName);
            List<String> chunks = parseService.chunkText(text, doc.getFileSize());
            doc.setChunkCount(chunks.size());
            documentMapper.updateById(doc);

            log.info("[async] embedding {} chunks", chunks.size());
            List<DocumentChunk> chunkEntities = new ArrayList<>();
            int embeddedChunks = 0;
            boolean embeddingDegraded = false;
            String embeddingError = null;

            for (int i = 0; i < chunks.size(); i += EMBEDDING_BATCH) {
                int end = Math.min(i + EMBEDDING_BATCH, chunks.size());
                List<String> batch = chunks.subList(i, end);
                log.info("[async] embedding batch {}/{} (size={})",
                        i / EMBEDDING_BATCH + 1,
                        (chunks.size() + EMBEDDING_BATCH - 1) / EMBEDDING_BATCH,
                        batch.size());

                // V2.13.0 R2/T2.3：embedding 失败不再阻塞入库——降级 bm25-only（chunk 无向量）。
                // 检索侧 NULL 向量自然被相似度比较过滤，bm25 路与 RRF 融合不受影响；
                // 文档状态标记 degraded 可观测，embedding 恢复后重索引补齐向量。
                List<dev.langchain4j.data.embedding.Embedding> embeddings = List.of();
                try {
                    embeddings = modelProviderService.getEmbeddingModel().embedAll(toSegments(batch)).content();
                } catch (Exception ee) {
                    embeddingDegraded = true;
                    embeddingError = ee.getMessage();
                    log.warn("[async] embedding 失败，本批降级 bm25-only 入库：{}", ee.getMessage());
                }

                for (int j = 0; j < batch.size(); j++) {
                    DocumentChunk chunk = new DocumentChunk();
                    chunk.setDocumentId(doc.getId());
                    chunk.setChunkIndex(i + j);
                    chunk.setContent(batch.get(j));
                    // V2.9.0 R1 T1.1：建索引时同步写入分词文本，供 BM25 路 to_tsvector(simple) 使用
                    chunk.setContentTokens(ChineseTokenizer.tokenize(batch.get(j)));
                    if (j < embeddings.size()) {
                        float[] vec = embeddings.get(j).vector();
                        chunk.setDimension(vec.length);
                        chunk.setEmbedding(toVectorLiteral(vec));
                        embeddedChunks++;
                    }
                    chunkEntities.add(chunk);
                }
            }

            for (DocumentChunk chunk : chunkEntities) {
                chunkMapper.insertChunk(chunk);
            }

            doc.setStatus(2);
            // V2.13.0 R2/T2.3 可观测：降级入库时 errorMsg 记录降级原因与补齐指引（不标 failed）
            if (embeddingDegraded) {
                doc.setErrorMsg("bm25-only 降级：embedding 失败（" + embeddingError + "）——已可 BM25 检索，"
                        + "embedding 恢复后执行重索引补齐向量");
                log.warn("[async] document processed (bm25-only degraded): {}, chunks: {}, embedded: {}",
                        fileName, chunks.size(), embeddedChunks);
            } else {
                doc.setErrorMsg(null);
                log.info("[async] document processed: {}, chunks: {}", fileName, chunks.size());
            }
            documentMapper.updateById(doc);

        } catch (Exception e) {
            log.error("[async] document processing failed: {}", fileName, e);
            markFailed(docId, e.getMessage());
        }
    }

    private List<dev.langchain4j.data.segment.TextSegment> toSegments(List<String> texts) {
        List<dev.langchain4j.data.segment.TextSegment> segments = new ArrayList<>(texts.size());
        for (String text : texts) {
            segments.add(dev.langchain4j.data.segment.TextSegment.from(text));
        }
        return segments;
    }

    /**
     * float[] → pgvector 文本形式 "[0.1,-0.2,...]"
     */
    private String toVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(vec[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private void markFailed(Long docId, String message) {
        try {
            KnowledgeDocument fresh = documentMapper.selectById(docId);
            if (fresh == null) {
                return;
            }
            fresh.setStatus(3);
            String msg = message == null ? "unknown error" : message;
            if (msg.length() > 500) {
                msg = msg.substring(0, 500);
            }
            fresh.setErrorMsg(msg);
            documentMapper.updateById(fresh);
        } catch (Exception ex) {
            log.error("[async] failed to mark document as failed, id={}", docId, ex);
        }
    }
}

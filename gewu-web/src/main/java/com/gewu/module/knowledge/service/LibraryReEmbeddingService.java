package com.gewu.module.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.mapper.DocumentChunkVectorMapper;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import com.gewu.module.setting.service.ModelProviderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 库级重嵌入后台服务（V2.15.0 R4/T2.4：库切换向量模型 → 触发整库重嵌入）。
 *
 * <p>承诺口径（PLAN T2.4 降级，2026-12-08 行业调研）：非原子切换、进度可查——重嵌入期间
 * 旧模型向量照常可检索（model_id 行级共存），文档级 status 保证可见性。blue/green 双索引
 * 影子读列为后续候选，不进本版。</p>
 *
 * <p>断点续跑（T4.2）：按文档 status 粒度推进——逐文档「清旧向量 → 重嵌入 → 写新向量 →
 * 完成」，中断后重跑天然从失败文档续起（已完成文档的新向量行 model_id 已就位，幂等跳过）。
 * model_id 行级标记即断点依据。</p>
 *
 * <p>独立成类是为了让 @Async 通过 Spring 代理生效（与 ChunkTokenReindexService 同一范式）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryReEmbeddingService {

    static final int EMBEDDING_BATCH = 5;
    /** 旧列 vector(1024) typmod 冗余双写阈值（与 KnowledgeIndexingService 同口径） */
    private static final int LEGACY_EMBEDDING_DIM = 1024;

    private final KnowledgeLibraryMapper libraryMapper;
    private final KnowledgeDocumentMapper documentMapper;
    private final DocumentChunkMapper chunkMapper;
    private final DocumentChunkVectorMapper vectorMapper;
    private final ModelProviderService modelProviderService;
    /** P1/mid-03：重嵌入产生新维度后补建分维度部分 HNSW 索引（直接执行 DDL） */
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    /** 防并发重入：同一时刻只允许一个重嵌入任务 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    public boolean isRunning() {
        return running.get();
    }

    /** Controller 查询库实体用（保持 Controller → Service → Mapper 分层） */
    public KnowledgeLibrary getLibrary(String libraryId) {
        return libraryMapper.selectById(libraryId);
    }

    /**
     * T4.3 维度前置拦截：库配置向量模型的实际输出维度 ≠ 该库存量向量维度时拦截。
     *
     * <p>实现：以目标模型 embed 一条探针文本取实际维度，与**该目标模型已生成的存量向量**
     * 维度比对（model_id 行级区分新旧模型）。换模型导致的目标维度 ≠ 旧模型维度是正常场景，
     * 不拦截；仅当库内目标模型已有向量维度与目标模型当前输出不一致（数据污染/模型配置漂移）
     * 时拦截。模型不可用视为拦截（不可重嵌入）。</p>
     *
     * @return null = 校验通过可重嵌入；否则返回拦截原因文案
     */
    public String precheckDimensionMismatch(String libraryId) {
        KnowledgeLibrary lib = libraryMapper.selectById(libraryId);
        if (lib == null) {
            return "知识库不存在: " + libraryId;
        }
        if (lib.getEmbeddingProviderId() == null) {
            return null; // 全局默认模型，无失配语义（全局切换由既有文档化方案覆盖）
        }
        List<Integer> existingDims = vectorMapper.selectDistinctDimensionsByModel(
                libraryId, "provider:" + lib.getEmbeddingProviderId());
        if (existingDims.isEmpty()) {
            // 目标模型尚无向量（首次重嵌入/换模型）——旧模型维度不同是正常场景，不拦截
            return null;
        }
        var model = modelProviderService.resolveEmbeddingModelForLibrary(lib.getEmbeddingProviderId());
        if (model == null) {
            return "库绑定的向量模型已失效（不存在或类型不符），无法重嵌入";
        }
        int probeDim;
        try {
            probeDim = model.embed("维度探针").content().vector().length;
        } catch (Exception e) {
            return "向量模型探针失败: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        for (Integer dim : existingDims) {
            if (dim != null && dim != probeDim) {
                return String.format("维度失配拦截：库内目标模型（provider:%d）已生成向量维度 %d ≠ 当前模型输出维度 %d"
                                + "（目标模型维度漂移会污染同库检索），请先清理目标模型旧向量再重嵌入",
                        lib.getEmbeddingProviderId(), dim, probeDim);
            }
        }
        return null;
    }

    /**
     * 重嵌入进度（T2.4 进度可查）：库内各模型向量行数。
     */
    public List<Map<String, Object>> progress(String libraryId) {
        return vectorMapper.countByModel(libraryId);
    }

    /**
     * 整库重嵌入（后台异步）：逐文档「清旧向量 → 重嵌入 → 写新向量」。
     *
     * <p>旧向量清理由本任务负责（新向量全部写完后整库删旧模型行）；断点续跑：已完成
     * 文档的 chunk 已带新 model_id 向量行，重跑时幂等跳过（按 chunk 有无新模型向量行判定）。</p>
     */
    @Async("knowledgeExecutor")
    public void reEmbedLibraryAsync(String libraryId, String targetModelId) {
        if (!running.compareAndSet(false, true)) {
            log.info("[re-embed] task already running, skip: libraryId={}", libraryId);
            return;
        }
        try {
            long start = System.currentTimeMillis();
            List<KnowledgeDocument> docs = documentMapper.selectList(
                    new LambdaQueryWrapper<KnowledgeDocument>()
                            .eq(KnowledgeDocument::getKbId, libraryId)
                            .eq(KnowledgeDocument::getDeleted, 0)
                            .orderByAsc(KnowledgeDocument::getId));
            log.info("[re-embed] start: libraryId={} targetModelId={} documents={}",
                    libraryId, targetModelId, docs.size());

            int doneDocs = 0;
            int failedDocs = 0;
            for (KnowledgeDocument doc : docs) {
                try {
                    reEmbedDocument(doc, targetModelId);
                    doneDocs++;
                } catch (Exception e) {
                    failedDocs++;
                    log.warn("[re-embed] document failed（断点续跑：重跑时自动跳过已完成文档）: docId={}, err={}",
                            doc.getId(), e.getMessage());
                }
            }

            // 整库清旧：仅全部文档成功时执行——部分失败时保留失败文档的旧向量，
            // 供下次断点续跑续用（T2.4 承诺：重嵌入期间旧向量照常可检索）
            if (failedDocs == 0) {
                List<Map<String, Object>> progress = vectorMapper.countByModel(libraryId);
                boolean hasNewVectors = progress.stream()
                        .anyMatch(row -> targetModelId.equals(String.valueOf(row.get("model_id"))));
                if (hasNewVectors) {
                    int removed = 0;
                    for (Map<String, Object> row : progress) {
                        String modelId = String.valueOf(row.get("model_id"));
                        if (!targetModelId.equals(modelId)) {
                            removed += vectorMapper.deleteByLibraryAndModel(libraryId, modelId);
                        }
                    }
                    log.info("[re-embed] 旧模型向量清理完成: libraryId={} removed={}", libraryId, removed);
                }
            } else {
                log.warn("[re-embed] 部分文档失败（{}），跳过整库清旧——旧向量保留供断点续跑", failedDocs);
            }

            log.info("[re-embed] finished: libraryId={} docs={}/{} failed={} elapsedMs={}",
                    libraryId, doneDocs, docs.size(), failedDocs, System.currentTimeMillis() - start);

            // P1/mid-03：新维度出现后补建分维度部分 HNSW 索引——缺索引时该维度检索
            // 静默退化为 Seq Scan（数据量增长后明显变慢）；幂等（已存在跳过）。
            ensureHnswIndexes();
        } catch (Exception e) {
            log.error("[re-embed] failed: libraryId={}", libraryId, e);
        } finally {
            running.set(false);
        }
    }

    /**
     * P1/mid-03：为向量表中实际出现的每个维度补建分维度表达式部分 HNSW 索引（幂等）。
     *
     * <p>与 V16 迁移 DO 块同款 SQL（表达式 embedding::vector(N) + WHERE dimension=N）；
     * 索引名固定 idx_chunk_vector_hnsw_dim_{N}。失败仅告警不抛出（检索仍可用，
     * 但慢——运维可从日志发现）。先收集维度再逐个建（同会话游标未关闭时不能 CREATE INDEX）。</p>
     */
    private void ensureHnswIndexes() {
        try {
            List<Integer> dims = jdbcTemplate.queryForList(
                    "SELECT DISTINCT dimension FROM document_chunk_vector WHERE dimension IS NOT NULL",
                    Integer.class);
            for (Integer dim : dims) {
                if (dim == null || dim <= 0) {
                    continue;
                }
                String idxName = "idx_chunk_vector_hnsw_dim_" + dim;
                Boolean exists = jdbcTemplate.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM pg_indexes WHERE indexname = ?)",
                        Boolean.class, idxName);
                if (!Boolean.TRUE.equals(exists)) {
                    // dimension 为 INT 列来源，非用户输入——拼接安全（typmod 字面量不可参数化）
                    jdbcTemplate.execute("CREATE INDEX " + idxName
                            + " ON document_chunk_vector USING hnsw ((embedding::vector(" + dim
                            + ")) vector_cosine_ops) WHERE dimension = " + dim);
                    log.info("[re-embed] 已补建分维度 HNSW 索引：{}", idxName);
                }
            }
        } catch (Exception e) {
            log.warn("[re-embed] 补建 HNSW 索引失败（检索可降级但不报错）：{}", e.getMessage());
        }
    }

    /**
     * 单文档重嵌入：幂等——文档内全部 chunk 已有目标模型向量行则跳过；
     * 否则清该文档旧向量行、重嵌入、写新向量行。
     */
    private void reEmbedDocument(KnowledgeDocument doc, String targetModelId) {
        List<DocumentChunk> chunks = chunkMapper.selectByDocumentId(doc.getId());
        if (chunks.isEmpty()) {
            return;
        }
        // 幂等判定：全部 chunk 已有目标模型向量 → 跳过（断点续跑依据）
        long alreadyEmbedded = vectorMapper.selectCount(
                new LambdaQueryWrapper<com.gewu.module.knowledge.entity.DocumentChunkVector>()
                        .in(com.gewu.module.knowledge.entity.DocumentChunkVector::getChunkId,
                                chunks.stream().map(DocumentChunk::getId).toList())
                        .eq(com.gewu.module.knowledge.entity.DocumentChunkVector::getModelId, targetModelId));
        if (alreadyEmbedded >= chunks.size()) {
            log.info("[re-embed] document already embedded, skip: docId={}", doc.getId());
            return;
        }

        var model = modelProviderService.resolveEmbeddingModelForLibrary(
                libraryMapper.selectById(doc.getKbId()) != null
                        ? libraryMapper.selectById(doc.getKbId()).getEmbeddingProviderId()
                        : null);
        if (model == null) {
            throw new IllegalStateException("库级向量模型失效，无法重嵌入: docId=" + doc.getId());
        }

        // 先写新向量再清旧向量（T2.4 承诺：重嵌入期间旧向量照常可检索——
        // 若先清旧后写新，embed/insert 失败会让该文档向量路完全不可检索）。
        // 新旧向量按 model_id 行级共存，检索按 model_id 过滤不会混召。
        int embedded = 0;
        for (int i = 0; i < chunks.size(); i += EMBEDDING_BATCH) {
            int end = Math.min(i + EMBEDDING_BATCH, chunks.size());
            List<DocumentChunk> batch = chunks.subList(i, end);
            var embeddings = model.embedAll(batch.stream()
                    .map(c -> dev.langchain4j.data.segment.TextSegment.from(c.getContent()))
                    .toList()).content();
            for (int j = 0; j < batch.size() && j < embeddings.size(); j++) {
                float[] vec = embeddings.get(j).vector();
                com.gewu.module.knowledge.entity.DocumentChunkVector vector =
                        new com.gewu.module.knowledge.entity.DocumentChunkVector();
                vector.setChunkId(batch.get(j).getId());
                vector.setLibraryId(doc.getKbId());
                vector.setEmbedding(toVectorLiteral(vec));
                vector.setDimension(vec.length);
                vector.setModelId(targetModelId);
                vectorMapper.insertVector(vector);
                embedded++;
            }
        }
        // 新向量全部写完后，仅清理该文档的旧模型向量行（保留刚写的目标模型行）
        if (embedded > 0) {
            List<Map<String, Object>> byModel = vectorMapper.countByDocument(doc.getId());
            for (Map<String, Object> row : byModel) {
                String oldModelId = String.valueOf(row.get("model_id"));
                if (!targetModelId.equals(oldModelId)) {
                    vectorMapper.deleteByDocumentAndModel(doc.getId(), oldModelId);
                }
            }
        }
        log.info("[re-embed] document done: docId={} chunks={} embedded={}", doc.getId(), chunks.size(), embedded);
    }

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
}

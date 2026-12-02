package com.gewu.module.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.infrastructure.storage.FileStorage;
import com.gewu.module.setting.service.ModelProviderService;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.rerank.RerankService;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import com.gewu.module.knowledge.search.ReciprocalRankFusion;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 知识库业务服务
 *
 * 上传：同步落库 + 写入对象存储（MinIO），事务提交后触发后台异步解析/embedding；
 * 检索：查询向量化 → pgvector 余弦相似度 Top-K；
 * 删除：chunk 物理删除 + 文档软删 + 存储对象删除。
 * V2.5.0 M1.1.1：文件本体统一存 MinIO，库表 filePath 字段存 object key（原本地 uploads/ 已废弃）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService extends ServiceImpl<KnowledgeDocumentMapper, KnowledgeDocument> {

    private final ModelProviderService modelProviderService;
    private final DocumentChunkMapper chunkMapper;
    private final KnowledgeIndexingService indexingService;
    /** V2.5.0 M1.1.1：文件统一存 MinIO；库表仅存 object key */
    private final FileStorage fileStorage;
    /** V2.9.0 R1 T1.3：融合后精排（关闭/失败时原序返回） */
    private final RerankService rerankService;

    private static final int TOP_K = 5;

    /**
     * 相似度阈值（可配置）：multimodal 融合模型对「问题 vs 陈述文」的余弦相似度
     * 普遍低于 text 模型，0.6 会滤掉有效结果；默认 0.3，yml 可调。
     */
    @Value("${langchain4j.knowledge.similarity-threshold:0.3}")
    private double similarityThreshold;

    /** V2.12.2 C2/R1：BM25 AND 命中不足时 OR 补充召回（false 回到 V2.12.1 纯 AND 行为） */
    @Value("${gewu.knowledge.bm25-or-fallback:true}")
    private boolean bm25OrFallback;

    /**
     * 同步落库 + 落盘，并触发后台解析/embedding。
     *
     * 返回时 doc.status = 1（处理中），前端凭 id 轮询 {@link #getDocumentDetail} 拿最终状态：
     * 2 = 完成，3 = 失败（错误信息见 errorMsg）。
     */
    @Transactional
    public KnowledgeDocument saveDocument(MultipartFile file, String createdBy) throws IOException {
        String fileName = file.getOriginalFilename();
        String ext = getFileExtension(fileName);

        if (!List.of("pdf", "docx", "txt", "md").contains(ext.toLowerCase())) {
            throw new IllegalArgumentException("Unsupported file type: " + ext);
        }

        // V2.5.0 M1.1.1：文件统一写入 MinIO，库表仅存 object key（原 uploads/ 本地目录废弃）
        String objectKey = "knowledge/" + System.currentTimeMillis() + "_" + fileName;
        fileStorage.put(objectKey, file.getInputStream(), file.getSize(), file.getContentType());

        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setFileName(fileName);
        doc.setFileType(ext.toLowerCase());
        doc.setFileSize(file.getSize());
        doc.setStatus(1);
        doc.setCreatedBy(createdBy != null ? createdBy : "system");
        doc.setFilePath(objectKey);
        doc.setCreateTime(java.time.LocalDateTime.now());
        doc.setUpdateTime(java.time.LocalDateTime.now());

        this.save(doc);

        // 等事务提交后再触发异步处理
        // 否则异步线程在当前事务未提交时 selectById 会查不到数据（PostgreSQL 读已提交隔离级别）
        final Long docId = doc.getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                indexingService.processDocumentAsync(docId);
            }
        });

        return doc;
    }

    /**
     * V2.11.0 R5/T5.2：库级绑定聚合——按知识库 ID 实时聚合库下全部文档 ID。
     *
     * <p>当前知识库为单层结构（knowledge_document 无库实体/外键），唯一隐式库为
     * {@link #DEFAULT_KNOWLEDGE_BASE_ID} = 全库文档集合。检索时实时查询，新增/删除
     * 文档自动纳入，避免文档 ID 直绑随增删腐烂。未知库 ID 告警并忽略。</p>
     */
    public static final String DEFAULT_KNOWLEDGE_BASE_ID = "default";

    public List<Long> resolveLibraryDocumentIds(java.util.Collection<String> knowledgeBaseIds) {
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()) {
            return List.of();
        }
        boolean wholeLibrary = false;
        for (String id : knowledgeBaseIds) {
            if (DEFAULT_KNOWLEDGE_BASE_ID.equalsIgnoreCase(id == null ? null : id.trim())) {
                wholeLibrary = true;
            } else {
                log.warn("[R5/T5.2] 忽略未知知识库 ID '{}'（当前知识库为单层结构，仅支持 '{}'）",
                        id, DEFAULT_KNOWLEDGE_BASE_ID);
            }
        }
        if (!wholeLibrary) {
            return List.of();
        }
        return list(new LambdaQueryWrapper<KnowledgeDocument>()
                        .select(KnowledgeDocument::getId)
                        .eq(KnowledgeDocument::getDeleted, 0)
                        .orderByAsc(KnowledgeDocument::getId))
                .stream().map(KnowledgeDocument::getId)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /**
     * V2.9.0 R1 T1.2：全库检索入口（签名不变，内部改走混合召回 + 精排）
     */
    public List<KnowledgeSearchResult> search(String query, int topK) {
        return hybridSearch(query, null, topK);
    }

    /**
     * P8b：限定单文档内的检索（编排层 RAG 注入用），签名不变，内部改走混合召回。
     * 向量阈值仍按原逻辑放宽至配置值的 60%（限库内命中面更小）。
     */
    public List<KnowledgeSearchResult> searchByDocument(String query, Long documentId, int topK) {
        return hybridSearch(query, documentId, topK);
    }

    /**
     * V2.9.0 R1 T1.1：BM25 关键词召回（ts_rank_cd 排序，无相似度阈值）。
     * 查询串用与建索引一致的 jieba 分词口径处理。
     * V2.12.2 C2/R1：AND 命中不足 topK 时以 OR 重查补足（AND 命中排前），
     * 开关 {@code gewu.knowledge.bm25-or-fallback}（默认 true；关闭行为与 V2.12.1 一致）。
     */
    public List<KnowledgeSearchResult> searchBm25(String query, Long documentId, int topK) {
        String tsQuery = ChineseTokenizer.toTsQuery(query);
        if (tsQuery.isEmpty()) {
            return List.of();
        }
        int limit = topK > 0 ? topK : TOP_K;
        List<KnowledgeSearchResult> andHits = chunkMapper.searchBm25(tsQuery, documentId, limit);
        if (!bm25OrFallback || andHits.size() >= limit
                || tsQuery.indexOf('&') < 0) {
            return andHits;
        }
        // AND 命中不足且查询含多个词：OR 补充召回，AND 命中优先排前（按 chunkId 去重）
        String orQuery = ChineseTokenizer.toTsQueryOr(query);
        List<KnowledgeSearchResult> orHits = chunkMapper.searchBm25(orQuery, documentId, limit);
        if (orHits.isEmpty()) {
            return andHits;
        }
        Set<Long> seen = andHits.stream().map(KnowledgeSearchResult::getChunkId)
                .collect(Collectors.toSet());
        List<KnowledgeSearchResult> merged = new ArrayList<>(andHits);
        for (KnowledgeSearchResult r : orHits) {
            if (seen.add(r.getChunkId())) {
                merged.add(r);
            }
            if (merged.size() >= limit) {
                break;
            }
        }
        log.info("[R1] BM25 OR fallback: query='{}' andHits={} orSupplement={} merged={}",
                query, andHits.size(), merged.size() - andHits.size(), merged.size());
        return merged;
    }

    /**
     * V2.9.0 R1 T1.2/T1.4：向量 + BM25 两路各取 topK*2 → RRF(k=60) 融合 → 可选 rerank → topK。
     * 任一路异常不影响另一路；两路命中数与各阶段耗时写入日志。
     */
    public List<KnowledgeSearchResult> hybridSearch(String query, Long documentId, int topK) {
        int limit = topK > 0 ? topK : TOP_K;
        int candidateLimit = limit * 2;
        long vectorStart = System.nanoTime();
        List<KnowledgeSearchResult> vectorHits = List.of();
        String queryVecLiteral = null;
        try {
            Embedding queryEmbedding = modelProviderService.getEmbeddingModel().embed(query).content();
            queryVecLiteral = toVectorLiteral(queryEmbedding.vector());
            double threshold = documentId == null
                    ? similarityThreshold : Math.max(0.1, similarityThreshold * 0.6);
            vectorHits = documentId == null
                    ? chunkMapper.searchSimilar(queryVecLiteral, threshold, candidateLimit)
                    : chunkMapper.searchSimilarInDocument(queryVecLiteral, documentId, threshold, candidateLimit);
        } catch (Exception e) {
            log.warn("[R1] 向量召回失败，query='{}': {}", query, e.getMessage());
        }
        long vectorMs = (System.nanoTime() - vectorStart) / 1_000_000;

        long bm25Start = System.nanoTime();
        List<KnowledgeSearchResult> bm25Hits = List.of();
        try {
            bm25Hits = searchBm25(query, documentId, candidateLimit);
        } catch (Exception e) {
            // 迁移未执行/索引缺失时 BM25 路降级为空，不影响向量路
            log.warn("[R1] BM25 召回失败，query='{}': {}", query, e.getMessage());
        }
        long bm25Ms = (System.nanoTime() - bm25Start) / 1_000_000;

        long fusionStart = System.nanoTime();
        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(vectorHits, bm25Hits, limit);
        long fusionMs = (System.nanoTime() - fusionStart) / 1_000_000;

        List<KnowledgeSearchResult> finalHits = rerankService.rerank(query, fused, limit);
        log.info("[R1] hybrid search query='{}' documentId={} vectorHits={} bm25Hits={} fused={} final={} "
                        + "vectorMs={} bm25Ms={} fusionMs={}",
                query, documentId, vectorHits.size(), bm25Hits.size(), fused.size(), finalHits.size(),
                vectorMs, bm25Ms, fusionMs);

        if (finalHits.isEmpty() && queryVecLiteral != null) {
            // 保留旧行为：无命中时记录最高相似度，便于校准阈值
            try {
                List<KnowledgeSearchResult> probe =
                        chunkMapper.searchSimilar(queryVecLiteral, 0.0, 1);
                if (!probe.isEmpty()) {
                    log.warn("Search '{}' 0 hits at threshold {}, best similarity = {}",
                            query, similarityThreshold, probe.get(0).getSimilarity());
                }
            } catch (Exception ignored) {
                // 探针失败不影响检索结果
            }
        }
        return finalHits;
    }
    @Transactional
    public boolean deleteDocument(Long documentId) {
        // 1. 先获取文档路径（用于物理删除）
        KnowledgeDocument doc = this.getById(documentId);
        if (doc == null) {
            return false;
        }

        // 2. 删除关联 chunk 记录（物理删除，向量同步清除）
        chunkMapper.deleteByDocumentId(documentId);

        // 3. 软删除文档记录（@TableLogic 自动标记 deleted=1）
        boolean dbOk = this.removeById(documentId);

        // 4. 删除存储对象（filePath 字段存的是 object key）
        if (doc.getFilePath() != null) {
            try {
                boolean removed = fileStorage.delete(doc.getFilePath());
                if (removed) {
                    log.info("Deleted storage object: {}", doc.getFilePath());
                }
            } catch (Exception e) {
                log.warn("Failed to delete storage object for document {}: {}", documentId, e.getMessage());
            }
        }

        return dbOk;
    }

    public KnowledgeDocument getDocumentDetail(Long documentId) {
        return this.getById(documentId);
    }

    public List<KnowledgeDocument> listDocuments() {
        return this.list(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getDeleted, 0)
                .orderByDesc(KnowledgeDocument::getCreateTime));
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

    private String getFileExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(dot + 1) : "";
    }
}

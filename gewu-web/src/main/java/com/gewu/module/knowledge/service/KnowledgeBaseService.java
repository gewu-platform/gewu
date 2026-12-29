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

    /** V2.18.0/F-1.2：按 chunkId 取原文片段（引用回查） */
    public DocumentChunk getChunk(Long chunkId) {
        return chunkId == null ? null : chunkMapper.selectById(chunkId);
    }

    /** V2.18.0/F-1.2：按文档 id 取文档行（引用回查取文档名；软删文档仍可读，引用是历史事实） */
    public KnowledgeDocument getDocumentById(Long documentId) {
        return documentId == null ? null : this.getById(documentId);
    }

    private final ModelProviderService modelProviderService;
    private final DocumentChunkMapper chunkMapper;
    private final KnowledgeIndexingService indexingService;
    /** V2.14.0 R1：库实体 Mapper（resolveLibraryDocumentIds 存在性校验；V2.15.0 R3 分组） */
    private final com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper libraryMapper;
    // V3.0.0 R3.6：库级 ACL
    private final com.gewu.module.monitor.service.UsageQuotaService usageQuotaService;
    private final com.gewu.module.knowledge.service.KnowledgeLibraryAclService knowledgeLibraryAclService;
    /** V2.15.0 R1：独立向量表 Mapper（分组向量召回 + 维度解析） */
    private final com.gewu.module.knowledge.mapper.DocumentChunkVectorMapper vectorMapper;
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
        return saveDocument(file, createdBy, null);
    }

    /**
     * V2.14.0 R1/T1.6：上传指定库。kbId 缺省（null/空/未知库）落默认库——API 宽松保证
     * 存量调用兼容；前端 UI 层始终显式传库。
     */
    @Transactional
    public KnowledgeDocument saveDocument(MultipartFile file, String createdBy, String kbId) throws IOException {
        String fileName = file.getOriginalFilename();
        String ext = getFileExtension(fileName);

        if (!List.of("pdf", "docx", "txt", "md").contains(ext.toLowerCase())) {
            throw new IllegalArgumentException("Unsupported file type: " + ext);
        }

        // 库归属解析：显式传了且存在 → 该库；否则默认库（向后兼容语义与 V15 回填一致）
        String effectiveKbId = DEFAULT_KNOWLEDGE_BASE_ID;
        if (kbId != null && !kbId.isBlank()) {
            if (libraryMapper.selectById(kbId.trim()) == null) {
                throw new IllegalArgumentException("知识库不存在: " + kbId);
            }
            effectiveKbId = kbId.trim();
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
        doc.setKbId(effectiveKbId);
        doc.setCreateTime(java.time.LocalDateTime.now());
        doc.setUpdateTime(java.time.LocalDateTime.now());

        this.save(doc);

        // 等事务提交后再触发异步处理
        // 否则异步线程在当前事务未提交时 selectById 会查不到数据（PostgreSQL 读已提交隔离级别）
        final Long docId = doc.getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // P1/mid-02：try 包装——队列满时标记 failed 而非 CallerRuns 同步阻塞
                indexingService.tryProcessDocumentAsync(docId);
            }
        });

        return doc;
    }

    /**
     * V2.14.0 R1/T1.3：库级绑定聚合——按真实库实体（knowledge_library）过滤库下文档。
     *
     * <p>V2.11.0 时代为单层结构："default" 特判为全库聚合。V2.14.0 引入库实体后语义切换：
     * 传入的库 ID 直接按 {@code kb_id IN (...)} 过滤（"default" 即默认库的业务键，
     * 不再特判）；未传/传空 = 空集（不注入），<b>绝不退化为全库检索</b>；
     * 不存在或已删除的库 ID 告警后按空集处理（隔离优先于容错）。</p>
     */
    public static final String DEFAULT_KNOWLEDGE_BASE_ID = "default";

    public List<Long> resolveLibraryDocumentIds(java.util.Collection<String> knowledgeBaseIds) {
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()) {
            return List.of();
        }
        List<String> ids = knowledgeBaseIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        // 库存在性校验：未知/已删库过滤掉（告警可观测），防绑定悬空后退化为全库语义
        List<String> validIds = ids.stream()
                .filter(id -> libraryMapper.selectById(id) != null)
                .toList();
        java.util.Set<String> validSet = java.util.Set.copyOf(validIds);
        for (String id : ids) {
            if (!validSet.contains(id)) {
                log.warn("[V2.14.0] 忽略不存在或已删除的知识库 ID '{}'（隔离优先：不回退全库语义）", id);
            }
        }
        if (validIds.isEmpty()) {
            return List.of();
        }
        return list(new LambdaQueryWrapper<KnowledgeDocument>()
                        .select(KnowledgeDocument::getId)
                        .in(KnowledgeDocument::getKbId, validIds)
                        .eq(KnowledgeDocument::getDeleted, 0)
                        .orderByAsc(KnowledgeDocument::getId))
                .stream().map(KnowledgeDocument::getId)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /**
     * V2.9.0 R1 T1.2：检索入口（V2.14.0 语义：默认库范围混合召回 + 精排——
     * 原全库语义已随多库隔离废止；工作流节点等存量调用方等价于绑定默认库）。
     */
    public List<KnowledgeSearchResult> search(String query, int topK) {
        return hybridSearchInLibraries(query, List.of(DEFAULT_KNOWLEDGE_BASE_ID), topK, null);
    }

    /**
     * P8b：限定单文档内的检索（编排层 RAG 注入用），签名不变，内部改走混合召回。
     * 向量阈值仍按原逻辑放宽至覆写值的 60%（限单文档命中面更小；覆写空 = 全局配置）。
     * V2.14.0 T2.1：thresholdOverride 供 Agent 级 ragSimilarityThreshold 覆写。
     */
    public List<KnowledgeSearchResult> searchByDocument(String query, Long documentId, int topK,
                                                        Double thresholdOverride) {
        double base = thresholdOverride != null && thresholdOverride > 0
                ? thresholdOverride : similarityThreshold;
        return hybridSearchWithThreshold(query, documentId, topK, Math.max(0.1, base * 0.6));
    }

    /**
     * V2.14.0 T2.1：兼容旧签名（阈值走全局配置）。
     */
    public List<KnowledgeSearchResult> searchByDocument(String query, Long documentId, int topK) {
        return searchByDocument(query, documentId, topK, null);
    }

    /**
     * V2.14.0：以显式阈值执行单文档混合检索（原 hybridSearch 的阈值参数化变体，
     * 结构与 hybridSearch 完全同构）。
     */
    public List<KnowledgeSearchResult> hybridSearchWithThreshold(String query, Long documentId, int topK,
                                                                 double threshold) {
        int limit = topK > 0 ? topK : TOP_K;
        int candidateLimit = limit * 2;
        long vectorStart = System.nanoTime();
        List<KnowledgeSearchResult> vectorHits = List.of();
        String queryVecLiteral = null;
        try {
            // V2.15.0 R4：文档级检索也走新向量表——按文档所属库解析模型与维度，
            // 旧 document_chunk.embedding 列在非 1024 维模型下为空，不可再用于检索。
            vectorHits = searchVectorsInDocument(query, documentId, threshold, candidateLimit);
        } catch (Exception e) {
            log.warn("[V2.15.0] 文档级向量召回失败，query='{}': {}", query, e.getMessage());
        }
        long vectorMs = (System.nanoTime() - vectorStart) / 1_000_000;

        long bm25Start = System.nanoTime();
        List<KnowledgeSearchResult> bm25Hits = List.of();
        try {
            bm25Hits = searchBm25(query, documentId, candidateLimit);
        } catch (Exception e) {
            log.warn("[R1] BM25 召回失败，query='{}': {}", query, e.getMessage());
        }
        long bm25Ms = (System.nanoTime() - bm25Start) / 1_000_000;

        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(vectorHits, bm25Hits, limit);
        List<KnowledgeSearchResult> finalHits = rerankService.rerank(query, fused, limit);
        log.info("[R1] hybrid search (threshold override) query='{}' documentId={} threshold={} "
                        + "final={} vectorMs={} bm25Ms={}",
                query, documentId, threshold, finalHits.size(), vectorMs, bm25Ms);
        return finalHits;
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
        try {
            // V2.15.0 R4：与 hybridSearchWithThreshold 同款走新向量表（旧列不再用于检索）
            double threshold = documentId == null
                    ? similarityThreshold : Math.max(0.1, similarityThreshold * 0.6);
            vectorHits = searchVectorsInDocument(query, documentId, threshold, candidateLimit);
        } catch (Exception e) {
            log.warn("[V2.15.0] 向量召回失败，query='{}': {}", query, e.getMessage());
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

        if (finalHits.isEmpty()) {
            // 保留旧行为：无命中时记录最高相似度，便于校准阈值（V2.15.0 改走新向量表）
            try {
                double threshold = documentId == null
                        ? similarityThreshold : Math.max(0.1, similarityThreshold * 0.6);
                List<KnowledgeSearchResult> probe =
                        searchVectorsInDocument(query, documentId, 0.0, 1);
                if (!probe.isEmpty()) {
                    log.warn("Search '{}' 0 hits at threshold {}, best similarity = {}",
                            query, threshold, probe.get(0).getSimilarity());
                }
            } catch (Exception ignored) {
                // 探针失败不影响检索结果
            }
        }
        return finalHits;
    }

    /**
     * V2.14.0 R1/T1.4：限定库列表的混合检索（多库隔离主入口）。
     *
     * <p>语义红线：kbIds 为 null/空 = 空集（不注入），<b>不查库、不退化为全库检索</b>。</p>
     *
     * <p>V2.15.0 R3/T3.1：向量路按库的向量模型分组——每组解析 dimension（库内向量实际
     * 维度）后各 embed 一次 query、各查本组向量（SQL 显式携带 {@code dimension = ?} 谓词，
     * 配合分维度部分 HNSW 索引防计划器静默退化）；命中合并进 RRF 融合（BM25 路、rerank、
     * RRF 本身零改动）。T3.2 红线：分组键 = 向量模型而非库，同模型多库只 embed 一次。
     * T3.3 红线：绝对阈值按组独立施加，不跨组排序截断。</p>
     *
     * @param thresholdOverride 相似度阈值覆写（null = 全局配置值；V2.14.0 T2.1 Agent 级参数）
     */
    public List<KnowledgeSearchResult> hybridSearchInLibraries(String query, java.util.List<String> kbIds,
                                                               Integer topK, Double thresholdOverride) {
        if (kbIds == null || kbIds.isEmpty()) {
            return List.of();
        }
        // V3.0.0 R3.6：库级 ACL 检索准入（逐库断言可读；上下文/调用方信息经 SecurityContext 解析；
        // 平台管理员与租户管理员全量）——失败旁路语义不适用：不可读必须拒绝（防跨 ACL 取数）
        try {
            var auth = org.springframework.security.core.context.SecurityContextHolder
                    .getContext().getAuthentication();
            String username = auth != null ? auth.getName() : null;
            boolean manager = usageQuotaService != null && usageQuotaService.isCurrentUserAdmin();
            for (String kbId : kbIds) {
                knowledgeLibraryAclService.assertReadable(kbId, username, manager);
            }
        } catch (com.gewu.common.BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[R3.6] ACL 准入校验异常（放行，按现状语义）：{}", e.getMessage());
        }
        int limit = topK != null && topK > 0 ? topK : TOP_K;
        int candidateLimit = limit * 2;
        double threshold = thresholdOverride != null && thresholdOverride > 0
                ? thresholdOverride : similarityThreshold;

        long vectorStart = System.nanoTime();
        List<KnowledgeSearchResult> vectorHits;
        try {
            vectorHits = searchVectorsGroupedByModel(query, kbIds, threshold, candidateLimit);
        } catch (Exception e) {
            log.warn("[V2.15.0] 向量召回失败（库={}），query='{}': {}", kbIds, query, e.getMessage());
            vectorHits = List.of();
        }
        long vectorMs = (System.nanoTime() - vectorStart) / 1_000_000;

        long bm25Start = System.nanoTime();
        List<KnowledgeSearchResult> bm25Hits = List.of();
        try {
            String tsQuery = ChineseTokenizer.toTsQuery(query);
            if (!tsQuery.isEmpty()) {
                bm25Hits = chunkMapper.searchBm25InLibraries(tsQuery, kbIds, candidateLimit);
                // 与 searchBm25 同款 AND 不足 OR 补充（bm25OrFallback 开关语义一致）
                if (bm25OrFallback && bm25Hits.size() < candidateLimit && tsQuery.indexOf('&') >= 0) {
                    String orQuery = ChineseTokenizer.toTsQueryOr(query);
                    Set<Long> seen = bm25Hits.stream().map(KnowledgeSearchResult::getChunkId)
                            .collect(Collectors.toSet());
                    for (KnowledgeSearchResult r : chunkMapper.searchBm25InLibraries(orQuery, kbIds, candidateLimit)) {
                        if (seen.add(r.getChunkId())) {
                            bm25Hits.add(r);
                        }
                        if (bm25Hits.size() >= candidateLimit) {
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[V2.14.0] BM25 召回失败（库={}），query='{}': {}", kbIds, query, e.getMessage());
        }
        long bm25Ms = (System.nanoTime() - bm25Start) / 1_000_000;

        List<KnowledgeSearchResult> fused = ReciprocalRankFusion.fuse(vectorHits, bm25Hits, limit);
        List<KnowledgeSearchResult> finalHits = rerankService.rerank(query, fused, limit);
        log.info("[V2.14.0] hybrid search in libraries query='{}' kbIds={} vectorHits={} bm25Hits={} "
                        + "fused={} final={} vectorMs={} bm25Ms={}",
                query, kbIds, vectorHits.size(), bm25Hits.size(), fused.size(), finalHits.size(),
                vectorMs, bm25Ms);
        return finalHits;
    }

    /**
     * V2.15.0 R4：单文档向量召回（新向量表，兼容 documentId=null 的旧签名）。
     *
     * <p>模型解析：按文档所属库；库级模型失效 → 空集（BM25 照常）；全局默认组同时接纳
     * {@code legacy-global} 迁移存量向量。维度按该文档已有向量行逐个查询（显式 dimension
     * 谓词满足部分 HNSW 索引蕴含条件）。</p>
     */
    /** V3.0.0 R3 T3.3：向量检索租户过滤（上下文未设：平台管理员/后台旁路——查询不附 tenant 条件） */
    private Long tenantId() {
        return com.gewu.infrastructure.tenant.TenantContext.get();
    }

    private List<KnowledgeSearchResult> searchVectorsInDocument(String query, Long documentId,
                                                               double threshold, int candidateLimit) {
        String kbId = null;
        if (documentId != null) {
            KnowledgeDocument doc = this.getById(documentId);
            if (doc == null || Boolean.TRUE.equals(doc.getDeleted())) {
                return List.of();
            }
            kbId = doc.getKbId();
        }
        var lib = kbId != null ? libraryMapper.selectById(kbId) : null;
        Long providerId = lib != null ? lib.getEmbeddingProviderId() : null;
        var model = modelProviderService.resolveEmbeddingModelForLibrary(providerId);
        if (model == null) {
            log.warn("[V2.15.0] 单文档检索库级向量模型失效: docId={} providerId={}（降级 bm25-only）",
                    documentId, providerId);
            return List.of();
        }
        Embedding queryEmbedding = model.embed(query).content();
        String queryVecLiteral = toVectorLiteral(queryEmbedding.vector());
        List<String> modelIds = providerId != null
                ? List.of("provider:" + providerId)
                : List.of("global-default", "legacy-global");
        // 维度来自该库/文档的向量行（documentId=null 时取默认库）
        List<String> dimensionScope = documentId != null
                ? List.of(kbId) : List.of(DEFAULT_KNOWLEDGE_BASE_ID);
        java.util.Set<Integer> dimSet = new java.util.TreeSet<>();
        for (String scope : dimensionScope) {
            dimSet.addAll(vectorMapper.selectDistinctDimensions(scope));
        }
        List<KnowledgeSearchResult> allHits = new ArrayList<>();
        for (Integer dim : dimSet) {
            int d = requireSafeDimension(dim);
            allHits.addAll(documentId != null
                    ? vectorMapper.searchSimilarInDocument(queryVecLiteral, documentId, d,
                            modelIds, threshold, candidateLimit, tenantId())
                    : vectorMapper.searchSimilarInLibraries(queryVecLiteral, dimensionScope, d,
                            modelIds, threshold, candidateLimit, tenantId()));
        }
        return allHits;
    }

    /**
     * V2.17.2/B13：SQL ${dimension} 拼接（typmod 字面量不可参数化）的白名单收敛——
     * 维度值必须为 pgvector 合法 typmod（1–16000，非空），任何越界值直接拒凑
     * （防御纵深：dimSet 本源自 DB INT 列，此处约束写入路径/未来调用方不再退化）。
     */
    private static int requireSafeDimension(Integer dim) {
        if (dim == null || dim < 1 || dim > 16000) {
            throw new IllegalArgumentException("非法向量维度：" + dim);
        }
        return dim;
    }

    /**
     * V2.15.0 R3/T3.1：按库向量模型分组的向量召回。
     *
     * <p>分组规则：库 → knowledge_library.embedding_provider_id（null = 全局默认）。
     * 每组共用一个 query 向量（T3.2：分组键 = 模型）；维度取组内库向量行实际出现的
     * 维度（document_chunk_vector DISTINCT dimension）——SQL 按 {@code dimension = ?} +
     * {@code model_id = ?} 过滤保证组内向量同源可比。</p>
     *
     * <p>降级语义（T4.1）：库级模型失效/该库无任何向量 → 该组向量路空集，BM25 照常；
     * 全局默认模型 embed 失败 → 整体向量路空集（与 V2.14.0 行为一致）。</p>
     */
    private List<KnowledgeSearchResult> searchVectorsGroupedByModel(String query,
                                                                    java.util.List<String> kbIds,
                                                                    double threshold,
                                                                    int candidateLimit) {
        // ① 库 → 向量模型分组（分组键 = embeddingProviderId，null 归全局默认组）
        java.util.Map<Long, java.util.List<String>> groups = new java.util.LinkedHashMap<>();
        for (String kbId : kbIds.stream().distinct().toList()) {
            var lib = libraryMapper.selectById(kbId);
            Long providerId = lib != null ? lib.getEmbeddingProviderId() : null;
            groups.computeIfAbsent(providerId, k -> new ArrayList<>()).add(kbId);
            if (lib == null) {
                log.warn("[V2.15.0] 检索忽略不存在或已删除的知识库 ID '{}'（隔离优先）", kbId);
            }
        }

        // ② 每组 embed 一次 + 各查本组向量（不同维度并存时按组内实际维度逐维查询）
        List<KnowledgeSearchResult> allHits = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            Long providerId = entry.getKey();
            List<String> groupKbIds = entry.getValue();
            try {
                var groupModel = modelProviderService.resolveEmbeddingModelForLibrary(providerId);
                Embedding queryEmbedding = groupModel == null ? null : groupModel.embed(query).content();
                if (queryEmbedding == null) {
                    // T4.1：库级模型失效 → 本组向量路降级空集（BM25 照常）
                    log.warn("[V2.15.0] 组内库级向量模型失效，本组降级 bm25-only: providerId={} kbIds={}",
                            providerId, groupKbIds);
                    continue;
                }
                String queryVecLiteral = toVectorLiteral(queryEmbedding.vector());
                // 全局默认组须同时接纳迁移存量向量（legacy-global），否则旧向量静默不可召回
                List<String> modelIds = providerId != null
                        ? List.of("provider:" + providerId)
                        : List.of("global-default", "legacy-global");
                // 组内多库维度应一致（同模型）；合并去重防御漂移；空 = 该组尚无向量（新库/全降级）
                java.util.Set<Integer> dimSet = new java.util.TreeSet<>();
                for (String kbId : groupKbIds) {
                    dimSet.addAll(vectorMapper.selectDistinctDimensions(kbId));
                }
                for (Integer dim : dimSet) {
                    int d = requireSafeDimension(dim);
                    List<KnowledgeSearchResult> hits = vectorMapper.searchSimilarInLibraries(
                            queryVecLiteral, groupKbIds, d, modelIds, threshold, candidateLimit, tenantId());
                    allHits.addAll(hits);
                }
            } catch (Exception e) {
                // 单组失败不拖垮其它组（异常隔离语义与两路召回一致）
                log.warn("[V2.15.0] 向量组检索失败（providerId={} kbIds={}）：{}", providerId, groupKbIds, e.getMessage());
            }
        }
        return allHits;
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

    /**
     * V2.14.0 R1：按库列文档（库详情页用）；kbId 为空时返回全库（管理视图兼容）。
     */
    public List<KnowledgeDocument> listDocumentsByLibrary(String kbId) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getDeleted, 0);
        if (kbId != null && !kbId.isBlank()) {
            wrapper.eq(KnowledgeDocument::getKbId, kbId.trim());
        }
        wrapper.orderByDesc(KnowledgeDocument::getCreateTime);
        return this.list(wrapper);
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

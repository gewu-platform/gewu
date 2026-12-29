package com.gewu.module.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.DocumentChunkVector;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 文档分块向量 Mapper（V2.15.0 R1：向量存储分离）
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/knowledge/DocumentChunkVectorMapper.xml}
 * （阿里 Java 开发规范：Mapper 层 SQL 不写注解，集中 XML 便于维护）。</p>
 *
 * <p>⚠️ T1.3（行业调研修正）：检索 SQL 必须显式携带 {@code dimension = ?} 谓词——
 * 分维度部分 HNSW 索引仅在计划器能证明查询谓词蕴含索引谓词时被使用，否则静默退化为
 * 顺序扫描。全局默认组同时查 {@code global-default} + {@code legacy-global} 兼容
 * V16 搬移的存量向量。</p>
 */
@Mapper
public interface DocumentChunkVectorMapper extends BaseMapper<DocumentChunkVector> {

    /** 向量行插入（同事务与主表 chunk 行共用调用方事务） */
    int insertVector(DocumentChunkVector vector);

    /**
     * 多库联合向量检索。
     *
     * @param queryVec  查询向量的 pgvector 文本形式
     * @param kbIds     目标库业务键
     * @param dimension 向量维度（部分 HNSW 索引谓词蕴含，必传）
     * @param modelIds  该组接受的模型标识（全局默认组含 legacy-global 兼容存量）
     * @param threshold 最低相似度阈值（调用方按组独立施加）
     */
    List<KnowledgeSearchResult> searchSimilarInLibraries(@Param("queryVec") String queryVec,
                                                         @Param("kbIds") List<String> kbIds,
                                                         @Param("dimension") int dimension,
                                                         @Param("modelIds") List<String> modelIds,
                                                         @Param("threshold") double threshold,
                                                         @Param("topK") int topK, @Param("tenantId") Long tenantId);

    /** 单文档向量检索（Agent 文档级绑定） */
    List<KnowledgeSearchResult> searchSimilarInDocument(@Param("queryVec") String queryVec,
                                                        @Param("documentId") Long documentId,
                                                        @Param("dimension") int dimension,
                                                        @Param("modelIds") List<String> modelIds,
                                                        @Param("threshold") double threshold,
                                                        @Param("topK") int topK, @Param("tenantId") Long tenantId);

    /** T4.3：指定模型在库内已生成的向量维度清单（重嵌入前置拦截用，区分新旧模型） */
    List<Integer> selectDistinctDimensionsByModel(@Param("libraryId") String libraryId,
                                                  @Param("modelId") String modelId);

    /** T4.3：库内现存向量维度清单（重嵌入前置拦截用） */
    List<Integer> selectDistinctDimensions(@Param("libraryId") String libraryId);

    /** T2.4：库内各模型向量行数（进度可查） */
    List<Map<String, Object>> countByModel(@Param("libraryId") String libraryId);

    /** T4.2：删除库内指定模型的向量行（重嵌入完成后清旧保新） */
    int deleteByLibraryAndModel(@Param("libraryId") String libraryId, @Param("modelId") String modelId);

    /** T4.2：删除指定文档所属 chunk 的全部向量行（保留备用） */
    int deleteByDocumentId(@Param("documentId") Long documentId);

    /** T2.4：文档内按模型统计向量行数（写完新向量后定位旧模型行） */
    List<Map<String, Object>> countByDocument(@Param("documentId") Long documentId);

    /** T2.4：删除指定文档内指定模型的向量行（新向量写完后清旧，非目标模型才清） */
    int deleteByDocumentAndModel(@Param("documentId") Long documentId, @Param("modelId") String modelId);
}

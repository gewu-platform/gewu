package com.gewu.module.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.DocumentChunk;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 文档分块 Mapper
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/knowledge/DocumentChunkMapper.xml}（阿里 Java 规范）。</p>
 *
 * <p>embedding 字段在 XML 内显式 CAST(... AS vector)，绕过 BaseMapper 默认按 varchar
 * 发送导致的类型不匹配。传入的 embedding 必须是 pgvector 合法文本，如 {@code "[0.1,-0.2,...]"}。</p>
 */
@Mapper
public interface DocumentChunkMapper extends BaseMapper<DocumentChunk> {

    List<DocumentChunk> selectByDocumentId(@Param("documentId") Long documentId);

    /** 自定义插入：embedding 显式 CAST AS vector */
    int insertChunk(DocumentChunk chunk);

    /** 删除指定文档的全部分块 */
    int deleteByDocumentId(@Param("documentId") Long documentId);

    /**
     * 基于 pgvector 的余弦相似度检索。
     *
     * @param queryVec  查询向量的 pgvector 文本形式，如 "[0.1,-0.2,...]"
     * @param threshold 最低相似度阈值
     * @param topK      返回前 K 条
     */
    List<KnowledgeSearchResult> searchSimilar(@Param("queryVec") String queryVec,
                                              @Param("threshold") double threshold,
                                              @Param("topK") int topK);

    /** P8b：限定单文档的相似度检索（编排层 RAG 注入用） */
    List<KnowledgeSearchResult> searchSimilarInDocument(@Param("queryVec") String queryVec,
                                                        @Param("documentId") Long documentId,
                                                        @Param("threshold") double threshold,
                                                        @Param("topK") int topK);

    /** V2.10.0 R2：游标分批取待回填 chunk（content_tokens IS NULL），按 id 升序 */
    List<DocumentChunk> selectWithoutTokens(@Param("lastId") long lastId, @Param("limit") int limit);

    /** V2.10.0 R2：回填单条 content_tokens（不覆盖已有 tokens 的行） */
    int updateContentTokens(@Param("id") Long id, @Param("contentTokens") String contentTokens);

    /** V2.10.0 R2：待回填 chunk 总数 */
    long countWithoutTokens();

    /**
     * V2.9.0 R1 T1.1：BM25 关键词召回（ts_rank_cd 排序，无相似度阈值）。
     *
     * @param queryTokens to_tsquery('simple', ...) 表达式
     * @param documentId  为 null 时检索当前库范围（V2.14.0 起无跨库全库语义），否则限定单文档
     * @param topK        返回条数
     */
    List<KnowledgeSearchResult> searchBm25(@Param("queryTokens") String queryTokens,
                                           @Param("documentId") Long documentId,
                                           @Param("topK") int topK);

    /** V2.14.0 R1/T1.4：限定库列表的相似度检索（多库隔离主入口） */
    List<KnowledgeSearchResult> searchSimilarInLibraries(@Param("queryVec") String queryVec,
                                                         @Param("kbIds") List<String> kbIds,
                                                         @Param("threshold") double threshold,
                                                         @Param("topK") int topK);

    /** V2.14.0 R1/T1.4：限定库列表的 BM25 关键词召回（与 searchBm25 同构 + kb_id IN） */
    List<KnowledgeSearchResult> searchBm25InLibraries(@Param("queryTokens") String queryTokens,
                                                      @Param("kbIds") List<String> kbIds,
                                                      @Param("topK") int topK);
}

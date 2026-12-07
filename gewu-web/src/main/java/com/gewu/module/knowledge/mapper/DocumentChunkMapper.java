package com.gewu.module.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.DocumentChunk;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 文档分块 Mapper
 *
 * embedding 字段在 SQL 内显式 CAST(... AS vector)，绕过 BaseMapper 默认按 varchar
 * 发送导致的类型不匹配。传入的 embedding 必须是 pgvector 合法文本，如 "[0.1,-0.2,...]"
 */
@Mapper
public interface DocumentChunkMapper extends BaseMapper<DocumentChunk> {

    @Select("SELECT * FROM document_chunk WHERE document_id = #{documentId} ORDER BY chunk_index")
    List<DocumentChunk> selectByDocumentId(@Param("documentId") Long documentId);

    /**
     * 自定义插入：embedding 显式 CAST AS vector
     */
    @Insert("INSERT INTO document_chunk " +
            "  (document_id, chunk_index, content, content_tokens, embedding, dimension, create_time, update_time) " +
            "VALUES (" +
            "  #{documentId}, #{chunkIndex}, #{content}, #{contentTokens}, " +
            // V2.13.0 R2：embedding 可空（bm25-only 降级入库时 embedding=null → CAST(NULL) → NULL 向量）
            "  CAST(#{embedding} AS vector), " +
            "  #{dimension}, " +
            "  COALESCE(#{createTime}, CURRENT_TIMESTAMP), " +
            "  COALESCE(#{updateTime}, CURRENT_TIMESTAMP)" +
            ")")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertChunk(DocumentChunk chunk);

    /**
     * 删除指定文档的全部分块
     */
    @Delete("DELETE FROM document_chunk WHERE document_id = #{documentId}")
    int deleteByDocumentId(@Param("documentId") Long documentId);

    /**
     * 基于 pgvector 的余弦相似度检索
     *
     * {@code <=>} 是 pgvector 余弦距离操作符，值域 [0, 2]；相似度 = 1 - 距离。
     * 已过滤软删除文档（kd.deleted = 0）。
     *
     * @param queryVec  查询向量的 pgvector 文本形式，如 "[0.1,-0.2,...]"
     * @param threshold 最低相似度阈值
     * @param topK      返回前 K 条
     */
    @Select("SELECT dc.id AS chunk_id, " +
            "       dc.document_id AS document_id, " +
            "       dc.chunk_index AS chunk_index, " +
            "       dc.content AS content, " +
            "       kd.file_name AS document_name, " +
            "       1 - (dc.embedding <=> CAST(#{queryVec} AS vector)) AS similarity " +
            "FROM document_chunk dc " +
            "JOIN knowledge_document kd ON kd.id = dc.document_id " +
            "WHERE kd.deleted = 0 " +
            "  AND (1 - (dc.embedding <=> CAST(#{queryVec} AS vector))) >= #{threshold} " +
            "ORDER BY dc.embedding <=> CAST(#{queryVec} AS vector) ASC " +
            "LIMIT #{topK}")
    List<KnowledgeSearchResult> searchSimilar(@Param("queryVec") String queryVec,
                                              @Param("threshold") double threshold,
                                              @Param("topK") int topK);

    /**
     * P8b：限定单文档的相似度检索（编排层 RAG 注入用）
     * 与 searchSimilar 同构，增加 document_id 精确过滤
     */
    @Select("SELECT dc.id AS chunk_id, " +
            "       dc.document_id AS document_id, " +
            "       dc.chunk_index AS chunk_index, " +
            "       dc.content AS content, " +
            "       kd.file_name AS document_name, " +
            "       1 - (dc.embedding <=> CAST(#{queryVec} AS vector)) AS similarity " +
            "FROM document_chunk dc " +
            "JOIN knowledge_document kd ON kd.id = dc.document_id " +
            "WHERE kd.deleted = 0 " +
            "  AND dc.document_id = #{documentId} " +
            "  AND (1 - (dc.embedding <=> CAST(#{queryVec} AS vector))) >= #{threshold} " +
            "ORDER BY dc.embedding <=> CAST(#{queryVec} AS vector) ASC " +
            "LIMIT #{topK}")
    List<KnowledgeSearchResult> searchSimilarInDocument(@Param("queryVec") String queryVec,
                                                        @Param("documentId") Long documentId,
                                                        @Param("threshold") double threshold,
                                                        @Param("topK") int topK);

    /**
     * V2.10.0 R2：游标分批取待回填 chunk（content_tokens IS NULL），按 id 升序。
     * 回填后行自然退出结果集，游标推进即全量遍历。
     */
    @Select("SELECT id, content FROM document_chunk " +
            "WHERE content_tokens IS NULL AND id > #{lastId} " +
            "ORDER BY id ASC LIMIT #{limit}")
    List<DocumentChunk> selectWithoutTokens(@Param("lastId") long lastId, @Param("limit") int limit);

    /**
     * V2.10.0 R2：回填单条 content_tokens。
     * 带 content_tokens IS NULL 守卫：不覆盖已有 tokens 的行（不重复索引）。
     */
    @Update("UPDATE document_chunk SET content_tokens = #{contentTokens}, " +
            "update_time = CURRENT_TIMESTAMP " +
            "WHERE id = #{id} AND content_tokens IS NULL")
    int updateContentTokens(@Param("id") Long id, @Param("contentTokens") String contentTokens);

    /**
     * V2.10.0 R2：待回填 chunk 总数
     */
    @Select("SELECT COUNT(*) FROM document_chunk WHERE content_tokens IS NULL")
    long countWithoutTokens();

    /**
     * V2.9.0 R1 T1.1：基于 tsvector/tsquery 的 BM25 关键词召回（ts_rank_cd 排序）。
     *
     * <p>不设相似度阈值，仅按相关性排名取 Top-K；queryTokens 由 ChineseTokenizer 生成，
     * 格式为「词1&amp;词2&amp;词3」，避免外部输入直接进入 SQL 语法。</p>
     *
     * @param queryTokens to_tsquery('simple', ...) 表达式
     * @param documentId  为 null 时检索当前库范围（V2.14.0 起无跨库全库语义），否则限定单文档
     * @param topK        返回条数
     */
    @Select({
            "<script>",
            "SELECT dc.id AS chunk_id, ",
            "       dc.document_id AS document_id, ",
            "       dc.chunk_index AS chunk_index, ",
            "       dc.content AS content, ",
            "       kd.file_name AS document_name, ",
            "       ts_rank_cd(to_tsvector('simple', dc.content_tokens), ",
            "                  to_tsquery('simple', #{queryTokens})) AS similarity ",
            "FROM document_chunk dc ",
            "JOIN knowledge_document kd ON kd.id = dc.document_id ",
            "WHERE kd.deleted = 0 ",
            "  AND dc.content_tokens IS NOT NULL ",
            "  AND to_tsvector('simple', dc.content_tokens) @@ to_tsquery('simple', #{queryTokens}) ",
            "<if test='documentId != null'>",
            "  AND dc.document_id = #{documentId} ",
            "</if>",
            "ORDER BY similarity DESC, dc.id ASC ",
            "LIMIT #{topK}",
            "</script>"
    })
    List<KnowledgeSearchResult> searchBm25(@Param("queryTokens") String queryTokens,
                                           @Param("documentId") Long documentId,
                                           @Param("topK") int topK);

    /**
     * V2.14.0 R1/T1.4：限定库列表的相似度检索（多库隔离主入口）。
     * 与 searchSimilar 同构，增加 kd.kb_id IN 过滤——JOIN 兜底保证 chunk 只能命中
     * 其所属文档所在库；kbIds 为空时调用方应直接返回空集（不查库）。
     */
    @Select({
            "<script>",
            "SELECT dc.id AS chunk_id, ",
            "       dc.document_id AS document_id, ",
            "       dc.chunk_index AS chunk_index, ",
            "       dc.content AS content, ",
            "       kd.file_name AS document_name, ",
            "       1 - (dc.embedding <=> CAST(#{queryVec} AS vector)) AS similarity ",
            "FROM document_chunk dc ",
            "JOIN knowledge_document kd ON kd.id = dc.document_id ",
            "WHERE kd.deleted = 0 ",
            "  AND kd.kb_id IN ",
            "  <foreach collection='kbIds' item='kb' open='(' separator=',' close=')'>#{kb}</foreach> ",
            "  AND (1 - (dc.embedding <=> CAST(#{queryVec} AS vector))) >= #{threshold} ",
            "ORDER BY dc.embedding <=> CAST(#{queryVec} AS vector) ASC ",
            "LIMIT #{topK}",
            "</script>"
    })
    List<KnowledgeSearchResult> searchSimilarInLibraries(@Param("queryVec") String queryVec,
                                                         @Param("kbIds") java.util.List<String> kbIds,
                                                         @Param("threshold") double threshold,
                                                         @Param("topK") int topK);

    /**
     * V2.14.0 R1/T1.4：限定库列表的 BM25 关键词召回（与 searchBm25 同构 + kb_id IN）。
     */
    @Select({
            "<script>",
            "SELECT dc.id AS chunk_id, ",
            "       dc.document_id AS document_id, ",
            "       dc.chunk_index AS chunk_index, ",
            "       dc.content AS content, ",
            "       kd.file_name AS document_name, ",
            "       ts_rank_cd(to_tsvector('simple', dc.content_tokens), ",
            "                  to_tsquery('simple', #{queryTokens})) AS similarity ",
            "FROM document_chunk dc ",
            "JOIN knowledge_document kd ON kd.id = dc.document_id ",
            "WHERE kd.deleted = 0 ",
            "  AND dc.content_tokens IS NOT NULL ",
            "  AND kd.kb_id IN ",
            "  <foreach collection='kbIds' item='kb' open='(' separator=',' close=')'>#{kb}</foreach> ",
            "  AND to_tsvector('simple', dc.content_tokens) @@ to_tsquery('simple', #{queryTokens}) ",
            "ORDER BY similarity DESC, dc.id ASC ",
            "LIMIT #{topK}",
            "</script>"
    })
    List<KnowledgeSearchResult> searchBm25InLibraries(@Param("queryTokens") String queryTokens,
                                                      @Param("kbIds") java.util.List<String> kbIds,
                                                      @Param("topK") int topK);
}

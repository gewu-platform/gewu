package com.gewu.module.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.memory.dto.MemorySearchResult;
import com.gewu.module.memory.entity.MemoryEntry;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 长期记忆 Mapper（V2.11.0 R4 T4.1/T4.2）
 *
 * <p>向量写入必须走自定义 SQL 的 CAST(... AS vector)；任何普通 BaseMapper update
 * 若携带 embedding 字段都会以 varchar 发送，触发 pgvector 类型不匹配。</p>
 */
@Mapper
public interface MemoryEntryMapper extends BaseMapper<MemoryEntry> {

    /** 新增条目（embedding 可为 null：CAST(NULL AS vector) 合法） */
    @Insert("INSERT INTO memory_entry " +
            "  (user_id, agent_id, content, category, source, session_id, embedding, embedding_status, " +
            "   enabled, create_time, update_time) " +
            "VALUES (" +
            "  #{userId}, #{agentId}, #{content}, #{category}, #{source}, #{sessionId}, " +
            "  CAST(#{embedding} AS vector), #{embeddingStatus}, #{enabled}, " +
            "  COALESCE(#{createTime}, CURRENT_TIMESTAMP), COALESCE(#{updateTime}, CURRENT_TIMESTAMP)" +
            ")")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertEntry(MemoryEntry entry);

    /**
     * 向量路：pgvector 余弦相似度 Top-K（仅 done 且 enabled 的条目）。
     * agentId=null 时只召回用户全局记忆；非 null 时全局记忆 + 该 Agent 的记忆。
     */
    @Select({"<script>",
            "SELECT id, user_id, agent_id, content, category, source, session_id, create_time, update_time, ",
            "       1 - (embedding &lt;=&gt; CAST(#{queryVec} AS vector)) AS similarity ",
            "FROM memory_entry ",
            "WHERE user_id = #{userId} AND enabled = 1 AND embedding_status = 'done' ",
            "<if test='agentId == null'> AND agent_id IS NULL </if>",
            "<if test='agentId != null'> AND (agent_id IS NULL OR agent_id = #{agentId}) </if>",
            "AND (1 - (embedding &lt;=&gt; CAST(#{queryVec} AS vector))) &gt;= #{threshold} ",
            "ORDER BY embedding &lt;=&gt; CAST(#{queryVec} AS vector) ASC LIMIT #{topK}",
            "</script>"})
    List<MemorySearchResult> searchSimilarInMemory(@Param("queryVec") String queryVec,
                                                   @Param("userId") Long userId,
                                                   @Param("agentId") String agentId,
                                                   @Param("threshold") double threshold,
                                                   @Param("topK") int topK);

    /**
     * 关键词路：jieba 分词后逐词 content ILIKE（OR 命中），返回命中词数 hit_count；
     * hit_count 仅作为候选因子，最终排序由 MemoryRecency 叠加时间衰减在 Java 侧完成。
     * token 来自 ChineseTokenizer（仅字母数字），不进 SQL 语法，避免注入。
     */
    @Select({"<script>",
            "SELECT id, user_id, agent_id, content, category, source, session_id, create_time, update_time, ",
            "       (<foreach collection='tokens' item='t' separator=' + '> ",
            "          (CASE WHEN content ILIKE ('%' || #{t} || '%') THEN 1 ELSE 0 END) ",
            "        </foreach>) AS hit_count, 0.0 AS similarity ",
            "FROM memory_entry ",
            "WHERE user_id = #{userId} AND enabled = 1 ",
            "<if test='agentId == null'> AND agent_id IS NULL </if>",
            "<if test='agentId != null'> AND (agent_id IS NULL OR agent_id = #{agentId}) </if>",
            "AND ( <foreach collection='tokens' item='t' separator=' OR '> ",
            "       content ILIKE ('%' || #{t} || '%') ",
            "     </foreach> ) ",
            "ORDER BY hit_count DESC, update_time DESC, id DESC LIMIT #{topK}",
            "</script>"})
    List<MemorySearchResult> searchByKeyword(@Param("userId") Long userId,
                                             @Param("agentId") String agentId,
                                             @Param("tokens") List<String> tokens,
                                             @Param("topK") int topK);

    /** 是否存在启用记忆（决定会话开始是否值得调用嵌入服务） */
    @Select("SELECT COUNT(*) FROM memory_entry WHERE user_id = #{userId} AND enabled = 1")
    long countEnabled(@Param("userId") Long userId);

    /** 异步重算成功：写向量 + 标 done */
    @Update("UPDATE memory_entry SET embedding = CAST(#{embedding} AS vector), " +
            "embedding_status = 'done', update_time = CURRENT_TIMESTAMP WHERE id = #{id}")
    int updateEmbedding(@Param("id") Long id, @Param("embedding") String embedding);

    /** 异步重算失败：标 failed（不删除条目、不阻断主流程） */
    @Update("UPDATE memory_entry SET embedding_status = 'failed', update_time = CURRENT_TIMESTAMP WHERE id = #{id}")
    int markEmbeddingFailed(@Param("id") Long id);

    /** 修改正文/类别：重置向量状态，等待异步重算 */
    @Update("UPDATE memory_entry SET content = #{content}, category = #{category}, " +
            "embedding_status = 'pending', update_time = CURRENT_TIMESTAMP " +
            "WHERE id = #{id} AND user_id = #{userId}")
    int updateContent(@Param("id") Long id, @Param("userId") Long userId,
                      @Param("content") String content, @Param("category") String category);

    @Update("UPDATE memory_entry SET enabled = #{enabled}, update_time = CURRENT_TIMESTAMP " +
            "WHERE id = #{id} AND user_id = #{userId}")
    int updateEnabled(@Param("id") Long id, @Param("userId") Long userId, @Param("enabled") int enabled);

    /** 删除并保证本人维度（返回 0 表示条目不存在或非本人） */
    @Delete("DELETE FROM memory_entry WHERE id = #{id} AND user_id = #{userId}")
    int deleteByUser(@Param("id") Long id, @Param("userId") Long userId);
}

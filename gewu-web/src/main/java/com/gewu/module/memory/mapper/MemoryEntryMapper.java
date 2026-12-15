package com.gewu.module.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.memory.dto.MemorySearchResult;
import com.gewu.module.memory.entity.MemoryEntry;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 长期记忆 Mapper（V2.11.0 R4 T4.1/T4.2）
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/memory/MemoryEntryMapper.xml}（阿里 Java 规范）。</p>
 *
 * <p>向量写入必须走自定义 SQL 的 CAST(... AS vector)；任何普通 BaseMapper update
 * 若携带 embedding 字段都会以 varchar 发送，触发 pgvector 类型不匹配。</p>
 */
@Mapper
public interface MemoryEntryMapper extends BaseMapper<MemoryEntry> {

    /** 新增条目（embedding 可为 null：CAST(NULL AS vector) 合法） */
    int insertEntry(MemoryEntry entry);

    /**
     * 向量路：pgvector 余弦相似度 Top-K（仅 done 且 enabled 且维度匹配的条目）。
     * agentId=null 时只召回用户全局记忆；非 null 时全局记忆 + 该 Agent 的记忆。
     * V2.17.x/C8：queryDim = query 向量维度，防混维 <=> 比较报错。
     */
    List<MemorySearchResult> searchSimilarInMemory(@Param("queryVec") String queryVec,
                                                   @Param("userId") Long userId,
                                                   @Param("agentId") String agentId,
                                                   @Param("threshold") double threshold,
                                                   @Param("topK") int topK,
                                                   @Param("queryDim") int queryDim);

    /**
     * 关键词路：jieba 分词后逐词 content ILIKE（OR 命中），返回命中词数 hit_count；
     * hit_count 仅作为候选因子，最终排序由 MemoryRecency 叠加时间衰减在 Java 侧完成。
     * token 来自 ChineseTokenizer（仅字母数字），不进 SQL 语法，避免注入。
     */
    List<MemorySearchResult> searchByKeyword(@Param("userId") Long userId,
                                             @Param("agentId") String agentId,
                                             @Param("tokens") List<String> tokens,
                                             @Param("topK") int topK);

    /** 是否存在启用记忆（决定会话开始是否值得调用嵌入服务） */
    long countEnabled(@Param("userId") Long userId);

    /** 异步重算成功：写向量 + 维度 + 标 done（V2.17.x/C8：dimension 随写入模型钉死） */
    int updateEmbedding(@Param("id") Long id, @Param("embedding") String embedding,
                        @Param("dimension") Integer dimension);

    /** V2.17.x/C8：pending 条目清单（启动恢复/维度切换重算巡检用） */
    List<MemoryEntry> selectPendingEntries();

    /** 异步重算失败：标 failed（不删除条目、不阻断主流程） */
    int markEmbeddingFailed(@Param("id") Long id);

    /** 修改正文/类别：重置向量状态，等待异步重算 */
    int updateContent(@Param("id") Long id, @Param("userId") Long userId,
                      @Param("content") String content, @Param("category") String category);

    int updateEnabled(@Param("id") Long id, @Param("userId") Long userId, @Param("enabled") int enabled);

    /** 删除并保证本人维度（返回 0 表示条目不存在或非本人） */
    int deleteByUser(@Param("id") Long id, @Param("userId") Long userId);
}

package com.gewu.module.memory.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * V2.11.0 R4 T4.2：记忆检索命中结果（关键词路 / 向量路同构，供 RRF 融合与注入使用）
 */
@Data
public class MemorySearchResult {

    private Long id;

    private String content;

    private String category;

    private String source;

    /** V2.23.0 MA1：来源闭集 manual|agent|untrusted|system（注入标注三态化依据） */
    private String origin;

    private String agentId;

    private String sessionId;

    /** 向量余弦相似度；关键词路为 0.0 */
    private Double similarity;

    /** 关键词路命中的分词数；向量路为 null */
    private Integer hitCount;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

package com.gewu.module.knowledge.dto;

import lombok.Data;

/**
 * 知识检索结果 DTO
 */
@Data
public class KnowledgeSearchResult {

    /**
     * 分块 ID
     */
    private Long chunkId;

    /**
     * 所属文档 ID
     */
    private Long documentId;

    /**
     * 文档名称
     */
    private String documentName;

    /**
     * 分块内容
     */
    private String content;

    /**
     * 分块序号
     */
    private Integer chunkIndex;

    /**
     * 相似度（余弦，1 - 距离）
     */
    private Double similarity;

    /**
     * V2.9.0 R1 T1.3：rerank 相关性分数（未开启精排时为 null）
     */
    private Double rerankScore;

    /**
     * V2.15.0 R3/T3.4：命中向量行的模型标识（检索测试台可观测，调阈值用；BM25 路为 null）
     */
    private String modelId;

    /**
     * V2.15.0 R3/T3.4：命中向量行的维度（同上；BM25 路为 null）
     */
    private Integer dimension;
}

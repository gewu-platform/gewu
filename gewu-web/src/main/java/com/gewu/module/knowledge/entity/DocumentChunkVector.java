package com.gewu.module.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文档分块向量实体（V2.15.0 R1：向量存储分离）
 *
 * <p>对应表：document_chunk_vector。向量从 {@code document_chunk.embedding} 单列剥离，
 * embedding 列无固定维度 typmod——不同维度/模型的向量天然并存，是库级 embedding 的前提。</p>
 *
 * <p>注意：embedding 在实体中为 String（pgvector 文本形式 {@code "[0.1,-0.2,...]"}），
 * 插入/检索由自定义 SQL 显式 {@code CAST(... AS vector)}。</p>
 */
@Data
@TableName("document_chunk_vector")
public class DocumentChunkVector {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属分块 ID（FK → document_chunk.id ON DELETE CASCADE） */
    private Long chunkId;

    /** 冗余归属列（文档挂库业务键）：检索过滤免回 JOIN 主文档，以 kd.kb_id 为准 */
    private String libraryId;

    /** 向量（pgvector 文本形式，插入时 CAST AS vector；无固定维度） */
    private String embedding;

    /** 向量维度；分维度部分 HNSW 索引的谓词列，检索 SQL 必须显式携带 dimension = ? */
    private Integer dimension;

    /** 生成该向量的 embedding 模型标识（llm_provider.name 或 legacy-global） */
    private String modelId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

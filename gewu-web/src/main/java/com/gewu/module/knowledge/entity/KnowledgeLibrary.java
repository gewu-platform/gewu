package com.gewu.module.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库实体（V2.14.0 R1/R3：多库隔离）
 *
 * <p>对应表：knowledge_library。id 为 TEXT 业务键——seed 固定键
 * {@code default}（默认库）/{@code evals}（评测库），用户建库为 UUID。
 * 删除语义 = 软删；{@code is_default} 行删除端点拒绝（默认库保护）。</p>
 */
@Data
@TableName("knowledge_library")
public class KnowledgeLibrary {

    /** 库业务键（seed 固定键或 UUID） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 库名称（唯一） */
    private String name;

    /** 描述 */
    private String description;

    /** 是否默认库 - 1:是（删除端点 403 保护） */
    private Integer isDefault;

    /**
     * 库级向量模型绑定（V2.15.0 R2）：指向 llm_provider(id) 且 provider_type=embedding；
     * NULL = 全局默认 embedding（向后兼容零强制）。维度随库钉死，切换模型需整库重嵌入。
     */
    private Long embeddingProviderId;

    /** 创建人 */
    private String createdBy;
    
    /** V3.0.0 R3.6：可见性 all（租户内全可见，默认）/ creator（仅创建人）/ shared（创建人+显式共享） */
    private String visibility;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /** 逻辑删除 - 0:正常 / 1:已删除 */
    @TableLogic
    private Integer deleted;
}

package com.gewu.module.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 库级 ACL 显式共享（V3.0.0 R3.6）：creator/all 语义之外的定向授权；范围红线仅 knowledge 链路。
 */
@Data
@TableName("knowledge_library_share")
public class KnowledgeLibraryShare implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String libraryId;

    private Long userId;

    private String grantedBy;

    private LocalDateTime createTime;
}

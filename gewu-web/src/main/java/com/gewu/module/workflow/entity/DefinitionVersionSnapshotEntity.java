package com.gewu.module.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 定义版本快照（V3.0.0 R3.5+R8）：工作流/Agent 定义更新前留档；回滚写回主表并再次快照留痕。
 */
@Data
@TableName("definition_version_snapshot")
public class DefinitionVersionSnapshotEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** workflow / agent */
    private String resourceType;

    private String resourceId;

    /** 快照对应的主表 version（被覆盖前的版本号） */
    private Integer versionNo;

    /** 完整定义 JSON（工作流=graph_json；Agent=定义全字段 JSON） */
    private String snapshotJson;

    private String operator;

    private String note;

    private LocalDateTime createTime;
}

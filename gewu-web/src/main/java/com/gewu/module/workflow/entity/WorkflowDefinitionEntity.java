package com.gewu.module.workflow.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 工作流定义（V2.22.0 R-A）：定义从「database/workflows/{id}.json 文件」迁库（前置 A），
 * `WorkflowDefinitionRegistry` 改为 DB 加载 + 缓存失效；V3.0.0 R3（定义挂租户）/
 * R3.5（版本快照回滚）的硬前置。
 *
 * <p>{@code graphJson} 为完整 WorkflowGraph JSON（结构校验在服务层经
 * {@code WorkflowGraph.fromJson} 执行）；{@code name} 冗余自 JSON 便于列表展示；
 * {@code version} 仅预留（保存即 +1），本版不实现快照。</p>
 */
@Data
@TableName("workflow_definition")
public class WorkflowDefinitionEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 定义 ID（原文件名去扩展名；JSON 内 id 需一致，保存时校验） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 定义名称（冗余自 JSON.name，列表展示用） */
    private String name;

    /** 完整 WorkflowGraph JSON */
    private String graphJson;

    /** 是否启用 - 1=启用 0=禁用（禁用后 registry 不加载） */
    private Integer enabled;

    /** 定义版本号（保存即 +1；R3.5 快照前置列，本版不实现快照） */
    private Integer version;

    /** 创建人（用户名；迁移导入行为 system） */
    private String creatorId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

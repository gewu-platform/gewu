package com.gewu.module.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.workflow.entity.WorkflowDefinitionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流定义 Mapper（V2.22.0 R-A）：定义迁库后的 CRUD 数据访问。
 */
@Mapper
public interface WorkflowDefinitionMapper extends BaseMapper<WorkflowDefinitionEntity> {
}

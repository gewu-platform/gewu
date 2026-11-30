package com.gewu.module.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.workflow.entity.WorkflowRuntimeNodeEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流运行时逐节点 Mapper（V2.9.0 R2）
 */
@Mapper
public interface WorkflowRuntimeNodeMapper extends BaseMapper<WorkflowRuntimeNodeEntity> {
}

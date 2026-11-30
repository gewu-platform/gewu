package com.gewu.module.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 通用任务运行时 Mapper（V2.11.0 R1 T1.1）。
 * 本项目不使用 MapperScan，以 @Mapper 注解注册（对齐 WorkflowRuntimeMapper）。
 */
@Mapper
public interface TaskRuntimeMapper extends BaseMapper<TaskRuntimeEntity> {
}

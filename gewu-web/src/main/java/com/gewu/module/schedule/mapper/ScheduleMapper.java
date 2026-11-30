package com.gewu.module.schedule.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.schedule.entity.ScheduleEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 定时调度 Mapper（V2.11.0 R2 T2.1）。
 * 本项目不使用 MapperScan，以 @Mapper 注解注册（对齐 TaskRuntimeMapper）。
 */
@Mapper
public interface ScheduleMapper extends BaseMapper<ScheduleEntity> {
}

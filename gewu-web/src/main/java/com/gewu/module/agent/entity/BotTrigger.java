package com.gewu.module.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Bot 触发器（V3.0.0 R10/TR2）：schedule 型复用 ScheduleExecutionService 触发面
 * （落到 schedule 表行，R5 租户上下文/预检全生效）；event 型由 AgentEventBus 派发（TR1）。
 */
@Data
@TableName("bot_trigger")
public class BotTrigger implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** agent_definition.id（config.role='bot'） */
    private String botId;

    /** schedule / event / manual */
    private String triggerType;

    private String cron;

    private Long intervalSeconds;

    /** event 型：agent.turn_completed / subagent.done / workflow.completed / inbox.message */
    private String eventType;

    /** schedule 型落到 schedule 表的行 id（复用触发面） */
    private Long scheduleId;

    /** 触发任务文本模板（{event}/{message} 占位） */
    private String promptTemplate;

    private Integer enabled;

    private LocalDateTime lastRunAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

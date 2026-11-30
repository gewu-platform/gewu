package com.gewu.module.schedule.dto;

import lombok.Data;

/**
 * 调度新增/更新请求体（V2.11.0 R2 T2.1/T2.3）。
 *
 * <p>cron 与 intervalSeconds 必须恰好填一个；payloadType 仅接受
 * workflow_run | agent_message（后者本批次仅预留，创建合法但触发时执行器拒绝并留档失败原因）。</p>
 */
@Data
public class ScheduleRequest {

    /** 调度名称 */
    private String name;

    /** cron 表达式（Spring CronExpression，6 位秒开头），与 intervalSeconds 二选一 */
    private String cron;

    /** 固定间隔秒数，与 cron 二选一 */
    private Long intervalSeconds;

    /** 载荷类型 - workflow_run | agent_message（预留） */
    private String payloadType;

    /** 载荷引用 - workflow_run: 工作流 id；agent_message: agent+message JSON */
    private String payloadRef;

    /** 是否启用（缺省 true） */
    private Boolean enabled;
}

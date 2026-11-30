-- V2.11.0 R2 T2.1：最小调度器表（cron 表达式 / 固定间隔二选一，载荷绑定工作流运行或 Agent 消息）
-- 取舍记录（V2.11.0-PLAN R2）：不做复杂依赖 DAG；与 V2.10.0 R3 hooks 候选合并设计后续再议。
-- cron 使用 Spring 自带 CronExpression（6 位、秒开头），不引新依赖；
-- 服务重启时由 ScheduleService 启动钩子重算 next_run_at（错过的时间窗不补跑，避免重启突发风暴）。
-- 触发历史：每次执行写 task_runtime 一行（T2.3），以 parent_session_id='schedule:{id}' 关联调度行。

CREATE TABLE IF NOT EXISTS schedule (
    id               BIGSERIAL      PRIMARY KEY,
    name             VARCHAR(128)   NOT NULL,
    cron             VARCHAR(64)    DEFAULT NULL,
    interval_seconds BIGINT         DEFAULT NULL,
    payload_type     VARCHAR(20)    NOT NULL DEFAULT 'workflow_run',
    payload_ref      TEXT           NOT NULL,
    enabled          INT            NOT NULL DEFAULT 1,
    last_run_at      TIMESTAMP      DEFAULT NULL,
    next_run_at      TIMESTAMP      DEFAULT NULL,
    creator_id       VARCHAR(64)    DEFAULT NULL,
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE schedule IS '定时调度表（V2.11.0 R2 T2.1）：cron/固定间隔二选一，绑定工作流运行或 Agent 消息载荷';
COMMENT ON COLUMN schedule.cron IS 'cron 表达式（Spring CronExpression，6 位秒开头）；与 interval_seconds 二选一';
COMMENT ON COLUMN schedule.interval_seconds IS '固定间隔秒数；与 cron 二选一（两字段必须恰好填一个）';
COMMENT ON COLUMN schedule.payload_type IS '载荷类型 - workflow_run:运行工作流/agent_message:Agent 消息（本批次仅预留枚举）';
COMMENT ON COLUMN schedule.payload_ref IS '载荷引用 - workflow_run 时为工作流 id；agent_message 时为 agent+message JSON';
COMMENT ON COLUMN schedule.enabled IS '是否启用 - 1=启用 0=禁用（禁用时 next_run_at 置空）';
COMMENT ON COLUMN schedule.last_run_at IS '最近一次触发时间';
COMMENT ON COLUMN schedule.next_run_at IS '下次触发时间（每次触发后与启动时重算）';
COMMENT ON COLUMN schedule.creator_id IS '创建人（用户名）';

-- 调度主循环扫描：enabled=1 AND next_run_at <= now
CREATE INDEX IF NOT EXISTS idx_schedule_enabled_next ON schedule(enabled, next_run_at);

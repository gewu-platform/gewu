-- V3.0.0 R10/TR2：自主 Bot——主体并入用户体系（sys_user.user_type='bot'），
-- 触发器统一管理（schedule 型复用既有调度触发面），Bot 间/Bot↔会话消息收件箱（TR3）。
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS user_type VARCHAR(16) NOT NULL DEFAULT 'human';
COMMENT ON COLUMN sys_user.user_type IS '主体类型（R10/TR2）：human / bot';

CREATE TABLE IF NOT EXISTS bot_trigger (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL DEFAULT 1,
    bot_id          VARCHAR(64)  NOT NULL,              -- agent_definition.id（config.role='bot'）
    trigger_type    VARCHAR(20)  NOT NULL,              -- schedule / event / manual
    cron            VARCHAR(64),                        -- schedule 型（与 interval 二选一）
    interval_seconds BIGINT,                             -- schedule 型
    event_type      VARCHAR(64),                        -- event 型（R10/TR1：agent.turn_completed 等）
    schedule_id     BIGINT,                             -- schedule 型落到 schedule 表的行 id（复用触发面）
    prompt_template TEXT,                               -- 触发任务文本模板（{event}/{message} 占位）
    enabled         SMALLINT      NOT NULL DEFAULT 1,
    last_run_at     TIMESTAMP,
    create_time     TIMESTAMP     DEFAULT now(),
    update_time     TIMESTAMP     DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_bot_trigger_bot ON bot_trigger(bot_id);
CREATE INDEX IF NOT EXISTS idx_bot_trigger_tenant ON bot_trigger(tenant_id);
COMMENT ON TABLE bot_trigger IS 'Bot 触发器（R10/TR2）：schedule 型复用 ScheduleExecutionService 触发面（R5 租户上下文）；event 型由 AgentEventBus 派发';

CREATE TABLE IF NOT EXISTS agent_message_inbox (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL DEFAULT 1,
    to_agent_id     VARCHAR(64)  NOT NULL,              -- 收件 Agent（bot 或普通 agent）
    from_source     VARCHAR(120) NOT NULL,              -- user:{username} / bot:{botId} / event:{type}
    content         TEXT         NOT NULL,
    session_id      VARCHAR(64),                        -- 关联会话（可选）
    status          VARCHAR(16)  NOT NULL DEFAULT 'unread',  -- unread / consumed
    consumed_run_id VARCHAR(64),
    create_time     TIMESTAMP    DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_inbox_to_status ON agent_message_inbox(to_agent_id, status);
CREATE INDEX IF NOT EXISTS idx_inbox_tenant ON agent_message_inbox(tenant_id);
COMMENT ON TABLE agent_message_inbox IS 'Agent 消息收件箱（R10/TR3）：Bot 间/Bot↔会话互发，消费方为 Bot 执行时注入与 @提及唤起';

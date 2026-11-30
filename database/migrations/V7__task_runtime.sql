-- V2.11.0 R1 T1.1：通用任务运行时表（以 workflow_runtime 为地基抽象，承载子 Agent / 工作流两类运行的留档与状态机）
-- 取舍记录（V2.11.0-PLAN R1）：不引消息队列——进程内线程池 + 表留档够用；同步派发保持默认语义。
-- 状态机：queued → running → completed/failed（终态不可再迁移）；queued/running 可 cancelled（R2 调度器预留）。
-- 注意：本表与 V6 workflow_runtime 的差异——workflow_runtime 记录工作流引擎自身执行轨迹，
-- task_runtime 是跨任务类型的通用受理/认领视图（异步派发 runId 串联生命周期事件与留档）。

CREATE TABLE IF NOT EXISTS task_runtime (
    id                BIGSERIAL       PRIMARY KEY,
    run_id            VARCHAR(64)     NOT NULL,
    task_type         VARCHAR(20)     NOT NULL DEFAULT 'subagent',
    status            VARCHAR(20)     NOT NULL DEFAULT 'queued',
    payload_digest    TEXT            DEFAULT NULL,
    result_digest     TEXT            DEFAULT NULL,
    parent_session_id VARCHAR(64)     DEFAULT NULL,
    worker_agent_id   VARCHAR(64)     DEFAULT NULL,
    started_at        TIMESTAMP       DEFAULT NULL,
    ended_at          TIMESTAMP       DEFAULT NULL,
    duration_ms       BIGINT          DEFAULT NULL,
    error_msg         TEXT            DEFAULT NULL,
    create_time       TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE task_runtime IS '通用任务运行时表（V2.11.0 R1 T1.1）：子 Agent / 工作流运行的受理留档与状态机';
COMMENT ON COLUMN task_runtime.run_id IS '运行标识（UUID）：agent_dispatch async=true 返回给父 Agent 的认领句柄，生命周期事件同 runId 串联';
COMMENT ON COLUMN task_runtime.task_type IS '任务类型 - subagent:子 Agent 派发/workflow:工作流运行（R2 调度器复用）';
COMMENT ON COLUMN task_runtime.status IS '任务状态 - queued:排队中/running:执行中/completed:已完成/failed:已失败/cancelled:已取消';
COMMENT ON COLUMN task_runtime.payload_digest IS '任务载荷摘要（task 截断 2000）';
COMMENT ON COLUMN task_runtime.result_digest IS '结果摘要（子 Agent finalAnswer 截断 2000，completed 时写入）';
COMMENT ON COLUMN task_runtime.parent_session_id IS '发起派发的父会话 ID（树形关联）';
COMMENT ON COLUMN task_runtime.worker_agent_id IS 'worker Agent 标识（task_type=subagent 时非空）';
COMMENT ON COLUMN task_runtime.started_at IS '执行开始时间（queued→running 迁移时写入）';
COMMENT ON COLUMN task_runtime.ended_at IS '终态时间（completed/failed/cancelled 时写入）';
COMMENT ON COLUMN task_runtime.duration_ms IS '执行耗时（毫秒，ended_at - started_at）';
COMMENT ON COLUMN task_runtime.error_msg IS '失败原因（failed 时写入；重启恢复统一标记 server restart）';

-- 认领查询主键（runId 全局唯一）
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_runtime_run_id ON task_runtime(run_id);
-- T1.4 重启恢复扫描：status=running
CREATE INDEX IF NOT EXISTS idx_task_runtime_status ON task_runtime(status);
CREATE INDEX IF NOT EXISTS idx_task_runtime_parent_session ON task_runtime(parent_session_id);

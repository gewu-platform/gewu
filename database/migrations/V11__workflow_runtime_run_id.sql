-- V2.12.0 R2 回归修复：workflow_runtime 挂统一 trace runId（V10 已用于 token_usage / llm_call_log）
-- 只加列 + 索引，不改既有列语义；旧数据 run_id 为 NULL，行为不变。
-- 工作流 SSE / 调度触发以同一个 runId 写 workflow_runtime 与 task_runtime / SSE 事件，
-- TraceService 按该 runId 聚合 workflow_runtime + llm_call_log + token_usage。

ALTER TABLE workflow_runtime ADD COLUMN IF NOT EXISTS run_id VARCHAR(64) DEFAULT NULL;
COMMENT ON COLUMN workflow_runtime.run_id IS '轮次 runId（V2.12.0 R2）：工作流 SSE / 调度触发的统一 trace 标识，与 task_runtime.run_id 同值；可为 NULL（旧数据/兼容 3 参 run）';
CREATE INDEX IF NOT EXISTS idx_workflow_runtime_run_id ON workflow_runtime(run_id);

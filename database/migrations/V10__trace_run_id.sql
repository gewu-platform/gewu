-- V2.12.0 R2 T2.1：统一 trace runId 贯穿——token_usage / llm_call_log 加 run_id 列 + 索引
-- 设计约束（复核修正）：只加列，不改两表既有列语义；
-- 轮次 runId（chatStream 每条 assistant 回答生成 UUID）写入本列；
-- 子代理派发沿用自身 runId 落库（子 span），父子关系经生命周期事件/会话父子链透传，无新表。
-- 旧数据 run_id 为 NULL，行为不变。

ALTER TABLE token_usage ADD COLUMN IF NOT EXISTS run_id VARCHAR(64) DEFAULT NULL;
COMMENT ON COLUMN token_usage.run_id IS '轮次 runId（V2.12.0 R2）：贯穿该轮检索/工具/生成的统一 trace 标识，可为 NULL（旧数据/无来源链路）';
CREATE INDEX IF NOT EXISTS idx_token_usage_run_id ON token_usage(run_id);

ALTER TABLE llm_call_log ADD COLUMN IF NOT EXISTS run_id VARCHAR(64) DEFAULT NULL;
COMMENT ON COLUMN llm_call_log.run_id IS '轮次 runId（V2.12.0 R2）：主对话轮为 turnRunId，子代理为自身派发 runId（子 span），可为 NULL';
CREATE INDEX IF NOT EXISTS idx_llm_call_log_run_id ON llm_call_log(run_id);

-- V2.12.1 T1：task_runtime 幂等键（调度触发去重）。
-- 只加列 + 唯一部分索引，不改既有列语义；旧数据 idempotency_key 为 NULL，
-- NULL 不参与唯一索引，幂等键 NULL 的行为与既有调用零改变。
-- 键约定（V2.12.1 T2）：调度触发确定性键 = schedule:{调度 id}:{scheduledTick 毫秒}
-- （scheduledTick 取本轮 next_run_at 时间戳）；失败重试加 :attempt-N 后缀（T4）。
ALTER TABLE task_runtime ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128) DEFAULT NULL;
COMMENT ON COLUMN task_runtime.idempotency_key IS '幂等键（V2.12.1 T1）：调度触发确定性键 schedule:{id}:{tick毫秒}，重试加 :attempt-N 后缀；NULL=无幂等保护（既有行为零改变）';

-- 唯一部分索引：仅对非 NULL 幂等键去重（PostgreSQL 部分索引特性，NULL 行互不冲突）
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_runtime_idempotency ON task_runtime(idempotency_key) WHERE idempotency_key IS NOT NULL;

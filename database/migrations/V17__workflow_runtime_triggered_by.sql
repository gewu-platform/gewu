-- V17: workflow_runtime 增加触发用户列（P0/mid-06 权限修复）
-- 背景：/api/workflow/runs 历史查询原先未按用户过滤，任意登录用户可读全部运行的输入/输出
-- 语义：triggered_by 为 NULL 的历史行仅 ADMIN 可见（与 ensureAccessible 的 NULL 归属语义一致）

ALTER TABLE workflow_runtime ADD COLUMN IF NOT EXISTS triggered_by BIGINT DEFAULT NULL;
COMMENT ON COLUMN workflow_runtime.triggered_by IS '触发用户 ID（P0/mid-06：NULL=历史遗留，仅 ADMIN 可见）';
CREATE INDEX IF NOT EXISTS idx_workflow_runtime_triggered_by ON workflow_runtime (triggered_by);

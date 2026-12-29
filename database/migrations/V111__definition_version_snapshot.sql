-- V3.0.0 R3.5+R8：定义版本快照（工作流定义 + Agent 定义合并统一表）
-- 快照时机：更新前自动存前一版；回滚 = 目标快照写回主表（本身也产生一次快照留痕）
CREATE TABLE IF NOT EXISTS definition_version_snapshot (
    id            BIGSERIAL PRIMARY KEY,
    resource_type VARCHAR(20) NOT NULL,       -- workflow / agent
    resource_id   VARCHAR(128) NOT NULL,
    version_no    INTEGER NOT NULL,           -- 快照对应的主表 version（被覆盖前的版本号）
    snapshot_json TEXT NOT NULL,              -- 完整定义 JSON（工作流=graph_json；Agent=定义全字段 JSON）
    operator      VARCHAR(64),                -- 触发保存的操作者
    note          VARCHAR(255),
    create_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_def_snap_resource ON definition_version_snapshot(resource_type, resource_id, version_no DESC);
COMMENT ON TABLE definition_version_snapshot IS '定义版本快照（V3.0.0 R3.5+R8）：工作流/Agent 定义更新前留档；回滚写回主表并再次快照留痕；审计可追溯操作者';

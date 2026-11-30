-- V2.9.0 R2 T2.4：工作流运行时留档双表（借鉴 ruoyi WorkflowRuntime/RuntimeNode 模式）
-- workflow_runtime：每次执行一行（整体状态 + 输入/输出快照）
-- workflow_runtime_node：逐节点一行（输入/输出/状态/耗时），支撑可观测与断点恢复（后续版本）
-- 注意：工作流「定义」当前以 JSON 文件存放（database/workflows/），不入库；产品化画布待 spike 结论后另立迁移。

CREATE TABLE IF NOT EXISTS workflow_runtime (
    id            BIGSERIAL       PRIMARY KEY,
    workflow_id   VARCHAR(128)    NOT NULL,
    status        VARCHAR(20)     NOT NULL DEFAULT 'running',
    input_json    TEXT            DEFAULT NULL,
    output_json   TEXT            DEFAULT NULL,
    error_msg     TEXT            DEFAULT NULL,
    start_time    TIMESTAMP       DEFAULT NULL,
    end_time      TIMESTAMP       DEFAULT NULL,
    duration_ms   BIGINT          DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE workflow_runtime IS '工作流运行时留档表（V2.9.0 R2）：每次执行一行';
COMMENT ON COLUMN workflow_runtime.workflow_id IS '工作流定义 ID（database/workflows/{id}.json）';
COMMENT ON COLUMN workflow_runtime.status IS '执行状态 - running/success/failed';
COMMENT ON COLUMN workflow_runtime.input_json IS '运行输入 JSON';
COMMENT ON COLUMN workflow_runtime.output_json IS '最终输出 JSON（end 前最后一个产出节点结果）';
COMMENT ON COLUMN workflow_runtime.error_msg IS '失败原因（success 时为 NULL）';
COMMENT ON COLUMN workflow_runtime.duration_ms IS '总耗时（毫秒）';

CREATE TABLE IF NOT EXISTS workflow_runtime_node (
    id            BIGSERIAL       PRIMARY KEY,
    runtime_id    BIGINT          NOT NULL,
    node_id       VARCHAR(128)    NOT NULL,
    node_type     VARCHAR(32)     NOT NULL,
    status        VARCHAR(20)     NOT NULL DEFAULT 'success',
    input_json    TEXT            DEFAULT NULL,
    output_json   TEXT            DEFAULT NULL,
    error_msg     TEXT            DEFAULT NULL,
    start_time    TIMESTAMP       DEFAULT NULL,
    end_time      TIMESTAMP       DEFAULT NULL,
    duration_ms   BIGINT          DEFAULT NULL
);
COMMENT ON TABLE workflow_runtime_node IS '工作流运行时逐节点留档表（V2.9.0 R2）：每节点一行';
COMMENT ON COLUMN workflow_runtime_node.runtime_id IS '关联 workflow_runtime.id';
COMMENT ON COLUMN workflow_runtime_node.node_id IS '节点 ID（定义内唯一）';
COMMENT ON COLUMN workflow_runtime_node.node_type IS '节点类型 - start/llm/knowledgeRetrieval/end';
COMMENT ON COLUMN workflow_runtime_node.status IS '节点状态 - success/failed';
COMMENT ON COLUMN workflow_runtime_node.input_json IS '节点输入快照 JSON';
COMMENT ON COLUMN workflow_runtime_node.output_json IS '节点输出快照 JSON（截断 2000）';

CREATE INDEX IF NOT EXISTS idx_wfr_workflow ON workflow_runtime(workflow_id);
CREATE INDEX IF NOT EXISTS idx_wfrn_runtime ON workflow_runtime_node(runtime_id);

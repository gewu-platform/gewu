-- V2.11.0 R4 T4.1：长期记忆条目表（跨会话记忆，用户/Agent 维度）
-- category: fact|preference|decision；source: auto|manual（auto 为会话结束 LLM 抽取，本批次仅预留枚举）
-- embedding: pgvector vector(2048)，与 document_chunk 同维度；可为 NULL（pending/failed 中间态）
-- embedding_status: pending|done|failed；条目新增/修改/删除后由轻量线程池异步重算，失败不阻断主流程
-- 与并行 R1 批次的迁移编号错开：V7 留给 R1（task_runtime），本批次固定使用 V8。

CREATE TABLE IF NOT EXISTS memory_entry (
    id               BIGSERIAL      PRIMARY KEY,
    user_id          BIGINT         NOT NULL,
    agent_id         VARCHAR(128)   DEFAULT NULL,
    content          TEXT           NOT NULL,
    category         VARCHAR(20)    NOT NULL DEFAULT 'fact',
    source           VARCHAR(20)    NOT NULL DEFAULT 'manual',
    session_id       VARCHAR(64)    DEFAULT NULL,
    embedding        vector(2048)   DEFAULT NULL,
    embedding_status VARCHAR(20)    NOT NULL DEFAULT 'pending',
    enabled          INT            NOT NULL DEFAULT 1,
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE memory_entry IS '长期记忆条目表（V2.11.0 R4）：事实/偏好/决策，用户维度跨会话注入';
COMMENT ON COLUMN memory_entry.category IS '记忆类别 - fact|preference|decision';
COMMENT ON COLUMN memory_entry.source IS '来源 - manual|auto（auto=会话结束 LLM 抽取，本批次预留）';
COMMENT ON COLUMN memory_entry.session_id IS '来源会话 ID（auto 沉淀时记录，manual 可空）';
COMMENT ON COLUMN memory_entry.embedding IS 'pgvector 余弦检索向量；NULL 表示尚未生成或生成失败';
COMMENT ON COLUMN memory_entry.embedding_status IS '向量状态 - pending|done|failed';
COMMENT ON COLUMN memory_entry.enabled IS '是否参与检索与注入 - 1=启用 0=禁用';

CREATE INDEX IF NOT EXISTS idx_memory_entry_user ON memory_entry(user_id);
CREATE INDEX IF NOT EXISTS idx_memory_entry_user_enabled ON memory_entry(user_id, enabled);
-- 向量索引暂不建：条目量级小（千级以下）走精确扫描；量大后再按 pgvector HNSW 另立迁移。

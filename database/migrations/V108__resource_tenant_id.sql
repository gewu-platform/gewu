-- V3.0.0 R3 T3.1：资源挂租户——核心资源表增 tenant_id（存量回填默认租户 1）
-- 范围（PLAN T3.1）：Agent 定义 / 知识库文档与库 / chunk / 工作流定义 / 记忆条目 / 调度计划 / llm_provider 凭据 / 会话
ALTER TABLE agent_definition ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_agent_definition_tenant ON agent_definition(tenant_id);
ALTER TABLE knowledge_document ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_knowledge_document_tenant ON knowledge_document(tenant_id);
ALTER TABLE knowledge_library ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_knowledge_library_tenant ON knowledge_library(tenant_id);
ALTER TABLE document_chunk ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_document_chunk_tenant ON document_chunk(tenant_id);
ALTER TABLE workflow_definition ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_workflow_definition_tenant ON workflow_definition(tenant_id);
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_memory_entry_tenant ON memory_entry(tenant_id);
ALTER TABLE schedule ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_schedule_tenant ON schedule(tenant_id);
ALTER TABLE llm_provider ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_llm_provider_tenant ON llm_provider(tenant_id);
ALTER TABLE chat_session ADD COLUMN IF NOT EXISTS tenant_id BIGINT NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_chat_session_tenant ON chat_session(tenant_id);
-- 向量表 document_chunk_vector 经 chunk join 归属（检索 SQL 侧 T3.3 带 tenant 条件，不冗余存列）

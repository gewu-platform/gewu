-- V3.0.0 R3.6：知识库库级 ACL——创建人可见 + 显式共享
-- visibility: all(租户内全可见，默认=现状语义)/creator(仅创建人)/shared(创建人+显式共享用户)
ALTER TABLE knowledge_library ADD COLUMN IF NOT EXISTS visibility VARCHAR(20) NOT NULL DEFAULT 'all';

-- 显式共享授权表（库 → 用户）
CREATE TABLE IF NOT EXISTS knowledge_library_share (
    id           BIGSERIAL PRIMARY KEY,
    library_id   TEXT NOT NULL REFERENCES knowledge_library(id) ON DELETE CASCADE,
    user_id      BIGINT NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    granted_by   VARCHAR(50),
    create_time  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_kb_share UNIQUE (library_id, user_id)
);
COMMENT ON TABLE knowledge_library_share IS '库级 ACL 显式共享（V3.0.0 R3.6）：creator/all 语义之外的定向授权；范围红线仅 knowledge 链路';

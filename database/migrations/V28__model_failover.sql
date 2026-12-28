-- V2.24.0 R4/R5：模型回退链 + 会话模型 pin
-- fallback_names：有序回退模型 name 列表（jsonb 数组，chat 行用）
-- pinned_model：用户手选模型 pin（NULL=跟随默认 fallback 链）
ALTER TABLE llm_provider ADD COLUMN IF NOT EXISTS fallback_names jsonb;
ALTER TABLE chat_session ADD COLUMN IF NOT EXISTS pinned_model varchar(100);

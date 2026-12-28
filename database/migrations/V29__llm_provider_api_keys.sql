-- V2.24.0-R：auth 多 key 结构预留（轮换逻辑 V3.0.0 候选，对齐 openclaw auth-profile rotation）
-- api_keys: jsonb 数组 [{label, keyEnc, status}]；api_key_enc 仍是生效主 key（读取路径零改动）
-- 写入暂不开放（SaveRequest 不接字段），纯结构预留避免 enterprise 再迁移
ALTER TABLE llm_provider ADD COLUMN IF NOT EXISTS api_keys jsonb;

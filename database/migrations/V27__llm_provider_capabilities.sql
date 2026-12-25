-- V2.24.0 T1.1/T1.2：模型能力声明库表化
-- capabilities：jsonb 数组（text/image/audio/video/tool_call/reasoning），vision 校验读此列
-- mode 脏值清理：分类职责在 provider_type，mode 运行时不再读（历史 multimodal 残留清空）
ALTER TABLE llm_provider ADD COLUMN IF NOT EXISTS capabilities jsonb DEFAULT '["text"]'::jsonb;
UPDATE llm_provider SET capabilities = '["text"]'::jsonb WHERE capabilities IS NULL;
UPDATE llm_provider SET mode = NULL WHERE mode IS NOT NULL;

-- V3.0.0 R1 T1.0：llm_model 拆表（设计稿 docs/plan/llm-model-split-design.md）
-- enterprise 分支起跳 V101；与 develop 编号空间（V1~V29）永久隔离
-- llm_provider 瘦身为供应商凭据；模型维度拆 llm_model（1:N）

CREATE TABLE IF NOT EXISTS llm_model (
    id              BIGSERIAL PRIMARY KEY,
    provider_id     BIGINT NOT NULL REFERENCES llm_provider(id) ON DELETE CASCADE,
    model_ref       VARCHAR(255) NOT NULL,           -- 供应商侧模型 id（ep-xxx / glm-5.3-flash）
    display_name    VARCHAR(255),
    alias           VARCHAR(100),                    -- 唯一别名（可空）
    mode            VARCHAR(20)  NOT NULL DEFAULT 'chat',   -- chat/embedding/rerank
    capabilities    JSONB NOT NULL DEFAULT '["text"]'::jsonb,
    context_window  INTEGER,
    max_output      INTEGER,
    params_b        NUMERIC(10,2),                   -- 参数量（B）
    pricing         JSONB,                           -- 当前生效快照 {input,output,cached_input} 元/1M tokens
    status          VARCHAR(20) NOT NULL DEFAULT 'active',  -- active/deprecated/disabled
    source          VARCHAR(20) NOT NULL DEFAULT 'manual',  -- manual/catalog/api_discover/scan
    health          JSONB,                           -- {last_ok_at,last_fail_at,consecutive_fails}
    fallback_model_ids JSONB,                        -- 有序回退 llm_model.id 数组
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_llm_model_alias UNIQUE (alias),
    CONSTRAINT uk_llm_model_provider_ref UNIQUE (provider_id, model_ref)
);
CREATE INDEX IF NOT EXISTS idx_llm_model_provider ON llm_model(provider_id);
CREATE INDEX IF NOT EXISTS idx_llm_model_mode ON llm_model(mode);
COMMENT ON TABLE llm_model IS '模型条目（V3.0.0 R1 T1.0）：从 llm_provider 拆出，1:N；定价/能力/健康度模型维度管理';

-- 存量数据：llm_provider 每行拆 1 条 model（model_name→model_ref）
INSERT INTO llm_model (provider_id, model_ref, display_name, mode, capabilities, fallback_model_ids, source)
SELECT id, model_name, name, provider_type,
       COALESCE(capabilities, '["text"]'::jsonb),
       NULL, -- fallback_names jsonb 存的是 name 字符串，模型 id 映射在切换期由服务层处理
       'manual'
FROM llm_provider
WHERE model_name IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM llm_model m WHERE m.provider_id = llm_provider.id AND m.model_ref = llm_provider.model_name);

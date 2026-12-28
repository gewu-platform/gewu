-- V3.0.0 R1 T1.0（续）：兼容视图——迁移过渡期消费方零改动
-- 视图行 = provider(瘦身后) JOIN model(主模型)，老字段名对齐 llm_provider 原结构
CREATE OR REPLACE VIEW v_llm_provider_model AS
SELECT
    p.id                    AS id,
    p.name                  AS name,
    p.provider_type         AS provider_type,
    p.vendor                AS vendor,
    p.base_url              AS base_url,
    p.api_key_enc           AS api_key_enc,
    p.api_keys              AS api_keys,
    m.model_ref             AS model_name,
    m.id                    AS model_id,
    m.capabilities          AS capabilities,
    m.fallback_model_ids    AS fallback_names,
    m.mode                  AS mode,
    p.dimension             AS dimension,
    p.temperature           AS temperature,
    p.max_tokens            AS max_tokens,
    p.description           AS description,
    p.is_active             AS is_active,
    p.create_time           AS create_time,
    p.update_time           AS update_time
FROM llm_provider p
LEFT JOIN llm_model m ON m.provider_id = p.id
WHERE m.status = 'active' OR m.id IS NULL;
COMMENT ON VIEW v_llm_provider_model IS '兼容视图（V3.0.0 R1 T1.0）：provider×主模型扁平结构，迁移过渡期消费方零改动；enterprise 内消费方逐模块切换 llm_model 后删除';

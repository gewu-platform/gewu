-- V3.0.0 R1 T1.1：model_pricing 定价表（元/1M tokens，调价历史留档审计）
CREATE TABLE IF NOT EXISTS model_pricing (
    id              BIGSERIAL PRIMARY KEY,
    model_id        BIGINT REFERENCES llm_model(id) ON DELETE CASCADE,
    model_ref       VARCHAR(255) NOT NULL,           -- 冗余存 ref（端点 ID 换模型时的前缀匹配兜底，对齐 PLAN 复核补充）
    input_price     NUMERIC(12,6) NOT NULL,          -- 元/1M tokens
    output_price    NUMERIC(12,6) NOT NULL,
    cached_input_price NUMERIC(12,6),                -- 缓存折扣价（可空=按输入价，PLAN 候选）
    effective_from  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    note            VARCHAR(255),                    -- 调价说明（入审计）
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_model_pricing_model ON model_pricing(model_id, effective_from DESC);
COMMENT ON TABLE model_pricing IS '模型定价历史（V3.0.0 R1 T1.1）：调价留档按当时价审计；生效价=effective_from<=now 的最新行，llm_model.pricing 为读快照';

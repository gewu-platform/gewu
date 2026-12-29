-- V3.0.0 R1 T1.2：租户余额与计费流水
-- 单租户起步（一人一租户语义），tenant_id 首版恒 = 默认租户（enterprise R2 落地后多租户展开）

CREATE TABLE IF NOT EXISTS tenant_balance (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     BIGINT NOT NULL UNIQUE,          -- 租户（首版默认租户 id=1）
    balance       NUMERIC(14,4) NOT NULL DEFAULT 0, -- 余额（元）；预检 <=0 拒绝
    total_charged NUMERIC(14,4) NOT NULL DEFAULT 0, -- 累计充值
    total_spent   NUMERIC(14,4) NOT NULL DEFAULT 0, -- 累计消费
    update_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE tenant_balance IS '租户余额（V3.0.0 R1 T1.2）：余额+累计两列对账；扣减走条件 UPDATE 防并发负余额';

CREATE TABLE IF NOT EXISTS billing_record (
    id            BIGSERIAL PRIMARY KEY,
    usage_id      BIGINT UNIQUE,                    -- token_usage.id（幂等去重：防双重记账；充值/调整行为 null）          -- token_usage.id（幂等去重：防双重记账）
    tenant_id     BIGINT NOT NULL,
    run_id        VARCHAR(64),                     -- 轮次 runId（V2.12.0 R2）
    model_ref     VARCHAR(255),                    -- 模型 ref（对账）
    input_tokens  INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    cost          NUMERIC(14,6) NOT NULL,          -- 本次扣减（元，输入/输出分价）
    kind          VARCHAR(20) NOT NULL,            -- charge(消费)/recharge(充值)/adjust(调整)
    note          VARCHAR(255),
    create_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_billing_tenant ON billing_record(tenant_id, create_time DESC);
COMMENT ON TABLE billing_record IS '计费流水（V3.0.0 R1 T1.2）：usage_id 唯一幂等去重（防 token_usage.cost 与计费链路双重记账）；充值/消费全程可审计';

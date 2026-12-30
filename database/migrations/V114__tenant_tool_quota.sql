-- V3.0.0 R5/T5.4.1：租户级工具/沙箱配额（按租户 × 工具风险级限并发/每分钟频次/日额）
-- T5.4.2：pool_code 预留（远程沙箱节点概念字段，本版不实现远程 runner）
CREATE TABLE IF NOT EXISTS tenant_tool_quota (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL,
    risk_level      VARCHAR(20)  NOT NULL,            -- EXTERNAL / DANGEROUS（受限两级）
    max_concurrent  INT          NOT NULL DEFAULT 4,  -- 并发上限
    max_per_minute  INT          NOT NULL DEFAULT 20, -- 每分钟频次
    max_daily       INT          NOT NULL DEFAULT 500,-- 日额
    pool_code       VARCHAR(64),                      -- 预留：资源池（远程 runner，R6 后评估）
    enabled         SMALLINT     NOT NULL DEFAULT 1,  -- 0 = 该租户该级不限（旁路）
    create_time     TIMESTAMP    NOT NULL DEFAULT now(),
    update_time     TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uk_tenant_tool_quota UNIQUE (tenant_id, risk_level)
);
CREATE INDEX IF NOT EXISTS idx_tenant_tool_quota_tenant ON tenant_tool_quota(tenant_id);

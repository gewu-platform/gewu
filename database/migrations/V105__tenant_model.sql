-- V3.0.0 R2 T2.1：租户实体（一人一租户起步）+ sys_user.tenant_id
-- 默认租户 id=1（与 R1 TenantBillingService.DEFAULT_TENANT_ID 对齐）；存量用户全部归入默认租户

CREATE TABLE IF NOT EXISTS tenant (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,           -- 租户名（默认租户=「默认租户」）
    status      VARCHAR(20) NOT NULL DEFAULT 'active',   -- active/disabled
    plan        VARCHAR(20) NOT NULL DEFAULT 'standard', -- 套餐（预留：企业/标准）
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO tenant (id, name) VALUES (1, '默认租户') ON CONFLICT (id) DO NOTHING;
SELECT setval('tenant_id_seq', 1, true);

ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS tenant_id BIGINT REFERENCES tenant(id);
UPDATE sys_user SET tenant_id = 1 WHERE tenant_id IS NULL;
ALTER TABLE sys_user ALTER COLUMN tenant_id SET NOT NULL;
CREATE INDEX IF NOT EXISTS idx_sys_user_tenant ON sys_user(tenant_id);
COMMENT ON TABLE tenant IS '租户（V3.0.0 R2 T2.1）：一人一租户起步；R2.5 默认凭据强制改密随用户体系落地';

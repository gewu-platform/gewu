-- V3.0.0 R3 修复：sys_user.tenant_id 默认值（V105 设 NOT NULL 无默认，注册流程未带此列 → 违约）
-- 一人一租户起步：新注册用户默认归入默认租户 1（多租户邀请建号在 R4 管理面展开）
ALTER TABLE sys_user ALTER COLUMN tenant_id SET DEFAULT 1;

-- V3.0.0 R4 T4.3：审计日志按租户过滤
-- 兜底回填：以 actor（用户名）匹配 sys_user.tenant_id；未匹配的保持 NULL（平台级/匿名操作，按租户过滤时不含）
ALTER TABLE audit_log ADD COLUMN IF NOT EXISTS tenant_id BIGINT;
UPDATE audit_log SET tenant_id = (SELECT u.tenant_id FROM sys_user u WHERE u.username = audit_log.actor LIMIT 1)
WHERE tenant_id IS NULL;
CREATE INDEX IF NOT EXISTS idx_audit_log_tenant ON audit_log(tenant_id, id DESC);
COMMENT ON COLUMN audit_log.tenant_id IS 'V3.0.0 R4 T4.3：操作者归属租户（写入时取 TenantContext，缺失按 actor 查库兜底）';

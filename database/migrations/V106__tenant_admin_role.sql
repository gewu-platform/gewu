-- V3.0.0 R2 T2.2：角色分层——平台 ADMIN > 租户管理员(TENANT_ADMIN) > 成员(USER)
INSERT INTO sys_role (code, name) VALUES ('TENANT_ADMIN', '租户管理员') ON CONFLICT DO NOTHING;

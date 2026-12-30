-- V3.0.0 R4.5 治理面补全：成员管理 / 角色与权限配置（标准企业级后台标配模块）
-- 1) 角色租户归属：NULL = 平台内置共享角色（ADMIN/TENANT_ADMIN/USER 不受租户过滤）
ALTER TABLE sys_role ADD COLUMN IF NOT EXISTS tenant_id BIGINT;
COMMENT ON COLUMN sys_role.tenant_id IS '归属租户（R4.5）：NULL=平台内置共享角色；自定义角色为创建租户';

-- 2) 新权限点
INSERT INTO sys_permission (code, name, url_pattern, description) VALUES
  ('tenant:members:manage', '租户成员管理', '/api/user/members/**', '本租户成员管理（列表/创建/停用/重置密码/分配角色）'),
  ('tenant:role:manage',    '租户角色管理', '/api/roles/**',      '自定义角色与权限点配置（本租户；平台内置角色只读）')
ON CONFLICT (code) DO NOTHING;

-- 3) 授予 TENANT_ADMIN / ADMIN（保持 ADMIN=全量语义）
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code IN ('TENANT_ADMIN', 'ADMIN') AND p.code IN ('tenant:members:manage', 'tenant:role:manage')
ON CONFLICT DO NOTHING;

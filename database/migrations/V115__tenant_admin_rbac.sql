-- V3.0.0 角色归属划分（多租户 RBAC 分层）：平台 ADMIN > 租户管理员 TENANT_ADMIN > 成员 USER
-- 语义：现有 8 个权限点为平台级（ADMIN 全量）；租户管理员需要本租户管理面——
-- 新增 4 个租户级权限点，并把租户内可管的 6 个既有权限点授予 TENANT_ADMIN。

-- 1) 新增租户级权限点
INSERT INTO sys_permission (code, name, url_pattern, description) VALUES
  ('agent:grants:manage',   'Agent 授权审批', '/api/agent/grants/**',        '受限 Agent 申请的审批/回收（租户管理员语义，仅本租户授权行）'),
  ('tenant:billing:manage', '租户计费管理',   '/api/billing/**',             '本租户计费视图（流水/统计/定价告警）；充值仍为平台 settings:manage'),
  ('tenant:audit:view',     '租户审计查看',   '/api/settings/audit-logs',    '本租户审计日志查看（后端强制 tenantId=本租户，传入参数被覆盖）'),
  ('tenant:model:manage',   '租户模型管理',   '/api/settings/llm-*',         '本租户 LLM 供应商/模型/目录配置（llm_provider 为租户行，拦截器隔离）')
ON CONFLICT (code) DO NOTHING;

-- 2) TENANT_ADMIN 授予本租户管理面权限点（租户资源表均已在拦截白名单，天然租户隔离）
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'TENANT_ADMIN' AND p.code IN (
  'agent:definitions:manage',   -- Agent 定义管理（本租户）
  'workflow:definitions:manage',-- 工作流定义管理（本租户）
  'schedules:manage',           -- 定时调度管理（本租户）
  'knowledge:ops',              -- 知识库运营（重建索引/重嵌入，本租户）
  'agent:approval:manage',      -- 工具审批管理（本租户 Agent）
  'agent:grants:manage',        -- Agent 授权审批（本租户）
  'tenant:billing:manage',      -- 本租户计费视图
  'tenant:audit:view',          -- 本租户审计
  'tenant:model:manage'         -- 本租户模型/供应商配置
) ON CONFLICT DO NOTHING;

-- 3) ADMIN 角色补授新增权限点（保持 ADMIN=全量语义；名单制 admin 已全量，此处对齐 DB 角色）
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'ADMIN' AND p.code IN (
  'agent:grants:manage', 'tenant:billing:manage', 'tenant:audit:view', 'tenant:model:manage'
) ON CONFLICT DO NOTHING;

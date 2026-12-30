-- V3.0.0 R4.7 角色分级补全：超级管理员 / 租户管理员 / 租户 / 普通成员
-- 「租户」角色 = 租户内运营者：管理租户资产（Agent/知识库/模型配置/Prompt 模板/工作流/调度/授权）+ 成员管理
--   + 角色权限配置（服务层强制「仅可配置自有权限的菜单模块」——不越权授予）；
--   不含：模块开通配置（tenant:module:manage，租户管理员专属）与租户审计（tenant:audit:view）。
INSERT INTO sys_role (code, name) VALUES ('TENANT', '租户') ON CONFLICT DO NOTHING;

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code = 'TENANT' AND p.code IN (
  'agent:definitions:manage',    -- Agent 管理（资产）
  'agent:approval:manage',       -- 工具审批（资产运行面）
  'agent:grants:manage',         -- Agent 授权（资产授权）
  'knowledge:ops',               -- 知识库运营（资产）
  'tenant:model:manage',         -- 模型配置（资产）
  'workflow:definitions:manage', -- 工作流定义（资产）
  'schedules:manage',            -- 定时调度（资产）
  'tenant:billing:manage',       -- 本租户计费视图（资产消耗）
  'tenant:members:manage',       -- 成员管理
  'tenant:role:manage'           -- 角色权限配置（仅自有权限，服务层强制）
) ON CONFLICT DO NOTHING;

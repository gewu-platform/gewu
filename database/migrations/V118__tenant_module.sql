-- V3.0.0 R4.6 租户级模块开通（Module Entitlement）——菜单模块的租户归属分配
-- 模型：模块目录（sys_module，含平台专属标记与默认开通集）+ 租户开通表（tenant_module）。
-- 生效：登录/Me 授权时 有效权限点 = 用户权限点 ∩ 已开通模块聚合权限点（ROLE_ADMIN 旁路）。
--       模块关闭 => 菜单消失 + 对应管理 API 被 @PreAuthorize 拦截，前后端同源。

CREATE TABLE IF NOT EXISTS sys_module (
    id              BIGSERIAL PRIMARY KEY,
    code            VARCHAR(64)  NOT NULL,           -- 模块标识（前端导航键）
    name            VARCHAR(100) NOT NULL,
    platform_only   SMALLINT     NOT NULL DEFAULT 0, -- 1=平台专属（租户不可自行开通）
    default_enabled SMALLINT     NOT NULL DEFAULT 1, -- 租户创建默认开通
    permission_codes TEXT        NOT NULL DEFAULT '',-- 模块聚合的权限点 code（逗号分隔；空=纯前端导航模块）
    sort            INT          NOT NULL DEFAULT 0,
    create_time     TIMESTAMP    DEFAULT now(),
    CONSTRAINT uk_module_code UNIQUE (code)
);
COMMENT ON TABLE sys_module IS '模块目录（R4.6）：菜单模块注册表，租户开通与菜单可见性的数据源';

CREATE TABLE IF NOT EXISTS tenant_module (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL,
    module_code VARCHAR(64) NOT NULL,
    enabled     SMALLINT    NOT NULL DEFAULT 1,
    create_time TIMESTAMP   DEFAULT now(),
    CONSTRAINT uk_tenant_module UNIQUE (tenant_id, module_code)
);
CREATE INDEX IF NOT EXISTS idx_tenant_module_tenant ON tenant_module(tenant_id);
COMMENT ON TABLE tenant_module IS '租户模块开通表（R4.6）：租户管理员开通目录内非平台专属模块；平台管理员可管任意租户';

-- 模块目录种子
INSERT INTO sys_module (code, name, platform_only, default_enabled, permission_codes, sort) VALUES
  ('chat',       'AI 对话',     0, 1, '',                                        0),
  ('knowledge',  '知识库',     0, 1, 'knowledge:ops',                           1),
  ('prompt',     'Prompt 模板', 0, 1, '',                                        2),
  ('monitor',    '监控',       0, 1, '',                                        3),
  ('agent',      'Agent 编排',  0, 1, 'agent:definitions:manage,agent:approval:manage,agent:grants:manage', 4),
  ('models',     '模型配置',   0, 1, 'tenant:model:manage',                     5),
  ('workflow',   '工作流',     0, 1, 'workflow:definitions:manage',             6),
  ('schedules',  '定时调度',   0, 1, 'schedules:manage',                        7),
  ('bot',        '自主 Bot',   0, 1, '',                                        8),
  ('enterprise', '企业化管理', 0, 1, 'tenant:billing:manage,tenant:members:manage,tenant:role:manage,tenant:audit:view,tenant:module:manage', 9),
  ('tenants',    '租户管理',   1, 0, 'settings:manage',                        10),
  ('trace',      '链路回放',   1, 0, 'trace:view',                             11),
  ('evals',      '评测',       1, 0, 'evals:manage',                           12),
  ('platform-settings', '平台设置', 1, 0, 'settings:manage',                13)
ON CONFLICT (code) DO NOTHING;

-- 存量租户回填默认开通集（升级路径：现有租户不丢菜单）
INSERT INTO tenant_module (tenant_id, module_code, enabled)
SELECT t.id, m.code, 1 FROM tenant t, sys_module m
WHERE m.default_enabled = 1
ON CONFLICT DO NOTHING;

-- 新权限点：模块开通管理
INSERT INTO sys_permission (code, name, url_pattern, description) VALUES
  ('tenant:module:manage', '租户模块开通', '/api/tenant-modules/**', '本租户菜单模块的开通/关闭（平台专属模块除外）')
ON CONFLICT (code) DO NOTHING;

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r, sys_permission p
WHERE r.code IN ('TENANT_ADMIN', 'ADMIN') AND p.code = 'tenant:module:manage'
ON CONFLICT DO NOTHING;

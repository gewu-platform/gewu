-- V2.22.0 R-B（前置 B，arch-01 第二步提前）：权限点注册表 + 角色-权限点分配表
-- 设计取舍：
--   1. 权限点为「动词:资源」扁平 key（如 settings:manage），@PreAuthorize("hasAuthority('key')") 消费；
--      sys_permission 为注册真相源（url_pattern 仅说明性，不做运行时路由匹配——URL 前缀仍由 SecurityConfig 兜底）
--   2. 角色-权限点分配表承接 V18 角色表地基；ADMIN 角色授全部权限点，保证「行为零变化」（现有 ROLE_ADMIN 用户全部可过）
--   3. 服务端启动自检：@PreAuthorize 注解里的 key 必须已注册（缺失 fail-fast 防拼写漂移）
--   4. 这是 V3.0.0 多租户角色分层（R2.2）与本版 R9 授权治理的地基

CREATE TABLE IF NOT EXISTS sys_permission (
    id          BIGSERIAL       PRIMARY KEY,
    code        VARCHAR(64)     NOT NULL,
    name        VARCHAR(100)    NOT NULL,
    url_pattern VARCHAR(200)    DEFAULT NULL,
    description VARCHAR(200)    DEFAULT NULL,
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_permission_code UNIQUE (code)
);
COMMENT ON TABLE sys_permission IS '权限点注册表（V2.22.0 R-B）：code 为 @PreAuthorize hasAuthority 消费的 key';
COMMENT ON COLUMN sys_permission.code IS '权限点 key（动词:资源扁平命名，如 settings:manage）';
COMMENT ON COLUMN sys_permission.url_pattern IS '说明性 URL 模式（如 /api/settings/**；不做运行时匹配，SecurityConfig 兜底）';

CREATE TABLE IF NOT EXISTS sys_role_permission (
    id            BIGSERIAL     PRIMARY KEY,
    role_id       BIGINT        NOT NULL REFERENCES sys_role(id) ON DELETE CASCADE,
    permission_id BIGINT        NOT NULL REFERENCES sys_permission(id) ON DELETE CASCADE,
    create_time   TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_permission UNIQUE (role_id, permission_id)
);
COMMENT ON TABLE sys_role_permission IS '角色-权限点分配表（V2.22.0 R-B）：V18 角色表地基之上补齐';

CREATE INDEX IF NOT EXISTS idx_role_perm_role ON sys_role_permission (role_id);

INSERT INTO sys_permission (code, name, url_pattern, description) VALUES
    ('settings:manage', '系统设置管理', '/api/settings/**', '模型供应商/设置中心/工具风险/技能库/插件/审计查询等管理面'),
    ('agent:definitions:manage', 'Agent 定义管理', '/api/agent/definitions/**', 'Agent 定义 CRUD 与热重载'),
    ('agent:approval:manage', '工具审批管理', '/api/agent/approval/**', '审批待办查看与批准/拒绝'),
    ('knowledge:ops', '知识库运维', '/api/knowledge/reindex-tokens, /api/knowledge/libraries/*/reembed/**', '历史 chunk 重索引与库级重嵌入'),
    ('evals:manage', '评测管理', '/api/evals/**', '检索/回答质量评测运行与模型对比'),
    ('trace:view', '链路回放', '/api/trace/**', '按 runId 回放调用链'),
    ('schedules:manage', '定时调度管理', '/api/schedules/**', '调度计划 CRUD 与触发历史'),
    ('workflow:definitions:manage', '工作流定义管理', '/api/workflow/definitions/**', '工作流定义 CRUD 与启停（V2.22.0 R-A 新增端点）')
ON CONFLICT (code) DO NOTHING;

-- ADMIN 角色授全部权限点（行为零变化：现有 ROLE_ADMIN 用户全部可过）
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.code = 'ADMIN'
ON CONFLICT (role_id, permission_id) DO NOTHING;

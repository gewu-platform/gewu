-- V18: RBAC 基础三表（P1/arch-01 第一步：角色表起步，两级角色兼容现有名单制语义）
-- 设计取舍（grilling 共识记录见 issue arch-01）：
--   1. 角色落 DB 而非硬编码名单——为多角色扩展留数据结构，但本迁移仅种 ADMIN/USER 两级，
--      授予逻辑（CustomUserDetailsService）行为零改变：AdminAccounts 名单命中 → ROLE_ADMIN，
--      sys_user_role 显式授予 → 叠加授予（名单制与角色表双轨，显式授予优先级更高）
--   2. 不做 menu/dept/post 表——当前产品形态无动态菜单与部门数据权限需求，
--      权限点化（@PreAuthorize 替换 URL 前缀）列入第二步，本迁移不触及 SecurityConfig

CREATE TABLE IF NOT EXISTS sys_role (
    id          BIGSERIAL       PRIMARY KEY,
    code        VARCHAR(30)     NOT NULL,
    name        VARCHAR(50)     NOT NULL,
    description VARCHAR(200)    DEFAULT NULL,
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_code UNIQUE (code)
);
COMMENT ON TABLE sys_role IS '角色表（arch-01 第一步）：code 唯一，Spring 角色 = ROLE_ + code';
COMMENT ON COLUMN sys_role.code IS '角色编码（ADMIN/USER/...），映射 SecurityContext ROLE_{code}';

CREATE TABLE IF NOT EXISTS sys_user_role (
    id          BIGSERIAL       PRIMARY KEY,
    user_id     BIGINT          NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    role_id     BIGINT          NOT NULL REFERENCES sys_role(id) ON DELETE CASCADE,
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_role UNIQUE (user_id, role_id)
);
COMMENT ON TABLE sys_user_role IS '用户-角色关联（arch-01 第一步）：与 AdminAccounts 名单双轨并行，显式授予叠加';

INSERT INTO sys_role (code, name, description) VALUES
    ('ADMIN', '系统管理员', '全平台管理与运维操作'),
    ('USER',  '普通用户',   '对话/知识库/提示词等常规业务操作')
ON CONFLICT (code) DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_user_role_user ON sys_user_role (user_id);

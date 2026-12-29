-- V3.0.0 R2 T2.5：默认凭据强制改密（V2.17.2 C10 并入）——企业安全基线
-- 默认管理员（admin/admin 初始凭据）首次登录强制改密；改密后清除标记
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE sys_user SET must_change_password = TRUE WHERE username = 'admin';

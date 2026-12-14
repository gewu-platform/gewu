-- V20: SysToken 改存 SHA-256 哈希（P2/low-01 #9：sys_token 明文存 token——DB 泄露即全员会话被劫持）
-- 语义：token/refresh_token 列存 sha256(token)；存量明文行回填为哈希（一次性，迁移后旧明文不可逆查）。
-- 回填直接 UPDATE 全表（status 无论 0/1——历史行同样不应留明文）；Java 侧 isTokenValid 双读兼容
-- 仅在迁移后首次部署的短暂窗口有意义，回填后统一为哈希比对。

UPDATE sys_token SET token = encode(sha256(token::bytea), 'hex') WHERE token IS NOT NULL AND length(token) <> 64;
UPDATE sys_token SET refresh_token = encode(sha256(refresh_token::bytea), 'hex')
    WHERE refresh_token IS NOT NULL AND length(refresh_token) <> 64;
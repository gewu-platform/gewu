-- V3.0.0 R9 T9.1：Agent 授权治理——agent_grant（对标平台 /agent/grant/list + approve/reject/revoke）
-- subjectType: USER/ROLE（DEPT 首版不做——对齐 PLAN 非目标部门树）；status: pending/granted/revoked
CREATE TABLE IF NOT EXISTS agent_grant (
    id            BIGSERIAL PRIMARY KEY,
    agent_id      VARCHAR(64) NOT NULL,           -- agent_definition.id
    tenant_id     BIGINT NOT NULL DEFAULT 1,
    subject_type  VARCHAR(10) NOT NULL,           -- USER/ROLE
    subject_id    VARCHAR(64) NOT NULL,           -- username（USER）或 role code（ROLE）
    status        VARCHAR(20) NOT NULL,           -- pending/granted/revoked
    request_note  VARCHAR(500),                   -- 申请理由
    reject_reason VARCHAR(500),                   -- 拒绝理由
    approver      VARCHAR(64),                    -- 审批人（username）
    grant_time    TIMESTAMP,                      -- 授权时间（granted 时）
    revoke_time   TIMESTAMP,                      -- 回收时间（revoked 时）
    requester     VARCHAR(64),                    -- 申请人（username）
    create_time   TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_agent_grant_agent ON agent_grant(agent_id, status);
CREATE INDEX IF NOT EXISTS idx_agent_grant_subject ON agent_grant(subject_id, status);
COMMENT ON TABLE agent_grant IS 'Agent 授权治理（V3.0.0 R9 T9.1）：受限 Agent 申请-审批-回收；判定查库不信任缓存/JWT';

-- Agent 定义加 requiresAuthorization 标记（受限 Agent：需授权才可见/可执行）
ALTER TABLE agent_definition ADD COLUMN IF NOT EXISTS requires_authorization SMALLINT NOT NULL DEFAULT 0;

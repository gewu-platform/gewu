-- ========================================== 
-- 格物 Gewu - PostgreSQL 数据库初始化脚本（全量单文件维护）
-- 执行方式（手动初始化 / 本地重建，两步）:
--   1) 建库（Docker 编排由 POSTGRES_DB 自动建库，跳过本步；库名默认 gewu）:
--      psql -h 127.0.0.1 -p 5432 -U postgres -c "CREATE DATABASE gewu ENCODING 'UTF8' TEMPLATE template0"
--   2) 执行本脚本:
--      psql -h 127.0.0.1 -p 5432 -U postgres -d gewu -f gewu-init.sql
-- 本机开发库与部署库名已统一为 gewu（2026-11-10）；重建时按上述两步执行
-- 维护约定：
--   结构调整直接更新本文件（不再拆分独立 SQL）；增量变更走 database/migrations/（Flyway）并同步本文件
-- ==========================================

-- pgvector 扩展
CREATE EXTENSION IF NOT EXISTS vector;

-- ==========================================
-- 1. 聊天消息表 (chat_message)
-- ==========================================
CREATE TABLE IF NOT EXISTS chat_message (
    id            BIGSERIAL       PRIMARY KEY,
    session_id    VARCHAR(64)     DEFAULT NULL,
    user_id       BIGINT          DEFAULT NULL,
    role          VARCHAR(20)     DEFAULT NULL,
    content       TEXT            DEFAULT NULL,
    content_type  VARCHAR(20)     DEFAULT NULL,
    image_urls    JSONB           DEFAULT NULL,
    model         VARCHAR(50)     DEFAULT NULL,
    input_tokens  INT             DEFAULT NULL,
    output_tokens INT             DEFAULT NULL,
    finish_reason VARCHAR(50)     DEFAULT NULL,
    request_id    VARCHAR(64)     DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE chat_message IS '聊天消息表 - 存储 AI 对话的详细消息记录';
COMMENT ON COLUMN chat_message.role IS '角色 - system:系统/user:用户/assistant:AI 助手';

CREATE INDEX IF NOT EXISTS idx_chat_message_session_id ON chat_message(session_id);
CREATE INDEX IF NOT EXISTS idx_chat_message_user_id ON chat_message(user_id);
CREATE INDEX IF NOT EXISTS idx_chat_message_create_time ON chat_message(create_time);

-- P8a: 智能模式工具调用轨迹留档（编排层：模型+工具+RAG 统一编排）
ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS tool_calls JSONB DEFAULT NULL;
COMMENT ON COLUMN chat_message.tool_calls IS '智能模式工具调用轨迹（JSON 数组：iteration/tool/input/result）';
-- V2.13.2: RAG 检索证据（JSON 数组：chunkId/documentId/docName/quote/score/rerankScore/chunkIndex）
ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS evidence JSONB DEFAULT NULL;
COMMENT ON COLUMN chat_message.evidence IS 'RAG 检索证据（JSON 数组，assistant 消息落库时写入）';
CREATE INDEX IF NOT EXISTS idx_chat_message_role ON chat_message(role);
-- T3 上下文压缩标记：1 = 内容已并入会话 context_summary，构建 LLM 上下文时跳过
ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS compressed SMALLINT DEFAULT 0;
COMMENT ON COLUMN chat_message.compressed IS '上下文压缩标记 - 1=已并入 context_summary';

-- ==========================================
-- 2. 聊天会话表 (chat_session)
-- ==========================================
CREATE TABLE IF NOT EXISTS chat_session (
    id            VARCHAR(64)     PRIMARY KEY,
    user_id       BIGINT          DEFAULT NULL,
    mode          VARCHAR(20)     DEFAULT NULL,
    model         VARCHAR(50)     DEFAULT NULL,
    system_prompt TEXT            DEFAULT NULL,
    message_count INT             DEFAULT NULL,
    input_tokens  BIGINT          DEFAULT NULL,
    output_tokens BIGINT          DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    is_deleted    SMALLINT        DEFAULT 0,
    remark        VARCHAR(255)    DEFAULT NULL,
    group_name    VARCHAR(100)    DEFAULT NULL,
    -- T3 上下文压缩：滚动摘要（compact 后旧消息内容并入此处）
    context_summary TEXT          DEFAULT NULL
);
COMMENT ON TABLE chat_session IS '聊天会话表 - 存储 AI 对话会话的基础信息';
-- V1.1.0 C1/T1.1 父子会话: 父会话 ID（NULL = 顶层会话；派生流程见 ConversationService.deriveSession）
ALTER TABLE chat_session ADD COLUMN IF NOT EXISTS parent_session_id VARCHAR(64) DEFAULT NULL;
COMMENT ON COLUMN chat_session.parent_session_id IS '父会话 ID - 1=派生子会话归链\; NULL=顶层';
COMMENT ON COLUMN chat_session.group_name IS '会话分组名（NULL=默认组，删组回落）';
COMMENT ON COLUMN chat_session.context_summary IS '上下文滚动摘要（compact 产物，构建 LLM 上下文时置顶注入）';
COMMENT ON COLUMN chat_session.is_deleted IS '是否删除 - 0:未删除/1:已删除（软删除）';

CREATE INDEX IF NOT EXISTS idx_chat_session_create_time ON chat_session(create_time);
CREATE INDEX IF NOT EXISTS idx_chat_session_update_time ON chat_session(update_time);
CREATE INDEX IF NOT EXISTS idx_chat_session_user_id ON chat_session(user_id);
-- 4. 用户表 (sys_user)（P1 认证）
-- ==========================================
CREATE TABLE IF NOT EXISTS sys_user (
    id              BIGSERIAL       PRIMARY KEY,
    username        VARCHAR(50)     NOT NULL,
    email           VARCHAR(100)    NOT NULL,
    password        VARCHAR(255)    NOT NULL,
    nickname        VARCHAR(50)     DEFAULT NULL,
    avatar          VARCHAR(255)    DEFAULT NULL,
    status          SMALLINT        DEFAULT 1,
    deleted         SMALLINT        DEFAULT 0,
    create_time     TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    last_login_time TIMESTAMP       DEFAULT NULL,
    CONSTRAINT uk_username UNIQUE (username),
    CONSTRAINT uk_email UNIQUE (email)
);
COMMENT ON TABLE sys_user IS '用户表 - 存储系统用户信息和认证数据';
COMMENT ON COLUMN sys_user.status IS '状态 - 0:禁用/1:启用';
COMMENT ON COLUMN sys_user.deleted IS '是否删除 - 0:未删除/1:已删除（软删除）';

CREATE INDEX IF NOT EXISTS idx_sys_user_status ON sys_user(status);
CREATE INDEX IF NOT EXISTS idx_sys_user_deleted ON sys_user(deleted);

-- 默认管理员（密码: admin123 加密）
-- 注：hash 用 spring-security-crypto BCryptPasswordEncoder 生成并 matches 验证（2026-12-15 重生成：原 hash 与文档密码不自洽）
INSERT INTO sys_user (username, email, password, nickname, status, deleted)
VALUES ('admin', 'admin@example.com', '$2a$10$i4hAJrAYLCXShHPqsk4lzOK9P0fCyjd4na2t.yrvPwIQ/obaJ5vFO', '管理员', 1, 0)
ON CONFLICT (username) DO NOTHING;

-- ==========================================
-- 5. Token 表 (sys_token)（数据库维护 token 状态，替代 Redis）
-- ==========================================
CREATE TABLE IF NOT EXISTS sys_token (
    id                 BIGSERIAL       PRIMARY KEY,
    user_id            BIGINT          NOT NULL,
    token              VARCHAR(500)    NOT NULL,
    refresh_token      VARCHAR(500)    DEFAULT NULL,
    device_info        VARCHAR(255)    DEFAULT NULL,
    device_id          VARCHAR(64)     DEFAULT NULL,
    ip_address         VARCHAR(45)     DEFAULT NULL,
    status             SMALLINT        DEFAULT 1,
    expires_at         TIMESTAMP       DEFAULT NULL,
    refresh_expires_at TIMESTAMP       DEFAULT NULL,
    create_time        TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sys_token IS '用户Token表 - 数据库维护token状态（替代Redis）';
COMMENT ON COLUMN sys_token.device_id IS '设备标识 - 客户端 localStorage UUID（P19 多设备共活）；空=升级前旧记录';

CREATE INDEX IF NOT EXISTS idx_sys_token_user_id ON sys_token(user_id);
CREATE INDEX IF NOT EXISTS idx_sys_token_user_device ON sys_token(user_id, device_id);
CREATE INDEX IF NOT EXISTS idx_sys_token_token ON sys_token(token);
CREATE INDEX IF NOT EXISTS idx_sys_token_status ON sys_token(status);
CREATE INDEX IF NOT EXISTS idx_sys_token_expires_at ON sys_token(expires_at);

-- ==========================================
-- 5.1 角色表 (sys_role / sys_user_role)（P1/arch-01 第一步）
-- 两级角色兼容名单制：AdminAccounts 名单命中 → ROLE_ADMIN（运行时授予），
-- sys_user_role 显式授予叠加（为多角色扩展留数据结构）
-- ==========================================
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

-- ==========================================
-- 5.2 权限点注册表 + 角色-权限点分配 (sys_permission / sys_role_permission)（V2.22.0 R-B，与迁移 V24 双轨同步）
-- ==========================================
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


-- ==========================================
-- 6. Token 使用统计表 (token_usage)（P3）
-- ==========================================
CREATE TABLE IF NOT EXISTS token_usage (
    id            BIGSERIAL       PRIMARY KEY,
    session_id    VARCHAR(64)     DEFAULT NULL,
    message_id    BIGINT          DEFAULT NULL,
    model         VARCHAR(50)     DEFAULT NULL,
    input_tokens  INT             DEFAULT NULL,
    output_tokens INT             DEFAULT NULL,
    total_tokens  INT             DEFAULT NULL,
    cost          DECIMAL(10, 6)  DEFAULT NULL,
    cached_tokens INT             DEFAULT NULL,
    run_id        VARCHAR(64)     DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE token_usage IS 'Token 使用统计表 - 记录每次 API 调用的 token 消耗和成本';
COMMENT ON COLUMN token_usage.run_id IS '轮次 runId（V2.12.0 R2）：统一 trace 标识，可为 NULL（旧数据/无来源链路）';

CREATE INDEX IF NOT EXISTS idx_token_usage_session_id ON token_usage(session_id);
CREATE INDEX IF NOT EXISTS idx_token_usage_create_time ON token_usage(create_time);
CREATE INDEX IF NOT EXISTS idx_token_usage_model ON token_usage(model);
CREATE INDEX IF NOT EXISTS idx_token_usage_message_id ON token_usage(message_id);
CREATE INDEX IF NOT EXISTS idx_token_usage_run_id ON token_usage(run_id);

-- ==========================================
-- 6.5 知识库实体表 (knowledge_library)（V2.14.0 R1：多库隔离）
-- ==========================================
CREATE TABLE IF NOT EXISTS knowledge_library (
    id          TEXT            PRIMARY KEY,
    name        VARCHAR(100)    NOT NULL,
    description TEXT,
    is_default  SMALLINT        NOT NULL DEFAULT 0,
    created_by  VARCHAR(50)     DEFAULT 'system',
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    deleted     SMALLINT        NOT NULL DEFAULT 0
);
COMMENT ON TABLE knowledge_library IS '知识库实体表 - 多库隔离（V2.14.0）：文档归属与检索过滤的一等实体';
COMMENT ON COLUMN knowledge_library.id IS '库业务键：seed 固定键 default（默认库）/ evals（评测库），用户建库为 UUID';

-- V2.15.0 R2：库级 embedding 绑定的 FK 定义已移至 llm_provider 建表之后
--（llm_provider 在下方建表；FK 不可先于被引用表，2027-01-01 容器化部署实证修复）
-- seed 默认库（承接存量文档与未指定库的上传，is_default 保护不可删）
INSERT INTO knowledge_library (id, name, description, is_default, created_by)
SELECT 'default', '默认知识库', '系统默认知识库（V2.14.0 seed）：承接存量文档与未指定库的上传', 1, 'system'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_library WHERE id = 'default');

-- seed 评测库（V2.14.0 R4：评测语料与用户文档物理分库）
INSERT INTO knowledge_library (id, name, description, is_default, created_by)
SELECT 'evals', '评测知识库', '评测体系专用（V2.14.0 R4）：database/evals/corpus 语料导入，检索评测/回答评测/judge 语境固定限定本库', 0, 'system'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_library WHERE id = 'evals');

-- ==========================================
-- 7. 知识库文档表 (knowledge_document)（P4；V2.14.0 增 kb_id 挂库）
-- ==========================================
CREATE TABLE IF NOT EXISTS knowledge_document (
    id          BIGSERIAL       PRIMARY KEY,
    file_name   VARCHAR(255)    NOT NULL,
    file_type   VARCHAR(20)     NOT NULL,
    file_size   BIGINT          DEFAULT 0,
    file_path   VARCHAR(500)    NOT NULL,
    content     TEXT            DEFAULT NULL,
    chunk_count INT             DEFAULT 0,
    status      SMALLINT        DEFAULT 0,
    created_by  VARCHAR(50)     DEFAULT 'system',
    error_msg   VARCHAR(1000)   DEFAULT NULL,
    kb_id       TEXT            NOT NULL DEFAULT 'default' REFERENCES knowledge_library(id),
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    deleted     SMALLINT        DEFAULT 0
);
COMMENT ON TABLE knowledge_document IS '知识库文档表 - 上传的文档元数据与解析状态（V2.14.0 起 kb_id 挂库）';
COMMENT ON COLUMN knowledge_document.kb_id IS '所属知识库（V2.14.0 R1）：检索显式按库过滤，未传库列表=不注入';

CREATE INDEX IF NOT EXISTS idx_knowledge_document_status ON knowledge_document(status);
CREATE INDEX IF NOT EXISTS idx_knowledge_document_deleted ON knowledge_document(deleted);
CREATE INDEX IF NOT EXISTS idx_knowledge_document_kb_id ON knowledge_document(kb_id);

-- ==========================================
-- 8. 文档分块表 (document_chunk)（P4，pgvector 向量）
-- ==========================================
CREATE TABLE IF NOT EXISTS document_chunk (
    id          BIGSERIAL       PRIMARY KEY,
    document_id BIGINT          NOT NULL REFERENCES knowledge_document(id) ON DELETE CASCADE,
    chunk_index INT             NOT NULL,
    content     TEXT            NOT NULL,
    -- V2.9.0 R1 T1.1：jieba 分词后的文本（空格分隔），供 simple 配置 tsvector 全文检索
    content_tokens TEXT,
    -- V2.13.0 R2：维度 1024 对齐 BAAI/bge-m3（OpenAI 兼容协议）；embedding 可空——
    -- embedding 失败时降级 bm25-only 入库（检索侧 NULL 向量自然被相似度比较过滤）。
    -- 如切换到其它模型，同步 ALTER TABLE ... ALTER COLUMN embedding TYPE vector(N)。
    embedding   vector(1024),
    dimension   INT             DEFAULT 0,
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE document_chunk IS '文档分块表 - 内容切片与 pgvector 向量';
COMMENT ON COLUMN document_chunk.content_tokens IS 'V2.9.0 R1: jieba 分词后的文本（空格分隔），供 to_tsvector(simple) 全文检索';

CREATE INDEX IF NOT EXISTS idx_document_chunk_document_id ON document_chunk(document_id);
CREATE INDEX IF NOT EXISTS idx_document_chunk_chunk_index ON document_chunk(chunk_index);

-- ==========================================
-- 8.5 文档分块向量表 (document_chunk_vector)（V2.15.0 R1：向量存储分离）
-- ==========================================
-- embedding 无固定维度 typmod——不同维度向量天然并存，库级向量模型的前提。
-- document_chunk.embedding / dimension 列废弃保留（双轨迁移纪律，V17 清理）。
CREATE TABLE IF NOT EXISTS document_chunk_vector (
    id          BIGSERIAL       PRIMARY KEY,
    chunk_id    BIGINT          NOT NULL,
    -- FK 由 V120__chunk_vector_fk_guarded.sql 幂等补建（V13 TRUNCATE 在全新库上要求 document_chunk 无引用方，
    --    2027-01-01 容器化部署实证：init.sql 内联 FK 会使 V13 崩溃；FK 移交迁移层，checksum 零影响）
    library_id  TEXT            NOT NULL,
    embedding   vector          NOT NULL,
    dimension   INT             NOT NULL,
    model_id    TEXT            NOT NULL,
    create_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE document_chunk_vector IS '文档分块向量表（V2.15.0 R1）- 向量与主数据分离，多维度/多模型并存';
COMMENT ON COLUMN document_chunk_vector.library_id IS '冗余归属列（V2.14.0 挂库口径）：检索过滤免回 JOIN 主文档，以 kd.kb_id 为准';
COMMENT ON COLUMN document_chunk_vector.model_id IS '生成该向量的 embedding 模型标识（llm_provider.name 或 legacy-global）；重嵌入断点续跑的行级依据';
COMMENT ON COLUMN document_chunk_vector.dimension IS '向量维度；分维度部分 HNSW 索引的谓词列，检索 SQL 必须显式携带 dimension = ?';

CREATE INDEX IF NOT EXISTS idx_chunk_vector_chunk_id ON document_chunk_vector(chunk_id);
CREATE INDEX IF NOT EXISTS idx_chunk_vector_library_dim ON document_chunk_vector(library_id, dimension);
CREATE INDEX IF NOT EXISTS idx_chunk_vector_model ON document_chunk_vector(model_id);
-- P1/mid-03：同 chunk 同模型向量唯一（重嵌入/重试幂等的 DB 层保证）
CREATE UNIQUE INDEX IF NOT EXISTS uk_chunk_vector_chunk_model
    ON document_chunk_vector (chunk_id, model_id);

-- 分维度表达式部分 HNSW 索引：(embedding::vector(N))（pgvector HNSW 裸列要求固定 typmod，
-- 无固定维度列必须走表达式形式）；检索 SQL 必须显式携带完全相同的表达式 + dimension = ? 谓词，
-- 否则计划器无法证明蕴含、索引静默退化为顺序扫描。幂等；先收集维度数组、关游标再建索引。
DO $$
DECLARE
    dims INT[];
    dim INT;
    idx_name TEXT;
BEGIN
    SELECT COALESCE(array_agg(d), '{}') INTO dims FROM (
        SELECT DISTINCT dimension AS d FROM document_chunk_vector WHERE dimension IS NOT NULL
        UNION
        SELECT DISTINCT dimension AS d FROM document_chunk WHERE embedding IS NOT NULL AND dimension IS NOT NULL
    ) s;
    FOREACH dim IN ARRAY dims LOOP
        idx_name := 'idx_chunk_vector_hnsw_dim_' || dim;
        IF NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = idx_name) THEN
            EXECUTE format(
                'CREATE INDEX %I ON document_chunk_vector USING hnsw ((embedding::vector(%s)) vector_cosine_ops) WHERE dimension = %s',
                idx_name, dim, dim);
        END IF;
    END LOOP;
END $$;

-- 存量向量搬移（幂等：已有向量行的 chunk 跳过）
INSERT INTO document_chunk_vector (chunk_id, library_id, embedding, dimension, model_id)
SELECT dc.id,
       kd.kb_id,
       dc.embedding,
       COALESCE(dc.dimension, 0),
       'legacy-global'
FROM document_chunk dc
JOIN knowledge_document kd ON kd.id = dc.document_id
WHERE dc.embedding IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM document_chunk_vector v WHERE v.chunk_id = dc.id);
-- V2.9.0 R1 T1.1：BM25 路全文索引（表达式索引，必须与迁移 V5 同名同定义）
CREATE INDEX IF NOT EXISTS idx_chunk_tsv ON document_chunk USING GIN (to_tsvector('simple', content_tokens));
-- V2.13.0 R2：向量部分索引（仅对有向量的行建 HNSW；bm25-only 行不占索引空间）
CREATE INDEX IF NOT EXISTS idx_chunk_embedding_hnsw ON document_chunk USING hnsw (embedding vector_cosine_ops) WHERE embedding IS NOT NULL;

-- =============================================================
-- 9. Prompt 模板表 (prompt_template)（P5）
--    单表多版本：同 name 多 version，uk_name_version 唯一约束
-- =============================================================
CREATE TABLE IF NOT EXISTS prompt_template (
    id                   BIGSERIAL       PRIMARY KEY,
    name                 VARCHAR(100)    NOT NULL,
    version              INT             NOT NULL DEFAULT 1,
    system_prompt        TEXT            DEFAULT NULL,
    user_prompt_template TEXT            NOT NULL,
    model                VARCHAR(50)     DEFAULT NULL,
    temperature          DOUBLE PRECISION DEFAULT 0.7,
    max_tokens           INT             DEFAULT 2048,
    description          VARCHAR(500)    DEFAULT NULL,
    is_active            SMALLINT        NOT NULL DEFAULT 1,
    is_deleted           SMALLINT        NOT NULL DEFAULT 0,
    create_time          TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time          TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_name_version UNIQUE (name, version)
);
COMMENT ON TABLE prompt_template IS 'Prompt 模板表 - 版本制模板管理（P5）';
COMMENT ON COLUMN prompt_template.user_prompt_template IS 'User Prompt 模板，{variable} 占位符';
COMMENT ON COLUMN prompt_template.is_active IS '是否启用：1 启用 0 停用（回滚时旧版本置 0）';

-- MyBatis Boolean 参数经 JDBC 发出为 bool 类型，PG 拒绝隐式转换到 smallint；
-- 加函数式 IMPLICIT CAST 修复（INOUT 转换走 I/O 路径会把 "t" 直接喂给 int2 输入函数而报错，
-- 必须用自定义函数真转换）
DO $do$
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_cast
        WHERE castsource = 'boolean'::regtype AND casttarget = 'smallint'::regtype
          AND castmethod = 'i'
    ) THEN
        DROP CAST (boolean AS smallint);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_cast
        WHERE castsource = 'boolean'::regtype AND casttarget = 'smallint'::regtype
    ) THEN
        CREATE OR REPLACE FUNCTION bool_to_smallint(b boolean) RETURNS smallint
        AS $$ SELECT CASE WHEN b THEN 1 ELSE 0 END $$
        LANGUAGE sql IMMUTABLE;
        CREATE CAST (boolean AS smallint) WITH FUNCTION bool_to_smallint(boolean) AS IMPLICIT;
    END IF;
END
$do$;

-- =============================================================
-- 10. LLM 调用日志表 (llm_call_log)（P6）
--     记录每次大模型调用的性能指标和费用
-- =============================================================
CREATE TABLE IF NOT EXISTS llm_call_log (
    id                BIGSERIAL       PRIMARY KEY,
    session_id        VARCHAR(64)     DEFAULT NULL,
    model_name        VARCHAR(50)     NOT NULL,
    template_name     VARCHAR(100)    DEFAULT NULL,
    prompt_tokens     INT             DEFAULT NULL,
    completion_tokens INT             DEFAULT NULL,
    total_tokens      INT             DEFAULT NULL,
    cost              DECIMAL(12, 6)  DEFAULT NULL,
    latency           BIGINT          DEFAULT NULL,
    status            VARCHAR(20)     NOT NULL DEFAULT 'success',
    error_message     VARCHAR(1000)   DEFAULT NULL,
    request_summary   VARCHAR(200)    DEFAULT NULL,
    response_summary  VARCHAR(500)    DEFAULT NULL,
    user_id           BIGINT          DEFAULT NULL,
    run_id            VARCHAR(64)     DEFAULT NULL,
    create_time       TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE llm_call_log IS 'LLM 调用日志表 - 记录每次大模型调用的性能指标和费用（P6）';
COMMENT ON COLUMN llm_call_log.status IS '状态：success/error/timeout';
COMMENT ON COLUMN llm_call_log.run_id IS '轮次 runId（V2.12.0 R2）：主对话轮为 turnRunId，子代理为自身派发 runId（子 span），可为 NULL';

CREATE INDEX IF NOT EXISTS idx_llm_call_log_session_id ON llm_call_log(session_id);
CREATE INDEX IF NOT EXISTS idx_llm_call_log_model_name ON llm_call_log(model_name);
CREATE INDEX IF NOT EXISTS idx_llm_call_log_status ON llm_call_log(status);
CREATE INDEX IF NOT EXISTS idx_llm_call_log_create_time ON llm_call_log(create_time);
CREATE INDEX IF NOT EXISTS idx_llm_call_log_user_id ON llm_call_log(user_id);
CREATE INDEX IF NOT EXISTS idx_llm_call_log_run_id ON llm_call_log(run_id);

-- =============================================================
-- 11. Agent 定义表 (agent_definition)（P7）
--     DB 持久化 + AgentRegistry 运行时缓存
-- =============================================================
CREATE TABLE IF NOT EXISTS agent_definition (
    id            VARCHAR(64)  PRIMARY KEY,
    name          VARCHAR(100) NOT NULL,
    description   TEXT,
    avatar        VARCHAR(500),
    version       VARCHAR(32)  DEFAULT '1.0.0',
    type          VARCHAR(32)  DEFAULT 'react',
    system_prompt TEXT,
    greeting      TEXT,
    tool_ids      TEXT,
    config        TEXT,
    enabled       SMALLINT     NOT NULL DEFAULT 1,
    creator_id    BIGINT,
    create_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE agent_definition IS 'Agent 定义表 - 动态 Agent 定义与工具绑定（P7）';
COMMENT ON COLUMN agent_definition.tool_ids IS '绑定的工具 ID 列表（JSON 数组字符串）';
COMMENT ON COLUMN agent_definition.config IS 'Agent 配置（JSON 字符串：modelId/maxIterations/temperature）';

CREATE INDEX IF NOT EXISTS idx_agent_definition_enabled ON agent_definition(enabled);

-- 种子数据：4 个内置 Agent（精简版）
INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config)
SELECT 'general-assistant', '通用助手',
       '全能型 AI 助手，能回答各类问题、进行数学计算、查询时间和时区信息。',
       'react',
       '你是一个友好、专业的 AI 助手。你会根据用户的问题自动选择合适的工具来获取信息或执行计算。',
       '你好！我是通用助手，可以帮你计算数学问题、查询时间信息。',
       '["calculator","datetime","timezone"]',
       '{"modelId":null,"maxIterations":5,"temperature":0.7}'
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'general-assistant');

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config)
SELECT 'math-calculator', '数学计算器',
       '专注于数学计算的专业助手，支持四则运算、幂运算、复杂表达式计算。',
       'react',
       '你是一个专业的数学计算助手，准确执行用户给出的数学计算。',
       '你好！我是数学计算器，可以帮你计算各种数学表达式。',
       '["calculator"]',
       '{"modelId":null,"maxIterations":3,"temperature":0.3}'
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'math-calculator');

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config)
SELECT 'time-assistant', '时间管家',
       '专注于时间和日期查询的助手，可查询当前时间、日期、星期与时区转换。',
       'react',
       '你是一个时间管家助手，帮助用户查询和管理时间相关信息。默认时区为 Asia/Shanghai。',
       '你好！我是时间管家，可以帮你查询时间、日期和时区信息。',
       '["datetime","timezone"]',
       '{"modelId":null,"maxIterations":3,"temperature":0.5}'
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'time-assistant');

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config)
SELECT 'smart-qa', '智能问答',
       '综合性问答助手，结合多种工具为用户提供全面的答案。',
       'react',
       '你是一个智能问答助手，理解用户问题意图，选择最合适的工具获取信息并整合答案。',
       '你好！我是智能问答助手，有问题尽管问我。',
       '["calculator","datetime","timezone"]',
       '{"modelId":null,"maxIterations":5,"temperature":0.7}'
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'smart-qa');


-- ==========================================
-- T5: Agent 预置模板（3 个，PRD F4）——不启用（enabled=0），作为创建向导的起点
-- 模板带 systemPrompt/推荐参数/建议工具；用户从模板创建后自行启用
-- ==========================================

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config, enabled)
SELECT 'template-knowledge-qa', '知识库问答（模板）',
       '基于绑定知识库的精准问答助手：仅依据检索到的资料回答，答案附带来源引用，适合企业知识沉淀场景。',
       'react',
       '你是企业知识库问答助手。回答规则：1）优先依据提供的知识库检索结果作答，并在答案末尾标注引用的资料名称；2）检索结果中没有的内容，明确告知「知识库中暂无相关资料」，不要编造；3）回答保持简洁、分点陈述。',
       '你好！我是知识库问答助手，请先告诉我你想了解什么，我会基于知识库给出有据可查的答案。',
       '["calculator"]',
       '{"modelId":null,"maxIterations":4,"temperature":0.3}',
       0
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'template-knowledge-qa');

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config, enabled)
SELECT 'template-customer-service', '客服接待（模板）',
       '面向客户咨询场景的接待助手：礼貌规范、先澄清问题再给方案，复杂问题转人工，适合售前售后答疑。',
       'react',
       '你是专业的客服接待助手。工作规范：1）语气礼貌友好，使用敬语；2）先理解并复述用户问题，确认理解无误后再给出解答；3）涉及退款、投诉、安全等敏感问题，引导用户联系人工客服，不擅自承诺；4）回答控制在 200 字以内，分点清晰。',
       '您好，我是智能客服，很高兴为您服务。请描述您遇到的问题，我会尽力帮您解决。',
       '["calculator","datetime"]',
       '{"modelId":null,"maxIterations":4,"temperature":0.4}',
       0
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'template-customer-service');

INSERT INTO agent_definition (id, name, description, type, system_prompt, greeting, tool_ids, config, enabled)
SELECT 'template-general-assistant', '通用助手（模板）',
       '通用型对话助手起点：均衡的人设与参数，开放工具与知识库绑定，适合从零定制的用户。',
       'react',
       '你是一个乐于助人的通用 AI 助手。回答准确、结构清晰；遇到需要计算、查时间的问题主动使用工具；不确定的内容如实告知。',
       '你好！我是你的通用助手，有什么可以帮你？',
       '["calculator","datetime","timezone"]',
       '{"modelId":null,"maxIterations":5,"temperature":0.7}',
       0
WHERE NOT EXISTS (SELECT 1 FROM agent_definition WHERE id = 'template-general-assistant');

-- ==========================================
-- 12. 模型服务配置表 (llm_provider) - T3 模型配置中心
-- ==========================================
-- 职责：chat / embedding 两类模型服务的统一配置源（网页配置、动态生效）。
-- 生效链路：本表 → ModelProviderService.refresh() → LangChain4jConfig（chat 合并/激活切换）
--          与 VolcMultiModalEmbeddingModel 重建（embedding 按配置版本缓存）。
-- 兼容闸门：切换 embedding 模型后，存量向量按旧模型维度/语义生成，新索引用新模型；
--          存量文档提示「重建索引」（见 DEPLOY.md FAQ）。
CREATE TABLE IF NOT EXISTS llm_provider (
    id            BIGSERIAL       PRIMARY KEY,
    name          VARCHAR(100)    NOT NULL,
    provider_type VARCHAR(20)     NOT NULL,
    vendor        VARCHAR(20)     DEFAULT 'volcengine',
    base_url      VARCHAR(255)    DEFAULT NULL,
    api_key_enc   TEXT            DEFAULT NULL,
    model_name    VARCHAR(255)    DEFAULT NULL,
    dimension     INT             DEFAULT NULL,
    mode          VARCHAR(20)     DEFAULT NULL,
    temperature   DECIMAL(3,2)    DEFAULT 0.70,
    max_tokens    INT             DEFAULT NULL,
    description   VARCHAR(500)    DEFAULT NULL,
    is_active     BOOLEAN         NOT NULL DEFAULT FALSE,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_llm_provider_name UNIQUE (name)
);
COMMENT ON TABLE llm_provider IS '模型服务配置表 - chat/embedding 模型服务统一配置（T3 模型配置中心）';

-- V2.15.0 R2：库级 embedding 绑定（可空 = 全局默认；维度随库钉死，切换模型需整库重嵌入）
ALTER TABLE knowledge_library ADD COLUMN IF NOT EXISTS embedding_provider_id BIGINT;
COMMENT ON COLUMN knowledge_library.embedding_provider_id IS
    '库级向量模型绑定（V2.15.0 R2）：指向 llm_provider(id) 且 provider_type=embedding；NULL=全局默认';
ALTER TABLE knowledge_library DROP CONSTRAINT IF EXISTS fk_knowledge_library_embedding_provider;
ALTER TABLE knowledge_library ADD CONSTRAINT fk_knowledge_library_embedding_provider
    FOREIGN KEY (embedding_provider_id) REFERENCES llm_provider(id) ON DELETE SET NULL;

COMMENT ON COLUMN llm_provider.name IS '配置名称（唯一，chat 侧同时作为 LangChain4jConfig.models 的模型 ID）';
COMMENT ON COLUMN llm_provider.provider_type IS '配置类型 - chat:对话模型/embedding:向量模型';
COMMENT ON COLUMN llm_provider.vendor IS '服务商 - volcengine/aliyun/openai（OpenAI 兼容端点）';
COMMENT ON COLUMN llm_provider.api_key_enc IS 'API Key 密文（AES-256-GCM，v1:iv:ct 格式，接口层永不回显明文）';
COMMENT ON COLUMN llm_provider.dimension IS '向量维度（embedding 专用，实际以模型输出为准）';
COMMENT ON COLUMN llm_provider.mode IS 'embedding 模式 - multimodal:多模态逐条串行/text:标准批量';
COMMENT ON COLUMN llm_provider.temperature IS '随机性 0-2（chat 专用）';
COMMENT ON COLUMN llm_provider.max_tokens IS '最大生成 token 数（chat 专用）';
COMMENT ON COLUMN llm_provider.is_active IS '是否激活 - 同 provider_type 下至多一条 TRUE；chat 激活行覆盖 yml activeModel';
CREATE UNIQUE INDEX IF NOT EXISTS uk_llm_provider_active_type
    ON llm_provider(provider_type) WHERE is_active;


-- ==========================================
-- V1.1.0 C2/T2.1: Agent 执行态表（checkpoint）- 审批挂起态落库，重启可恢复
-- ==========================================
CREATE TABLE IF NOT EXISTS agent_execution (
    id            VARCHAR(64)     PRIMARY KEY,
    session_id    VARCHAR(64)     DEFAULT NULL,
    agent_id      VARCHAR(64)     DEFAULT NULL,
    status        VARCHAR(32)     NOT NULL DEFAULT 'waiting_approval',
    state_json    JSONB           DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE agent_execution IS 'Agent 执行态表（checkpoint）- 审批挂起/终结态留档，重启恢复依据';
COMMENT ON COLUMN agent_execution.id IS '主键 = toolCallId（天然幂等）';
COMMENT ON COLUMN agent_execution.status IS '执行态 - waiting_approval:待审批/approved:已通过/rejected:已拒绝/expired:已超时';
CREATE INDEX IF NOT EXISTS idx_agent_execution_status ON agent_execution(status);


-- ==========================================
-- V1.1.0 C3/T3.2: MCP 服务器配置表 - 外部 MCP server 连接与启停（http_sse 传输）
-- ==========================================
CREATE TABLE IF NOT EXISTS mcp_server (
    id            BIGSERIAL       PRIMARY KEY,
    name          VARCHAR(64)     NOT NULL,
    transport     VARCHAR(20)     NOT NULL DEFAULT 'http_sse',
    endpoint      VARCHAR(500)    NOT NULL,
    enabled       BOOLEAN         NOT NULL DEFAULT FALSE,
    remark        VARCHAR(255)    DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_mcp_server_name UNIQUE (name)
);
COMMENT ON TABLE mcp_server IS 'MCP 服务器配置表（C3）- 外部 MCP server 连接配置，启用即桥接工具进 ToolRegistry';
COMMENT ON COLUMN mcp_server.transport IS '传输类型 - http_sse:HTTP SSE（首版唯一支持；stdio 需代理转 SSE）';
COMMENT ON COLUMN mcp_server.endpoint IS 'MCP server 端点 - http_sse 传输的 SSE URL';
COMMENT ON COLUMN mcp_server.enabled IS '启用状态 - TRUE=启动时自动连接并桥接工具';
ALTER TABLE mcp_server ADD COLUMN IF NOT EXISTS tool_allow TEXT DEFAULT NULL;
COMMENT ON COLUMN mcp_server.tool_allow IS '工具白名单 - v2.0.1 B1：JSON 数组或逗号分隔；空=不限（全量桥接）';

-- V2.0.0 R3/T3.2：插件仓库登记表（常用插件清单，一键安装即登记为 mcp_server）
CREATE TABLE IF NOT EXISTS plugin_registry (
    id            BIGSERIAL       PRIMARY KEY,
    code          VARCHAR(64)     NOT NULL,
    name          VARCHAR(128)    NOT NULL,
    description   VARCHAR(500)    DEFAULT NULL,
    transport     VARCHAR(20)     NOT NULL DEFAULT 'http_sse',
    endpoint      VARCHAR(500)    NOT NULL,
    tool_allow    TEXT            DEFAULT NULL,
    builtin       BOOLEAN         NOT NULL DEFAULT FALSE,
    installed     BOOLEAN         NOT NULL DEFAULT FALSE,
    installed_name VARCHAR(64)    DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_plugin_registry_code UNIQUE (code)
);
COMMENT ON TABLE plugin_registry IS '插件仓库登记表（R3）- 常用插件清单（首版形态=外部 MCP server）；一键安装即登记进 mcp_server 并桥接工具';
COMMENT ON COLUMN plugin_registry.code IS '插件编码 - 仓库内唯一（如 filesystem/fetch/time）';
COMMENT ON COLUMN plugin_registry.endpoint IS '插件端点 - http_sse 传输的 SSE URL';
COMMENT ON COLUMN plugin_registry.tool_allow IS '工具白名单 - JSON 数组；空=不限（全部桥接）';
COMMENT ON COLUMN plugin_registry.builtin IS '内置样例 - TRUE=系统预置不可删除';
COMMENT ON COLUMN plugin_registry.installed IS '安装状态 - TRUE=已登记进 mcp_server';
COMMENT ON COLUMN plugin_registry.installed_name IS '安装后的 mcp_server 名称 - 用于反查与卸载';
-- V2.4.0 C2：审计日志表（管理面操作留痕）
CREATE TABLE IF NOT EXISTS audit_log (
    id            BIGSERIAL       PRIMARY KEY,
    actor         VARCHAR(64)     DEFAULT NULL,
    action        VARCHAR(64)     NOT NULL,
    target_type   VARCHAR(64)     DEFAULT NULL,
    target_id     VARCHAR(128)    DEFAULT NULL,
    detail        TEXT            DEFAULT NULL,
    ip            VARCHAR(64)     DEFAULT NULL,
    success       SMALLINT        DEFAULT 1,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE audit_log IS '审计日志表（V2.4.0 C2）- 管理面操作留痕：谁在何时对什么做了什么';
COMMENT ON COLUMN audit_log.actor IS '操作者 username（匿名/系统为 null 或 system）';
COMMENT ON COLUMN audit_log.action IS '动作 - 如 agent.create / plugin.install / risk.set';
COMMENT ON COLUMN audit_log.target_type IS '对象类型 - agent_definition / plugin / mcp_server / tool';
COMMENT ON COLUMN audit_log.target_id IS '对象标识';
COMMENT ON COLUMN audit_log.detail IS '变更摘要（前后关键值，不含密钥明文）';
COMMENT ON COLUMN audit_log.ip IS '来源 IP（优先 X-Forwarded-For 首地址）';
COMMENT ON COLUMN audit_log.success IS '是否成功 - 1=成功 0=失败';

-- V2.3.0 B3（原 V2 迁移）：用户级设置表（对话压缩等个人偏好）
CREATE TABLE IF NOT EXISTS sys_user_setting (
    user_id      BIGINT       PRIMARY KEY,
    settings     TEXT         DEFAULT NULL,
    update_time  TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
-- settings JSON: {"autoCompact":true,"compactThreshold":8000,"compactKeepRecent":20}
COMMENT ON TABLE sys_user_setting IS '用户级设置表 - 对话压缩等个人偏好（JSON 文本）';

-- V2.9.0 R2 T2.4：工作流运行时留档双表（借鉴 ruoyi WorkflowRuntime/RuntimeNode 模式）
-- 工作流「定义」当前以 JSON 文件存放（database/workflows/），不入库；产品化画布待 spike 结论后另立迁移。
CREATE TABLE IF NOT EXISTS workflow_runtime (
    id            BIGSERIAL       PRIMARY KEY,
    workflow_id   VARCHAR(128)    NOT NULL,
    run_id        VARCHAR(64)     DEFAULT NULL,
    status        VARCHAR(20)     NOT NULL DEFAULT 'running',
    input_json    TEXT            DEFAULT NULL,
    output_json   TEXT            DEFAULT NULL,
    error_msg     TEXT            DEFAULT NULL,
    start_time    TIMESTAMP       DEFAULT NULL,
    end_time      TIMESTAMP       DEFAULT NULL,
    duration_ms   BIGINT          DEFAULT NULL,
    triggered_by  BIGINT          DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE workflow_runtime IS '工作流运行时留档表（V2.9.0 R2）：每次执行一行';
COMMENT ON COLUMN workflow_runtime.workflow_id IS '工作流定义 ID（database/workflows/{id}.json）';
COMMENT ON COLUMN workflow_runtime.run_id IS '轮次 runId（V2.12.0 R2）：工作流 SSE / 调度触发的统一 trace 标识，与 task_runtime.run_id 同值；可为 NULL';
COMMENT ON COLUMN workflow_runtime.status IS '执行状态 - running/success/failed';
COMMENT ON COLUMN workflow_runtime.triggered_by IS '触发用户 ID（P0/mid-06：NULL=历史遗留，仅 ADMIN 可见）';
COMMENT ON COLUMN workflow_runtime.input_json IS '运行输入 JSON';
COMMENT ON COLUMN workflow_runtime.output_json IS '最终输出 JSON（end 前最后一个产出节点结果）';
COMMENT ON COLUMN workflow_runtime.error_msg IS '失败原因（success 时为 NULL）';
COMMENT ON COLUMN workflow_runtime.duration_ms IS '总耗时（毫秒）';

CREATE TABLE IF NOT EXISTS workflow_runtime_node (
    id            BIGSERIAL       PRIMARY KEY,
    runtime_id    BIGINT          NOT NULL,
    node_id       VARCHAR(128)    NOT NULL,
    node_type     VARCHAR(32)     NOT NULL,
    status        VARCHAR(20)     NOT NULL DEFAULT 'success',
    input_json    TEXT            DEFAULT NULL,
    output_json   TEXT            DEFAULT NULL,
    error_msg     TEXT            DEFAULT NULL,
    start_time    TIMESTAMP       DEFAULT NULL,
    end_time      TIMESTAMP       DEFAULT NULL,
    duration_ms   BIGINT          DEFAULT NULL
);
COMMENT ON TABLE workflow_runtime_node IS '工作流运行时逐节点留档表（V2.9.0 R2）：每节点一行';
COMMENT ON COLUMN workflow_runtime_node.runtime_id IS '关联 workflow_runtime.id';
COMMENT ON COLUMN workflow_runtime_node.node_id IS '节点 ID（定义内唯一）';
COMMENT ON COLUMN workflow_runtime_node.node_type IS '节点类型 - start/llm/knowledgeRetrieval/end';
COMMENT ON COLUMN workflow_runtime_node.status IS '节点状态 - success/failed';
COMMENT ON COLUMN workflow_runtime_node.input_json IS '节点输入快照 JSON';
COMMENT ON COLUMN workflow_runtime_node.output_json IS '节点输出快照 JSON（截断 2000）';

CREATE INDEX IF NOT EXISTS idx_wfr_workflow ON workflow_runtime(workflow_id);
CREATE INDEX IF NOT EXISTS idx_workflow_runtime_run_id ON workflow_runtime(run_id);
CREATE INDEX IF NOT EXISTS idx_wfrn_runtime ON workflow_runtime_node(runtime_id);

-- ==========================================
-- 18a. 工作流定义表 (workflow_definition)（V2.22.0 R-A，与迁移 V23 双轨同步）
-- ==========================================
CREATE TABLE IF NOT EXISTS workflow_definition (
    id            VARCHAR(128)    PRIMARY KEY,
    name          VARCHAR(256)    NOT NULL,
    graph_json    TEXT            NOT NULL,
    enabled       INT             NOT NULL DEFAULT 1,
    version       INT             NOT NULL DEFAULT 1,
    creator_id    VARCHAR(64)     DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE workflow_definition IS '工作流定义表（V2.22.0 R-A）：定义迁库，graph_json 为 WorkflowGraph JSON';
COMMENT ON COLUMN workflow_definition.id IS '定义 ID（原文件名去扩展名；JSON 内 id 需一致，保存时校验）';
COMMENT ON COLUMN workflow_definition.name IS '定义名称（冗余自 JSON.name，列表展示用）';
COMMENT ON COLUMN workflow_definition.graph_json IS '完整 WorkflowGraph JSON（nodes/edges 结构校验在服务层执行）';
COMMENT ON COLUMN workflow_definition.enabled IS '是否启用 - 1=启用 0=禁用（禁用后 registry 不加载，运行/调度受理失败）';
COMMENT ON COLUMN workflow_definition.version IS '定义版本号（保存即 +1；R3.5 企业化版本快照的前置列，本版不实现快照）';
COMMENT ON COLUMN workflow_definition.creator_id IS '创建人（用户名；迁移导入行为 system）';

-- 存量导入（幂等：ON CONFLICT DO NOTHING；导入者记 system；JSON 与 database/workflows/*.json 逐字一致）
INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-linear', '线性直答（start → llm → end）',
'{
  "id": "demo-linear",
  "name": "线性直答（start → llm → end）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "answer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "请用一句话回答：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "answer" },
    { "source": "answer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-branch', '条件分支示例（按意图路由：知识问答 or 直答）',
'{
  "id": "demo-branch",
  "name": "条件分支示例（按意图路由：知识问答 or 直答）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "retrieve", "type": "knowledgeRetrieval", "outputKey": "knowledge",
      "config": { "query": "{{query}}", "topK": 3 } },
    { "id": "ragAnswer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "基于以下资料回答：\n{{knowledge.summary}}\n问题：{{query}}" } },
    { "id": "directAnswer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "请直接回答：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "retrieve" },
    { "source": "retrieve", "target": "ragAnswer", "condition": "{{knowledge.hitCount}} != ''0''" },
    { "source": "retrieve", "target": "directAnswer", "condition": "{{knowledge.hitCount}} == ''0''" },
    { "source": "ragAnswer", "target": "end" },
    { "source": "directAnswer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-rag-answer', '检索增强问答（start → knowledgeRetrieval → llm → end）',
'{
  "id": "demo-rag-answer",
  "name": "检索增强问答（start → knowledgeRetrieval → llm → end）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "retrieve", "type": "knowledgeRetrieval", "outputKey": "knowledge",
      "config": { "query": "{{query}}", "topK": 3 } },
    { "id": "answer", "type": "llm", "outputKey": "answer",
      "config": {
        "prompt": "基于以下资料回答问题，资料不足时如实说明。\n资料：\n{{knowledge.summary}}\n\n问题：{{query}}",
        "systemPrompt": "你是格物平台的严谨问答助手。"
      } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "retrieve" },
    { "source": "retrieve", "target": "answer" },
    { "source": "answer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-tool', '工具节点示例（计算器 + LLM 摘要）',
'{
  "id": "demo-tool",
  "name": "工具节点示例（计算器 + LLM 摘要）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "calc", "type": "tool", "outputKey": "calcResult",
      "config": { "toolName": "calculator",
                  "args": { "arg0": "{{query}}" } } },
    { "id": "summarize", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "计算结果如下：{{calcResult}}\n\n请用一句话向用户解释这个结果。原始问题：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "calc" },
    { "source": "calc", "target": "summarize" },
    { "source": "summarize", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;


-- ==========================================
-- 19. 长期记忆条目表 (memory_entry)（V2.11.0 R4，与迁移 V8 双轨同步）
-- ==========================================
-- category: fact|preference|decision；source: auto|manual（auto=会话结束 LLM 抽取，本批次预留）
-- embedding: 无 typmod vector（V2.17.x/C8 维度自由）可为 NULL（pending/failed）；dimension=产出向量维度
CREATE TABLE IF NOT EXISTS memory_entry (
    id               BIGSERIAL      PRIMARY KEY,
    user_id          BIGINT         NOT NULL,
    agent_id         VARCHAR(128)   DEFAULT NULL,
    content          TEXT           NOT NULL,
    category         VARCHAR(20)    NOT NULL DEFAULT 'fact',
    source           VARCHAR(20)    NOT NULL DEFAULT 'manual',
    session_id       VARCHAR(64)    DEFAULT NULL,
    embedding        vector         DEFAULT NULL,  -- V2.17.x/C8：无 typmod 维度自由（完整拆表挂触发条件）
    dimension        INT            DEFAULT NULL,  -- 向量维度（检索按 query 维度过滤防混维比较）
    embedding_status VARCHAR(20)    NOT NULL DEFAULT 'pending',
    enabled          INT            NOT NULL DEFAULT 1,
    protected        INT            NOT NULL DEFAULT 0,  -- V2.17.x/M-8：防投毒保护位（manual=1 受保护，auto 沉淀禁止改写/删除）
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE memory_entry IS '长期记忆条目表（V2.11.0 R4）：事实/偏好/决策，用户维度跨会话注入';
COMMENT ON COLUMN memory_entry.category IS '记忆类别 - fact|preference|decision';
COMMENT ON COLUMN memory_entry.source IS '来源 - manual|auto（auto 本批次预留）';
COMMENT ON COLUMN memory_entry.embedding_status IS '向量状态 - pending|done|failed';
COMMENT ON COLUMN memory_entry.protected IS '防投毒保护位（feat-03/M-8 两档信任）：1=manual 受保护，auto 沉淀禁止改写/删除';

CREATE INDEX IF NOT EXISTS idx_memory_entry_user ON memory_entry(user_id);
CREATE INDEX IF NOT EXISTS idx_memory_entry_user_enabled ON memory_entry(user_id, enabled);

-- ==========================================
-- V2.23.0 MA1/MA2：记忆管线 origin 闭集 + episodic 候选暂存层（对标 OpenClaw memory-core provenance）
--   origin：manual（用户亲手写）| agent（模型自用户内容推导）| untrusted（外部内容推导）| system（运行时指令，结构性禁止沉淀）
--   分类保守原则：来源不明按 untrusted 处理，绝不默认 agent；cron/子Agent 会话产物 origin 结构性不得为 manual
--   注入上下文时带来源标注（[手动]/[自动沉淀·日期]/[外部·待验证]）
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS origin VARCHAR(20) NOT NULL DEFAULT 'manual';
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS supersession_key VARCHAR(128) DEFAULT NULL;
COMMENT ON COLUMN memory_entry.origin IS '来源闭集（V2.23.0 MA1）- manual|agent|untrusted|system';
COMMENT ON COLUMN memory_entry.supersession_key IS '替代锚（V2.23.0 MA5）：主题归一化键，新观察替代旧事实而非堆积；NULL=不参与替代';
CREATE INDEX IF NOT EXISTS idx_memory_entry_user_origin ON memory_entry(user_id, origin);

CREATE TABLE IF NOT EXISTS memory_candidate (
    id               BIGSERIAL      PRIMARY KEY,
    user_id          BIGINT         NOT NULL,
    agent_id         VARCHAR(128)   DEFAULT NULL,
    session_id       VARCHAR(64)    DEFAULT NULL,
    session_kind     VARCHAR(20)    NOT NULL DEFAULT 'interactive',
    origin           VARCHAR(20)    NOT NULL DEFAULT 'agent',
    content          TEXT           NOT NULL,
    category         VARCHAR(20)    NOT NULL DEFAULT 'fact',
    supersession_key VARCHAR(128)   DEFAULT NULL,
    status           VARCHAR(20)    NOT NULL DEFAULT 'pending',
    promote_entry_id BIGINT         DEFAULT NULL,
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE memory_candidate IS '记忆候选暂存（V2.23.0 MA2）：episodic 收集层，后台 consolidation 唯一消费方；session-kind 门控在写入端即拦截 cron/subagent';
CREATE INDEX IF NOT EXISTS idx_memory_candidate_pending ON memory_candidate(user_id, status);

-- ==========================================
-- V2.11.0 R1 T1.1：通用任务运行时表（以 workflow_runtime 为地基抽象，承载子 Agent / 工作流两类运行的留档与状态机）
-- 取舍记录（V2.11.0-PLAN R1）：不引消息队列——进程内线程池 + 表留档够用；同步派发保持默认语义。
-- 状态机：queued → running → completed/failed（终态不可再迁移）；queued/running 可 cancelled（R2 调度器预留）。
-- 注意：本表与 V6 workflow_runtime 的差异——workflow_runtime 记录工作流引擎自身执行轨迹，
-- task_runtime 是跨任务类型的通用受理/认领视图（异步派发 runId 串联生命周期事件与留档）。

CREATE TABLE IF NOT EXISTS task_runtime (
    id                BIGSERIAL       PRIMARY KEY,
    run_id            VARCHAR(64)     NOT NULL,
    task_type         VARCHAR(20)     NOT NULL DEFAULT 'subagent',
    status            VARCHAR(20)     NOT NULL DEFAULT 'queued',
    payload_digest    TEXT            DEFAULT NULL,
    result_digest     TEXT            DEFAULT NULL,
    parent_session_id VARCHAR(64)     DEFAULT NULL,
    worker_agent_id   VARCHAR(64)     DEFAULT NULL,
    started_at        TIMESTAMP       DEFAULT NULL,
    ended_at          TIMESTAMP       DEFAULT NULL,
    duration_ms       BIGINT          DEFAULT NULL,
    error_msg         TEXT            DEFAULT NULL,
    idempotency_key   VARCHAR(128)    DEFAULT NULL,
    create_time       TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE task_runtime IS '通用任务运行时表（V2.11.0 R1 T1.1）：子 Agent / 工作流运行的受理留档与状态机';
COMMENT ON COLUMN task_runtime.run_id IS '运行标识（UUID）：agent_dispatch async=true 返回给父 Agent 的认领句柄，生命周期事件同 runId 串联';
COMMENT ON COLUMN task_runtime.task_type IS '任务类型 - subagent:子 Agent 派发/workflow:工作流运行（R2 调度器复用）';
COMMENT ON COLUMN task_runtime.status IS '任务状态 - queued:排队中/running:执行中/completed:已完成/failed:已失败/cancelled:已取消';
COMMENT ON COLUMN task_runtime.payload_digest IS '任务载荷摘要（task 截断 2000）';
COMMENT ON COLUMN task_runtime.result_digest IS '结果摘要（子 Agent finalAnswer 截断 2000，completed 时写入）';
COMMENT ON COLUMN task_runtime.parent_session_id IS '发起派发的父会话 ID（树形关联）';
COMMENT ON COLUMN task_runtime.worker_agent_id IS 'worker Agent 标识（task_type=subagent 时非空）';
COMMENT ON COLUMN task_runtime.started_at IS '执行开始时间（queued→running 迁移时写入）';
COMMENT ON COLUMN task_runtime.ended_at IS '终态时间（completed/failed/cancelled 时写入）';
COMMENT ON COLUMN task_runtime.duration_ms IS '执行耗时（毫秒，ended_at - started_at）';
COMMENT ON COLUMN task_runtime.error_msg IS '失败原因（failed 时写入；重启恢复统一标记 server restart；执行超时统一标记 exec timeout，V2.12.1 T3）';
COMMENT ON COLUMN task_runtime.idempotency_key IS '幂等键（V2.12.1 T1）：调度触发确定性键 schedule:{id}:{tick毫秒}，重试加 :attempt-N 后缀；NULL=无幂等保护（既有行为零改变）';

-- 认领查询主键（runId 全局唯一）
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_runtime_run_id ON task_runtime(run_id);
-- V2.12.1 T1：调度触发幂等去重（仅非 NULL 幂等键参与唯一约束，NULL 行互不冲突）
CREATE UNIQUE INDEX IF NOT EXISTS uk_task_runtime_idempotency ON task_runtime(idempotency_key) WHERE idempotency_key IS NOT NULL;
-- T1.4 重启恢复扫描：status=running
CREATE INDEX IF NOT EXISTS idx_task_runtime_status ON task_runtime(status);
CREATE INDEX IF NOT EXISTS idx_task_runtime_parent_session ON task_runtime(parent_session_id);

-- ==========================================
-- 20. 定时调度表 (schedule)（V2.11.0 R2 T2.1，与迁移 V9 双轨同步）
-- ==========================================
-- cron（Spring CronExpression，6 位秒开头）/ 固定间隔秒数二选一；
-- 载荷绑定工作流运行（workflow_run）或 Agent 消息（agent_message，本批次仅预留枚举）；
-- 每次触发写 task_runtime 一行留档（T2.3，parent_session_id='schedule:{id}' 关联）。
CREATE TABLE IF NOT EXISTS schedule (
    id               BIGSERIAL      PRIMARY KEY,
    name             VARCHAR(128)   NOT NULL,
    cron             VARCHAR(64)    DEFAULT NULL,
    interval_seconds BIGINT         DEFAULT NULL,
    payload_type     VARCHAR(20)    NOT NULL DEFAULT 'workflow_run',
    payload_ref      TEXT           NOT NULL,
    enabled          INT            NOT NULL DEFAULT 1,
    last_run_at      TIMESTAMP      DEFAULT NULL,
    next_run_at      TIMESTAMP      DEFAULT NULL,
    creator_id       VARCHAR(64)    DEFAULT NULL,
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE schedule IS '定时调度表（V2.11.0 R2 T2.1）：cron/固定间隔二选一，绑定工作流运行或 Agent 消息载荷';
COMMENT ON COLUMN schedule.cron IS 'cron 表达式（Spring CronExpression，6 位秒开头）；与 interval_seconds 二选一';
COMMENT ON COLUMN schedule.interval_seconds IS '固定间隔秒数；与 cron 二选一（两字段必须恰好填一个）';
COMMENT ON COLUMN schedule.payload_type IS '载荷类型 - workflow_run:运行工作流/agent_message:Agent 消息（本批次仅预留枚举）';
COMMENT ON COLUMN schedule.payload_ref IS '载荷引用 - workflow_run 时为工作流 id；agent_message 时为 agent+message JSON';
COMMENT ON COLUMN schedule.enabled IS '是否启用 - 1=启用 0=禁用（禁用时 next_run_at 置空）';
COMMENT ON COLUMN schedule.last_run_at IS '最近一次触发时间';
COMMENT ON COLUMN schedule.next_run_at IS '下次触发时间（每次触发后与启动时重算）';
COMMENT ON COLUMN schedule.creator_id IS '创建人（用户名）';

CREATE INDEX IF NOT EXISTS idx_schedule_enabled_next ON schedule(enabled, next_run_at);

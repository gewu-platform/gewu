-- V15：知识库多库隔离（V2.14.0 R1/R3）
-- 背景：此前为单层知识库——knowledge_document 无库外键，唯一隐式库 "default" =
--       全库未删除文档集合（KnowledgeBaseService.resolveLibraryDocumentIds 聚合）。
--       本迁移引入真实库实体 knowledge_library，文档挂库，检索显式按库过滤。
-- 语义切换红线：未传库列表 = 不注入（空集），不再退化为全库检索。
-- 兼容：默认库固定业务键 'default'——存量 Agent config.knowledgeBaseIds=["default"]
--       与存量调用（search 缺省）无需变更；存量文档回填默认库。

-- 1) 库实体表（id 为 TEXT 业务键：默认库 'default'、评测库 'evals' 为固定 seed 键，
--    用户建库用 UUID，避免 Long 自增 ID 与既有 JSON 配置里的字符串库 ID 不兼容）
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

-- 2) seed 先行（⚠️ 实施校准 2026-12-08 冒烟修复：FK 校验依赖 'default' 行存在，
--    原顺序 seed 在 ADD CONSTRAINT 之后，全新库上存量文档回填 'default' 后加 FK 必然违反约束）
INSERT INTO knowledge_library (id, name, description, is_default, created_by)
SELECT 'default', '默认知识库', '系统默认知识库（V2.14.0 seed）：承接存量文档与未指定库的上传', 1, 'system'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_library WHERE id = 'default');

INSERT INTO knowledge_library (id, name, description, is_default, created_by)
SELECT 'evals', '评测知识库', '评测体系专用（V2.14.0 R4）：database/evals/corpus 语料导入，检索评测/回答评测/judge 语境固定限定本库', 0, 'system'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_library WHERE id = 'evals');

-- 3) 文档挂库：存量回填默认库
ALTER TABLE knowledge_document ADD COLUMN IF NOT EXISTS kb_id TEXT;
UPDATE knowledge_document SET kb_id = 'default' WHERE kb_id IS NULL;
-- 存量数据回填完成后再加 NOT NULL + 外键（幂等：重复执行时列已存在且已回填）
ALTER TABLE knowledge_document ALTER COLUMN kb_id SET NOT NULL;
ALTER TABLE knowledge_document DROP CONSTRAINT IF EXISTS fk_knowledge_document_library;
ALTER TABLE knowledge_document ADD CONSTRAINT fk_knowledge_document_library
    FOREIGN KEY (kb_id) REFERENCES knowledge_library(id);

CREATE INDEX IF NOT EXISTS idx_knowledge_document_kb_id ON knowledge_document(kb_id);

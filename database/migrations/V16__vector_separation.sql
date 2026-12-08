-- V16：向量存储分离 + 库级 embedding（V2.15.0 R1/R2）
-- 背景：document_chunk.embedding 为固定 vector(1024) 单列 + HNSW 索引——pgvector HNSW
--       要求固定维度，库级不同向量模型（多维度并存）在单列上无解（切维度需 ALTER + 全量重嵌入）。
--       本迁移将向量剥离为独立向量表 document_chunk_vector（embedding 无固定维度 typmod），
--       不同维度向量天然共存；knowledge_library 增 embedding_provider_id 实现库级向量模型绑定。
-- 兼容：document_chunk.embedding / dimension 列本迁移保留不删（双轨迁移纪律，双写期结束后
--       V17 再清理）；存量向量逐行搬入向量表（library_id 取文档挂库、dimension 取原列、
--       model_id 标记 'legacy-global' 表示由迁移前全局 embedding 模型生成）。
-- 索引（⚠️ T1.3 两轮实施校准 2026-12-08）：分维度**表达式部分 HNSW 索引**
--       ((embedding::vector(N)) vector_cosine_ops WHERE dimension = N)——pgvector HNSW
--       裸列索引要求固定维度 typmod，无固定维度列必须走表达式形式；检索 SQL 必须携带
--       完全相同的表达式 + dimension = ? 谓词，否则计划器无法证明蕴含、索引静默退化
--       为顺序扫描。新维度出现时需补建对应部分索引（DO 块按库内实际维度动态生成，幂等；
--       游标未关闭时不能同会话 CREATE INDEX 同表，须先收集维度数组再建）。

-- 1) 库级 embedding 绑定：可空 = 走全局默认 embedding（向后兼容零强制）
ALTER TABLE knowledge_library ADD COLUMN IF NOT EXISTS embedding_provider_id BIGINT;
COMMENT ON COLUMN knowledge_library.embedding_provider_id IS
    '库级向量模型绑定（V2.15.0 R2）：指向 llm_provider(id) 且 provider_type=embedding；NULL=全局默认。维度随库钉死，切换模型需整库重嵌入';

-- 供应商删除时绑定置空（回退全局默认），不阻塞供应商生命周期
ALTER TABLE knowledge_library DROP CONSTRAINT IF EXISTS fk_knowledge_library_embedding_provider;
ALTER TABLE knowledge_library ADD CONSTRAINT fk_knowledge_library_embedding_provider
    FOREIGN KEY (embedding_provider_id) REFERENCES llm_provider(id) ON DELETE SET NULL;

-- 2) 独立向量表：embedding 无固定维度 typmod（多维度并存的前提）
CREATE TABLE IF NOT EXISTS document_chunk_vector (
    id          BIGSERIAL       PRIMARY KEY,
    chunk_id    BIGINT          NOT NULL REFERENCES document_chunk(id) ON DELETE CASCADE,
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

-- 3) 分维度部分 HNSW 索引：按库内实际出现的维度逐个建（幂等：已存在跳过）。
--    检索 SQL 必须显式携带 dimension = ? 谓词，否则计划器无法证明谓词蕴含、索引失效。
--    ⚠️ 实施校准（2026-12-08 Docker 冒烟修复）：FOR-IN 游标在目标表上未关闭时，
--    同会话 CREATE INDEX 同一张表报 "being used by active queries in this session"——
--    先把维度收集进数组（游标随即关闭），再逐个建索引。
--    ⚠️ 实施校准 2（2026-12-08 Docker 冒烟修复）：pgvector HNSW 要求列有固定维度 typmod，
--    而本表 embedding 刻意无固定维度（多维度并存前提）——裸列索引报 "column does not have
--    dimensions"。改用表达式部分索引：(embedding::vector(N)) —— typmod 写死在表达式中，
--    无固定维度列依然可参与 HNSW（pgvector ≥0.6 支持）;检索 SQL 必须携带完全相同的
--    表达式 embedding::vector(?N)（typmod 字面量，不可参数化）。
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

-- 4) 存量向量搬移：逐行带入 library_id / dimension / model_id（幂等：已有向量行的 chunk 跳过）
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

-- 搬移后若出现新维度（原列维度不在索引清单内），补建对应部分 HNSW
-- （同样先收集数组再建索引，理由同上）
DO $$
DECLARE
    dims INT[];
    dim INT;
    idx_name TEXT;
BEGIN
    SELECT COALESCE(array_agg(d), '{}') INTO dims FROM (
        SELECT DISTINCT dimension AS d FROM document_chunk_vector WHERE dimension IS NOT NULL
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

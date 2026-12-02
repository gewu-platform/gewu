-- V13：embedding 通用化改造（V2.13.0 R2/T2.3 A+B 方案）
-- 背景：原 embedding 列 vector(2048) NOT NULL 与火山专用模型绑死——供应商切换需要
-- 同步 ALTER 维度，且 embedding 失败会阻塞整个入库链路（BM25 tokens 也落不了库）。
-- 改动：
--   1) embedding 列改可空：embedding 失败时降级为 bm25-only 入库（检索侧 NULL 向量
--      自然被相似度比较过滤，bm25 路不受影响）；
--   2) 维度 2048 → 1024：对齐 BAAI/bge-m3（硅基流动/OpenAI 兼容协议），旧 2048 向量
--      本就因火山 key 失效全部失败态，清空重灌零成本；
--   3) 部分索引：仅对有向量的行建 HNSW（bm25-only 行不占索引空间）。
-- 前置：迁移前需清空 document_chunk（旧向量 2048 维与新维度不兼容，且当前库内
-- chunks 均为失败态残留），由应用侧迁移前清理或人工执行 TRUNCATE。

-- 清空旧 chunk（旧维度向量与新口径不兼容，重灌零成本——当前均为失败态残留）
TRUNCATE TABLE document_chunk;

-- 维度切换 + 可空
ALTER TABLE document_chunk ALTER COLUMN embedding DROP NOT NULL;
ALTER TABLE document_chunk ALTER COLUMN embedding TYPE vector(1024);

-- 部分索引：仅对有向量的行建 HNSW（bm25-only 行不占索引）
DROP INDEX IF EXISTS idx_document_chunk_embedding;
CREATE INDEX IF NOT EXISTS idx_chunk_embedding_hnsw
    ON document_chunk USING hnsw (embedding vector_cosine_ops)
    WHERE embedding IS NOT NULL;

-- V21: memory_entry 向量维度自由（P2/low-01 C8 轻量版）
-- 背景：embedding 固定 vector(2048) 焊死维度——激活 embedding 模型换成非 2048 维时，
--       异步重算 CAST 直接报错，记忆向量检索路静默死亡（仅剩关键词路）。
-- 取舍（轻量版 vs 完整版）：长期记忆表规模小（无 HNSW 需求），不照搬 V2.15.0 拆表——
--   列放宽为无 typmod 的 vector（pgvector 允许，代价仅是不能建维度索引）+ dimension 列过滤，
--   维度自由达成；完整拆表挂触发条件（记忆条目规模上涨/多模型并存需求，见 ROADMAP 决策记录）。
-- 语义：dimension = 产出该向量的模型维度（检索按当前 query 维度过滤，防混维比较报错）；
--   维度切换（模型更换）时旧维度向量不可比较——存量向量清空标 pending，启动恢复自动重算。

ALTER TABLE memory_entry ALTER COLUMN embedding TYPE vector;
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS dimension INT DEFAULT NULL;
COMMENT ON COLUMN memory_entry.embedding IS '记忆向量（无 typmod，维度自由；完整版拆表挂触发条件见 ROADMAP）';
COMMENT ON COLUMN memory_entry.dimension IS '向量维度（产出该向量的 embedding 模型维度；检索按 query 维度过滤）';

-- 维度切换语义：清空存量向量标 pending（启动恢复重算）——旧维度向量与新 query 混维比较会直接报错
UPDATE memory_entry
SET embedding = NULL, dimension = NULL, embedding_status = 'pending', update_time = CURRENT_TIMESTAMP
WHERE embedding IS NOT NULL;

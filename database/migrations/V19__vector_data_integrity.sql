-- V19: 向量数据完整性（P1/mid-03）
-- ① document_chunk_vector 唯一约束 (chunk_id, model_id)——同一 chunk 同一模型只允许一行向量，
--   防整库重嵌入（LibraryReEmbeddingService）在幂等判定非全量/并发重试时重复插入；
--   既有重复行先清理（保留每组最小 id，与「首次写入」语义一致）。
-- ② 清理后加唯一索引（CONCURRENTLY 不在事务中可用，迁移走普通索引——表量级可控；
--   ON CONFLICT (chunk_id, model_id) 依赖此唯一索引）

-- 1) 清理历史重复向量（同 chunk 同 model 保留最小 id）
DELETE FROM document_chunk_vector v
USING (
    SELECT chunk_id, model_id, MIN(id) AS keep_id
    FROM document_chunk_vector
    GROUP BY chunk_id, model_id
    HAVING COUNT(*) > 1
) dup
WHERE v.chunk_id = dup.chunk_id
  AND v.model_id = dup.model_id
  AND v.id <> dup.keep_id;

-- 2) 唯一索引（INSERT ... ON CONFLICT (chunk_id, model_id) 的冲突目标）
CREATE UNIQUE INDEX IF NOT EXISTS uk_chunk_vector_chunk_model
    ON document_chunk_vector (chunk_id, model_id);
COMMENT ON INDEX uk_chunk_vector_chunk_model IS
    'P1/mid-03：同 chunk 同模型向量唯一——重嵌入/重试幂等的 DB 层保证（冲突改走 ON CONFLICT DO UPDATE）';

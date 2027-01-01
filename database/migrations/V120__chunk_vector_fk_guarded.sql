-- V120：document_chunk_vector -> document_chunk FK 幂等补建（enterprise V120 区）
-- 背景：V13 的 TRUNCATE document_chunk 在全新库上要求 document_chunk 无引用方；
--   init.sql 原内联 FK 会让全新部署的首次迁移崩溃（2027-01-01 容器化部署实证）。
-- 方案：FK 从 init.sql 移入本迁移，幂等创建——
--   存量库（init.sql 已建 FK 或历史无 FK）零影响；全新库在 V13 TRUNCATE 之后再挂 FK。
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1
    FROM pg_constraint c
    JOIN pg_class t ON c.conrelid = t.oid
    JOIN pg_class r ON c.confrelid = r.oid
    WHERE t.relname = 'document_chunk_vector'
      AND r.relname = 'document_chunk'
      AND c.contype = 'f'
  ) THEN
    ALTER TABLE document_chunk_vector
      ADD CONSTRAINT fk_document_chunk_vector_chunk
      FOREIGN KEY (chunk_id) REFERENCES document_chunk(id) ON DELETE CASCADE;
  END IF;
END $$;

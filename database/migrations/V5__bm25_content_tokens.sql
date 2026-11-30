-- V2.9.0 R1 T1.1：BM25 关键词召回
-- 中文分词在应用层（jieba-analysis）完成后写入 content_tokens，
-- PostgreSQL 侧用 simple 配置构建 tsvector，无需安装中文分词扩展。
-- 说明：历史 chunk 的 content_tokens 为 NULL，需重新上传文档或后台重索引后才能被 BM25 命中。
ALTER TABLE document_chunk ADD COLUMN IF NOT EXISTS content_tokens TEXT;

COMMENT ON COLUMN document_chunk.content_tokens IS 'V2.9.0 R1: jieba 分词后的文本（空格分隔），供 to_tsvector(simple) 全文检索';

CREATE INDEX IF NOT EXISTS idx_chunk_tsv ON document_chunk USING GIN (to_tsvector('simple', content_tokens));

-- V2.13.2：RAG 证据持久化——assistant 消息落库时携带 evidence（JSON 数组）
-- 修复：evidence 此前只在 SSE 流中透出，刷新后历史 API 无证据，右栏显示「暂无溯源数据」
ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS evidence JSONB DEFAULT NULL;
COMMENT ON COLUMN chat_message.evidence IS 'RAG 检索证据（JSON 数组：chunkId/documentId/docName/quote/score/rerankScore/chunkIndex）';

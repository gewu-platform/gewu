-- V2.22.2：用户消息文档附件名持久化——气泡刷新后仍显示附件 chips（前端 docNames 渲染）
-- image_urls 已有先例（jsonb 数组）；doc_names 同构存文件名数组
ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS doc_names jsonb;

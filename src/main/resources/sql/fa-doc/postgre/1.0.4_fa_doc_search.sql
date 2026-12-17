-- ------------------------- info -------------------------
-- @@ver: 1_000_004
-- @@info: 为当前章节详情增加搜索纯文本
-- ------------------------- info -------------------------

ALTER TABLE dm_doc_chapter_detail ADD COLUMN IF NOT EXISTS plain_text TEXT;
COMMENT ON COLUMN dm_doc_chapter_detail.plain_text IS '正文纯文本';

-- ------------------------- info -------------------------
-- @@ver: 1_000_004
-- @@info: 为当前章节详情增加搜索纯文本
-- ------------------------- info -------------------------

SET @sql := IF(
    (SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dm_doc_chapter_detail' AND COLUMN_NAME = 'plain_text') = 0,
    'ALTER TABLE dm_doc_chapter_detail ADD COLUMN plain_text LONGTEXT COMMENT ''正文纯文本''',
    'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

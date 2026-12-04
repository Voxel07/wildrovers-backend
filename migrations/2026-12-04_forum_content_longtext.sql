-- MariaDB. Safe to rerun. Run before deploying; production only validates the schema.
-- Select the application database first (USE <db>): the ALTER then fails loudly instead of
-- silently doing nothing when no database is selected.
-- FORUM_ANSWERS.content was VARCHAR(255) until the entity switched to LONGTEXT, and schema
-- update never changes an existing column's type. Answers with an image then exceeded
-- 255 characters and failed with "Data too long for column 'content'".
-- FORUM_POSTS.content is checked too in case that table predates its LONGTEXT mapping.

SET @wrw_forum_content_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'FORUM_ANSWERS'
      AND COLUMN_NAME = 'content' AND DATA_TYPE = 'longtext'
), 'DO 0', 'ALTER TABLE FORUM_ANSWERS MODIFY COLUMN content LONGTEXT NULL');
EXECUTE IMMEDIATE @wrw_forum_content_ddl;

SET @wrw_forum_content_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'FORUM_POSTS'
      AND COLUMN_NAME = 'content' AND DATA_TYPE = 'longtext'
), 'DO 0', 'ALTER TABLE FORUM_POSTS MODIFY COLUMN content LONGTEXT NULL');
EXECUTE IMMEDIATE @wrw_forum_content_ddl;

SET @wrw_forum_content_ddl = NULL;

-- Both rows must show longtext.
SELECT DATABASE() AS db, TABLE_NAME, COLUMN_NAME, COLUMN_TYPE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN ('FORUM_ANSWERS', 'FORUM_POSTS')
  AND COLUMN_NAME = 'content';

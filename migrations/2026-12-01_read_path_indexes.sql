-- MariaDB. Safe to rerun. Production schema validation does not create indexes.
-- Run after the earlier migrations that create these tables and columns.
-- Reuse BTREE indexes with the required leading columns, even under a different name.
-- A reserved name with an incompatible definition still fails the ALTER TABLE.

-- Exact-title forum lookup runs a page query and a count with this predicate.
SET @wrw_read_path_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'FORUM_POSTS'
      AND INDEX_TYPE = 'BTREE' AND SUB_PART IS NULL
      AND SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'title'
), 'DO 0', 'ALTER TABLE FORUM_POSTS ADD INDEX IDX_FORUM_POSTS_TITLE (title)');
EXECUTE IMMEDIATE @wrw_read_path_ddl;

-- Topic listing within a category in creation order.
SET @wrw_read_path_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'FORUM_TOPIC'
      AND INDEX_TYPE = 'BTREE' AND SUB_PART IS NULL
      AND ((SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'category_id')
        OR (SEQ_IN_INDEX = 2 AND COLUMN_NAME = 'creationDate')
        OR (SEQ_IN_INDEX = 3 AND COLUMN_NAME = 'id'))
    GROUP BY INDEX_NAME
    HAVING COUNT(*) = 3
       AND COUNT(DISTINCT CASE WHEN SEQ_IN_INDEX > 1 THEN COLLATION END) = 1
), 'DO 0', 'ALTER TABLE FORUM_TOPIC ADD INDEX IDX_FORUM_TOPIC_CATEGORY_CREATED (category_id, creationDate, id)');
EXECUTE IMMEDIATE @wrw_read_path_ddl;

-- Counts by event and status for the event summary response.
SET @wrw_read_path_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'EVENT_ATTENDANCES'
      AND INDEX_TYPE = 'BTREE' AND SUB_PART IS NULL
      AND ((SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'event_id')
        OR (SEQ_IN_INDEX = 2 AND COLUMN_NAME = 'status'))
    GROUP BY INDEX_NAME
    HAVING COUNT(*) = 2
), 'DO 0', 'ALTER TABLE EVENT_ATTENDANCES ADD INDEX IDX_EVENT_ATTENDANCES_EVENT_STATUS (event_id, status)');
EXECUTE IMMEDIATE @wrw_read_path_ddl;

-- Find pending calendar retries and notification fanout among completed records.
SET @wrw_read_path_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'EVENT'
      AND INDEX_TYPE = 'BTREE' AND SUB_PART IS NULL
      AND SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'calendar_sync_requested'
), 'DO 0', 'ALTER TABLE EVENT ADD INDEX IDX_EVENT_CALENDAR_SYNC (calendar_sync_requested)');
EXECUTE IMMEDIATE @wrw_read_path_ddl;

SET @wrw_read_path_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'NOTIFICATION_ITEM'
      AND INDEX_TYPE = 'BTREE' AND SUB_PART IS NULL
      AND SEQ_IN_INDEX = 1 AND COLUMN_NAME = 'email_fanout_at'
), 'DO 0', 'ALTER TABLE NOTIFICATION_ITEM ADD INDEX IDX_NOTIFICATION_ITEM_FANOUT (email_fanout_at)');
EXECUTE IMMEDIATE @wrw_read_path_ddl;

SET @wrw_read_path_ddl = NULL;

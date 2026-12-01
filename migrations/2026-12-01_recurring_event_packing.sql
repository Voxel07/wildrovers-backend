-- MariaDB. Apply after 2026-12-01_poll_closing_event_packing.sql and before deploying the backend.
SET @packing_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_CHECK' AND COLUMN_NAME = 'event_id'
), 'DO 0', 'ALTER TABLE PACKING_CHECK ADD COLUMN event_id BIGINT NULL');
EXECUTE IMMEDIATE @packing_ddl;

-- Existing checks belong to the event of the attached list.
UPDATE PACKING_CHECK c
JOIN PACKING_ENTRY i ON i.id = c.entry_id
JOIN PACKING_LIST l ON l.id = i.list_id
SET c.event_id = l.event_id
WHERE c.event_id IS NULL AND l.event_id IS NOT NULL;

SET @packing_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_CHECK'
      AND COLUMN_NAME = 'event_id' AND IS_NULLABLE = 'YES'
), 'ALTER TABLE PACKING_CHECK MODIFY COLUMN event_id BIGINT NOT NULL', 'DO 0');
EXECUTE IMMEDIATE @packing_ddl;

-- Keep entry_id first to support the existing foreign key from checks to entries.
SET @packing_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_CHECK'
      AND INDEX_NAME = 'uk_packing_check_event_entry_user_source'
), 'DO 0', 'ALTER TABLE PACKING_CHECK ADD UNIQUE KEY uk_packing_check_event_entry_user_source (entry_id, event_id, user_id, from_inventory)');
EXECUTE IMMEDIATE @packing_ddl;

-- Find the old unique key by definition so this also works with a Hibernate-generated name.
SELECT GROUP_CONCAT(CONCAT('DROP INDEX `', REPLACE(INDEX_NAME, '`', '``'), '`') SEPARATOR ', ')
INTO @packing_old_keys
FROM (
    SELECT INDEX_NAME FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_CHECK' AND NON_UNIQUE = 0
    GROUP BY INDEX_NAME
    HAVING GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) = 'entry_id,user_id,from_inventory'
) old_keys;
SET @packing_ddl = IF(@packing_old_keys IS NULL, 'DO 0', CONCAT('ALTER TABLE PACKING_CHECK ', @packing_old_keys));
EXECUTE IMMEDIATE @packing_ddl;

SET @packing_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_CHECK' AND COLUMN_NAME = 'event_id'
      AND REFERENCED_TABLE_NAME = 'EVENT' AND REFERENCED_COLUMN_NAME = 'id'
), 'DO 0', 'ALTER TABLE PACKING_CHECK ADD CONSTRAINT fk_packing_check_event FOREIGN KEY (event_id) REFERENCES EVENT(id) ON DELETE CASCADE');
EXECUTE IMMEDIATE @packing_ddl;

CREATE TABLE IF NOT EXISTS PACKING_OFFER (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    details VARCHAR(200) NULL,
    CONSTRAINT fk_packing_offer_event FOREIGN KEY (event_id) REFERENCES EVENT(id) ON DELETE CASCADE,
    CONSTRAINT fk_packing_offer_user FOREIGN KEY (user_id) REFERENCES `USER`(id) ON DELETE CASCADE
);

SET @packing_ddl = NULL;
SET @packing_old_keys = NULL;

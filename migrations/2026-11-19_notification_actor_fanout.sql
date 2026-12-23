-- MariaDB 10.5+. Safe to re-run. Production uses schema validation.
--
-- These two columns came with the backend of 2026-11-19 but had no migration, so a new server or an
-- old backup could not be brought up to date (2026-12-01_read_path_indexes.sql stopped at
-- email_fanout_at). A database that already runs a later backend has both.

ALTER TABLE NOTIFICATION_ITEM
    ADD COLUMN IF NOT EXISTS actor_user_id BIGINT NULL,      -- account that caused the item
    ADD COLUMN IF NOT EXISTS email_fanout_at BIGINT NULL;    -- epoch ms; NULL once the mails are queued

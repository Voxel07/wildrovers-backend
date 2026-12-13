-- Apply before deploying the backend. Production validates the database schema.
-- MariaDB 10.5+. Safe to re-run.
ALTER TABLE FORUM_POLLS ADD COLUMN IF NOT EXISTS max_votes INT NULL;
ALTER TABLE FORUM_POLLS ADD COLUMN IF NOT EXISTS link VARCHAR(2048) NULL;

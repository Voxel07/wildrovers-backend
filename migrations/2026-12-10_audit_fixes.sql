-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend with the audit fixes
-- (Java and Rust share this database and both expect these indexes).

-- Notification delivery jobs poll these columns every few seconds.
CREATE INDEX IF NOT EXISTS IDX_NOTIFICATION_RECEIPT_WEBHOOK_DUE
    ON NOTIFICATION_RECEIPT (webhook_requested, acknowledged_at, webhook_next_attempt_at);
CREATE INDEX IF NOT EXISTS IDX_NOTIFICATION_RECEIPT_EMAIL_DUE
    ON NOTIFICATION_RECEIPT (email_requested, acknowledged_at, email_next_attempt_at);
-- The nightly purge deletes old notification items by age.
CREATE INDEX IF NOT EXISTS IDX_NOTIFICATION_ITEM_OCCURRED ON NOTIFICATION_ITEM (occurred_at);

-- Unfiltered forum feed (GET /forum/post without topic) orders by creation date.
CREATE INDEX IF NOT EXISTS IDX_FORUM_POSTS_CREATED ON FORUM_POSTS (creationDate, id);

-- Yearly fee lookups by year; password reset by token.
CREATE INDEX IF NOT EXISTS IDX_YEARLY_FEE_YEAR ON YEARLY_FEE (fee_year);
CREATE INDEX IF NOT EXISTS IDX_SECRET_RESET_TOKEN ON SECRET (resetToken);

-- Packing lists are matched to events by name. The column collation is case- and
-- accent-insensitive and ignores trailing spaces, so a plain equality join on trimmed values
-- replaces LOWER(TRIM(...)) and can use this index. Both backends trim these values on write.
UPDATE PACKING_LIST SET name = TRIM(name) WHERE name <> TRIM(name);
UPDATE EVENT SET title = TRIM(title) WHERE title <> TRIM(title);
CREATE INDEX IF NOT EXISTS IDX_PACKING_LIST_NAME ON PACKING_LIST (name);

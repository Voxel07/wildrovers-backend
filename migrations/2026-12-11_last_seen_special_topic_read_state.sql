-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend that shows "zuletzt online"
-- in the user management and tracks whether readers have seen changes in the Teamkasse and the
-- Mitgliedsbeiträge posts: production uses schema validation.

-- Last login or session refresh (epoch ms). Starts from the last login.
ALTER TABLE USER
    ADD COLUMN IF NOT EXISTS lastSeen BIGINT NULL;
UPDATE USER SET lastSeen = lastLogin WHERE lastSeen IS NULL AND lastLogin IS NOT NULL;

-- When the Teamkasse bookings last changed (epoch ms); NULL for every other topic.
ALTER TABLE FORUM_TOPIC
    ADD COLUMN IF NOT EXISTS content_changed_at BIGINT NULL;

-- When the fee list shown with a Mitgliedsbeiträge post last changed (epoch ms); NULL otherwise.
-- Read markers (FORUM_POST_VIEWS.viewed_at) older than this count as unread.
ALTER TABLE FORUM_POSTS
    ADD COLUMN IF NOT EXISTS content_changed_at BIGINT NULL;

-- When a user last opened a topic without posts (the Teamkasse). Rows are removed with the
-- topic or the user by the backend; no foreign keys.
CREATE TABLE IF NOT EXISTS FORUM_TOPIC_VIEWS (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    topic_id BIGINT NOT NULL,
    viewed_at BIGINT NOT NULL,              -- epoch ms
    UNIQUE KEY UK_FORUM_TOPIC_VIEWS_USER_TOPIC (user_id, topic_id)
);

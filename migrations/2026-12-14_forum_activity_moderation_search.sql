-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend with forum activity tracking,
-- pinned/locked posts, the forum search, likes on answers, posting roles per category,
-- personal forum notifications and links on poll options: production uses schema validation.

-- Links on single poll options (http/https, checked by the backend).
ALTER TABLE FORUM_POLL_OPTIONS
    ADD COLUMN IF NOT EXISTS link VARCHAR(2048) NULL;

-- Posts: last activity (creation or newest answer, epoch ms), moderation flags, search text.
ALTER TABLE FORUM_POSTS
    ADD COLUMN IF NOT EXISTS last_activity_at BIGINT NULL,
    ADD COLUMN IF NOT EXISTS pinned BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS locked BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS search_text LONGTEXT NULL;

UPDATE FORUM_POSTS p
SET p.last_activity_at = GREATEST(COALESCE(p.creationDate, 0),
        COALESCE((SELECT MAX(a.creationDate) FROM FORUM_ANSWERS a WHERE a.post_id = p.id), 0))
WHERE p.last_activity_at IS NULL;

-- Topic pages: pinned first, then by last activity.
CREATE INDEX IF NOT EXISTS IDX_FORUM_POSTS_TOPIC_ACTIVITY ON FORUM_POSTS (topic_id, pinned, last_activity_at, id);

ALTER TABLE FORUM_ANSWERS
    ADD COLUMN IF NOT EXISTS search_text LONGTEXT NULL;

-- Plain text of existing posts and answers for the search. The backend keeps it up to date on
-- every write; this is the same transformation in SQL (block ends to spaces, tags removed,
-- common entities decoded, whitespace collapsed).
UPDATE FORUM_POSTS
SET search_text = TRIM(REGEXP_REPLACE(
    REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
        REGEXP_REPLACE(
            REGEXP_REPLACE(CONCAT(COALESCE(title, ''), ' ', COALESCE(content, '')),
                '(?i)<(br|/p|/li|/h[1-6]|/blockquote|/div|/pre|/td|/tr)\\b[^>]*>', ' '),
            '<[^>]*>', ''),
        '&nbsp;', ' '), '&lt;', '<'), '&gt;', '>'), '&quot;', '"'), '&#39;', ''''), '&amp;', '&'),
    '\\s+', ' '))
WHERE search_text IS NULL;

UPDATE FORUM_ANSWERS
SET search_text = TRIM(REGEXP_REPLACE(
    REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
        REGEXP_REPLACE(
            REGEXP_REPLACE(COALESCE(content, ''),
                '(?i)<(br|/p|/li|/h[1-6]|/blockquote|/div|/pre|/td|/tr)\\b[^>]*>', ' '),
            '<[^>]*>', ''),
        '&nbsp;', ' '), '&lt;', '<'), '&gt;', '>'), '&quot;', '"'), '&#39;', ''''), '&amp;', '&'),
    '\\s+', ' '))
WHERE search_text IS NULL;

-- Read markers without a time predate read tracking; count them as read now, so the new
-- activity check does not mark every old post as unread.
UPDATE FORUM_POST_VIEWS SET viewed_at = UNIX_TIMESTAMP() * 1000 WHERE viewed_at IS NULL;

-- Likes and dislikes on answers: one vote per user and answer, removed with the answer or user.
UPDATE FORUM_ANSWERS SET likes = 0 WHERE likes IS NULL;
UPDATE FORUM_ANSWERS SET dislikes = 0 WHERE dislikes IS NULL;
CREATE TABLE IF NOT EXISTS FORUM_ANSWER_VOTES (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    answer_id BIGINT NOT NULL,
    vote_type VARCHAR(10) NOT NULL,         -- LIKE or DISLIKE
    UNIQUE KEY UK_FORUM_ANSWER_VOTES_USER_ANSWER (user_id, answer_id),
    KEY IDX_FORUM_ANSWER_VOTES_ANSWER (answer_id),
    CONSTRAINT fk_forum_answer_votes_user FOREIGN KEY (user_id) REFERENCES `USER`(id) ON DELETE CASCADE,
    CONSTRAINT fk_forum_answer_votes_answer FOREIGN KEY (answer_id) REFERENCES FORUM_ANSWERS(id) ON DELETE CASCADE
);

-- Who may create topics and posts in a category (NULL: everyone who can read it).
ALTER TABLE FORUM_CATEGORY
    ADD COLUMN IF NOT EXISTS post_role VARCHAR(20) NULL;

-- Personal notifications (answers to one's posts, mentions) are for one account only.
ALTER TABLE NOTIFICATION_ITEM
    ADD COLUMN IF NOT EXISTS target_user_id BIGINT NULL;
CREATE INDEX IF NOT EXISTS IDX_NOTIFICATION_ITEM_TARGET ON NOTIFICATION_ITEM (target_user_id);

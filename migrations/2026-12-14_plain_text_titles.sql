-- MariaDB 10.5+. Safe to re-run (the data change runs once, recorded in DATA_MIGRATIONS).
-- Apply after 2026-12-14_forum_activity_moderation_search.sql, together with the backend that
-- stores titles as plain text.
--
-- Post titles, topic names, gallery titles and locations, event locations and profile phrases
-- were stored HTML-encoded ("Grillen &amp; Chillen", "&#64;", emoji as "&#x1f600;"). The
-- frontend shows them as text, so the entities appeared literally, and each edit encoded them
-- again ("&amp;amp;"). This decodes the stored values once. Notification titles copied from
-- forum posts and albums are decoded as well, so e-mails stop showing "&amp;".

CREATE TABLE IF NOT EXISTS DATA_MIGRATIONS (
    name VARCHAR(100) NOT NULL PRIMARY KEY,
    applied_at BIGINT NOT NULL              -- epoch ms
);

DELIMITER //

-- Decodes the entities the OWASP sanitizer writes: named ones, decimal and hex character
-- references. "&amp;" goes last, so "&amp;lt;" (a typed "&lt;") becomes "&lt;", not "<".
CREATE OR REPLACE FUNCTION wr_decode_entities(value LONGTEXT) RETURNS LONGTEXT DETERMINISTIC
BEGIN
    DECLARE ref VARCHAR(20);
    DECLARE code BIGINT;
    IF value IS NULL OR LOCATE('&', value) = 0 THEN
        RETURN value;
    END IF;
    WHILE value REGEXP '&#[xX][0-9a-fA-F]{1,6};' DO
        SET ref = REGEXP_SUBSTR(value, '&#[xX][0-9a-fA-F]{1,6};');
        SET code = CONV(SUBSTRING(ref, 4, CHAR_LENGTH(ref) - 4), 16, 10);
        SET value = REPLACE(value, ref, IF(code BETWEEN 1 AND 1114111 AND code NOT BETWEEN 55296 AND 57343,
            CONVERT(CHAR(code USING utf32) USING utf8mb4), ''));
    END WHILE;
    WHILE value REGEXP '&#[0-9]{1,7};' DO
        SET ref = REGEXP_SUBSTR(value, '&#[0-9]{1,7};');
        SET code = CAST(SUBSTRING(ref, 3, CHAR_LENGTH(ref) - 3) AS UNSIGNED);
        SET value = REPLACE(value, ref, IF(code BETWEEN 1 AND 1114111 AND code NOT BETWEEN 55296 AND 57343,
            CONVERT(CHAR(code USING utf32) USING utf8mb4), ''));
    END WHILE;
    RETURN REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(value,
        '&quot;', '"'), '&apos;', ''''), '&lt;', '<'), '&gt;', '>'), '&nbsp;', ' '), '&amp;', '&');
END//

CREATE OR REPLACE PROCEDURE wr_plain_text_titles()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM DATA_MIGRATIONS WHERE name = '2026-12-14_plain_text_titles') THEN
        UPDATE FORUM_POSTS SET title = wr_decode_entities(title) WHERE title LIKE '%&%';
        -- IGNORE: a decoded name that collides with another topic of the category keeps its old form.
        UPDATE IGNORE FORUM_TOPIC SET topic = wr_decode_entities(topic) WHERE topic LIKE '%&%';
        UPDATE GALLERY SET title = wr_decode_entities(title) WHERE title LIKE '%&%';
        UPDATE GALLERY SET location = wr_decode_entities(location) WHERE location LIKE '%&%';
        UPDATE EVENT SET location = wr_decode_entities(location) WHERE location LIKE '%&%';
        UPDATE `USER` SET phrase = wr_decode_entities(phrase) WHERE phrase LIKE '%&%';
        UPDATE NOTIFICATION_ITEM SET title = wr_decode_entities(title)
            WHERE resource_type IN ('FORUM', 'FORUM_REPLY', 'GALLERY') AND title LIKE '%&%';
        -- The search text filled by 2026-12-14_forum_activity_moderation_search.sql (apply that one
        -- first) decodes only named entities; "@name" and emoji are stored as numeric references.
        UPDATE FORUM_POSTS SET search_text = wr_decode_entities(search_text) WHERE search_text LIKE '%&#%';
        UPDATE FORUM_ANSWERS SET search_text = wr_decode_entities(search_text) WHERE search_text LIKE '%&#%';
        INSERT INTO DATA_MIGRATIONS (name, applied_at)
            VALUES ('2026-12-14_plain_text_titles', UNIX_TIMESTAMP() * 1000);
    END IF;
END//

DELIMITER ;

CALL wr_plain_text_titles();
DROP PROCEDURE wr_plain_text_titles;
DROP FUNCTION wr_decode_entities;

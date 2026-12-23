-- All database changes of this release in one file. MariaDB 10.6+. Safe to re-run.
--
-- Back up the database, stop the old backend, run this file, then start the new backend. It does
-- not start without step 2 (schema validation); votes given during step 4 could be miscounted.
--   mariadb --default-character-set=utf8mb4 -u wildrovers_migration -p wildrovers < 2026-12-22_scan_review_fixes.sql
-- Step 3 creates a stored function: with the binary log switched on, see README.md here.
--
-- The output has two lists to go through by hand: double event answers (step 1) and membership
-- dates (step 5). An empty list prints nothing. Keep the output of the first run: step 1 deletes
-- the double answers it lists.

-- ── 1. One answer per member and event ──────────────────────────────────────────────────
-- A double click could store two answers; the event then counted the member twice, and a later
-- change reached only one of them.

-- Lists the members with more than one answer (nothing when there are none). The newest answer is
-- kept. Where the answers differ, ask the member and correct it in "Teilnehmer".
SELECT a.event_id, e.title, a.user_id, u.userName,
       GROUP_CONCAT(a.status ORDER BY a.id SEPARATOR ' -> ') AS answers_oldest_to_newest
FROM EVENT_ATTENDANCES a
    LEFT JOIN EVENT e ON e.id = a.event_id
    LEFT JOIN `USER` u ON u.id = a.user_id
WHERE a.event_id IS NOT NULL AND a.user_id IS NOT NULL
GROUP BY a.event_id, a.user_id
HAVING COUNT(*) > 1;

DELETE a1 FROM EVENT_ATTENDANCES a1
    JOIN EVENT_ATTENDANCES a2 ON a1.event_id = a2.event_id AND a1.user_id = a2.user_id AND a1.id < a2.id;

ALTER TABLE EVENT_ATTENDANCES
    ADD UNIQUE INDEX IF NOT EXISTS UK_EVENT_ATTENDANCES_EVENT_USER (event_id, user_id);

-- ── 2. New columns ──────────────────────────────────────────────────────────────────────
-- Failed e-mail attempts per notification and recipient. A mail that keeps failing waits longer
-- after every attempt and is given up in the end, instead of holding up all others.
ALTER TABLE NOTIFICATION_RECEIPT
    ADD COLUMN IF NOT EXISTS email_attempts INT NOT NULL DEFAULT 0;

-- Collective orders: the day an ordered item arrived with the organizer (NULL while not delivered),
-- and per member when the organizer handed it out and when the member confirmed having received it
-- (epoch ms, NULL until then).
ALTER TABLE FORUM_ORDER_ITEMS
    ADD COLUMN IF NOT EXISTS delivered_on DATE NULL;
ALTER TABLE FORUM_ORDER_ENTRIES
    ADD COLUMN IF NOT EXISTS handed_out_at BIGINT NULL,
    ADD COLUMN IF NOT EXISTS received_at BIGINT NULL;

-- ── 3. Event descriptions as plain text ─────────────────────────────────────────────────
-- Event descriptions were stored as HTML ("Essen &amp; Trinken"), but the event and landing pages
-- show them as text, so the codes appeared literally. This turns the stored values into plain text
-- once: line ends of blocks stay line breaks, other tags go, entities are decoded. Forum posts of
-- events stay as they are; they are HTML and get rewritten when their event is edited.

CREATE TABLE IF NOT EXISTS DATA_MIGRATIONS (
    name VARCHAR(100) NOT NULL PRIMARY KEY,
    applied_at BIGINT NOT NULL              -- epoch ms
);

DELIMITER //

-- Decodes the entities the OWASP sanitizer writes: named ones, decimal and hex character
-- references. "&amp;" goes last, so "&amp;lt;" (a typed "&lt;") becomes "&lt;", not "<".
CREATE OR REPLACE FUNCTION wr_decode_entities(value LONGTEXT) RETURNS LONGTEXT DETERMINISTIC
BEGIN
    DECLARE entity_ref VARCHAR(20);
    DECLARE code BIGINT;
    IF value IS NULL OR LOCATE('&', value) = 0 THEN
        RETURN value;
    END IF;
    WHILE value REGEXP '&#[xX][0-9a-fA-F]{1,6};' DO
        SET entity_ref = REGEXP_SUBSTR(value, '&#[xX][0-9a-fA-F]{1,6};');
        SET code = CONV(SUBSTRING(entity_ref, 4, CHAR_LENGTH(entity_ref) - 4), 16, 10);
        SET value = REPLACE(value, entity_ref, IF(code BETWEEN 1 AND 1114111 AND code NOT BETWEEN 55296 AND 57343,
            CONVERT(CHAR(code USING utf32) USING utf8mb4), ''));
    END WHILE;
    WHILE value REGEXP '&#[0-9]{1,7};' DO
        SET entity_ref = REGEXP_SUBSTR(value, '&#[0-9]{1,7};');
        SET code = CAST(SUBSTRING(entity_ref, 3, CHAR_LENGTH(entity_ref) - 3) AS UNSIGNED);
        SET value = REPLACE(value, entity_ref, IF(code BETWEEN 1 AND 1114111 AND code NOT BETWEEN 55296 AND 57343,
            CONVERT(CHAR(code USING utf32) USING utf8mb4), ''));
    END WHILE;
    RETURN REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(value,
        '&quot;', '"'), '&apos;', ''''), '&lt;', '<'), '&gt;', '>'), '&nbsp;', ' '), '&amp;', '&');
END//

CREATE OR REPLACE PROCEDURE wr_plain_text_event_descriptions()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM DATA_MIGRATIONS WHERE name = '2026-12-22_plain_text_event_descriptions') THEN
        -- A typed "<" is stored as "&lt;", so every "<...>" still in the text is a real tag.
        UPDATE EVENT SET description = REGEXP_REPLACE(wr_decode_entities(REGEXP_REPLACE(
                REGEXP_REPLACE(description, '(?i)<(br[^>]*|/(p|div|li|tr|blockquote|h[1-6]))>', '\n'),
                '<[^>]+>', '')), '^[[:space:]]+|[[:space:]]+$', '')
            WHERE description LIKE '%&%' OR description LIKE '%<%';
        INSERT INTO DATA_MIGRATIONS (name, applied_at)
            VALUES ('2026-12-22_plain_text_event_descriptions', UNIX_TIMESTAMP() * 1000);
    END IF;
END//

DELIMITER ;

CALL wr_plain_text_event_descriptions();
DROP PROCEDURE wr_plain_text_event_descriptions;
DROP FUNCTION wr_decode_entities;

-- ── 4. Recount likes, dislikes and poll votes ───────────────────────────────────────────
-- Up to 0.4.5, deleting a member removed the votes but left the stored counts too high. Counts them
-- again from the votes.
UPDATE FORUM_POSTS p SET
    likes = (SELECT COUNT(*) FROM FORUM_POST_VOTES v WHERE v.post_id = p.id AND v.vote_type = 'LIKE'),
    dislikes = (SELECT COUNT(*) FROM FORUM_POST_VOTES v WHERE v.post_id = p.id AND v.vote_type = 'DISLIKE');
UPDATE FORUM_ANSWERS a SET
    likes = (SELECT COUNT(*) FROM FORUM_ANSWER_VOTES v WHERE v.answer_id = a.id AND v.vote_type = 'LIKE'),
    dislikes = (SELECT COUNT(*) FROM FORUM_ANSWER_VOTES v WHERE v.answer_id = a.id AND v.vote_type = 'DISLIKE');
UPDATE FORUM_POLL_OPTIONS o SET
    votes = (SELECT COUNT(*) FROM FORUM_POLL_OPTION_VOTES v WHERE v.option_id = o.id);

-- ── 5. List membership dates to check ───────────────────────────────────────────────────
-- From 2026-12-08 to 0.4.5, a member who was demoted and promoted again got the day of the
-- promotion as "memberSince" and was free of that year's fee. The old date was not kept, and a Frischling who paid under the rules before 2026-12-08 looks the same, so this only LISTS
-- accounts for the board to check; it changes nothing. "correction" is the statement to run when
-- the account was a member before (it sets the registration day, at the latest the end of the year
-- before the first fee).
SELECT u.id, u.userName, u.role, u.memberSince,
       DATE(FROM_UNIXTIME(NULLIF(u.regestrationDate, 0) / 1000)) AS registered,
       f.first_fee_year,
       CONCAT('UPDATE `USER` SET memberSince = ''',
              LEAST(COALESCE(DATE(FROM_UNIXTIME(NULLIF(u.regestrationDate, 0) / 1000)), '9999-12-31'),
                    MAKEDATE(f.first_fee_year, 1) - INTERVAL 1 DAY),
              ''' WHERE id = ', u.id, ';') AS correction
FROM `USER` u
    JOIN (SELECT user_id, MIN(fee_year) AS first_fee_year FROM (
              SELECT user_id, fee_year FROM YEARLY_FEE
              UNION ALL
              SELECT party_user_id, fee_year FROM TREASURY_ENTRY
              WHERE category = 'MEMBER_FEE' AND party_user_id IS NOT NULL AND fee_year IS NOT NULL) fees
          GROUP BY user_id) f ON f.user_id = u.id
WHERE u.memberSince >= '2026-12-08' AND f.first_fee_year < YEAR(u.memberSince)
ORDER BY u.userName;

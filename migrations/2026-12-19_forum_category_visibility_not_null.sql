-- MariaDB 10.5+. Safe to re-run. Run BEFORE deploying the backend of 2026-12-19.
-- Every category gets an explicit visibility. Until now a NULL or empty value counted as public
-- ("Besucher"); the list queries no longer treat it so, so such a category would disappear
-- from every list without this migration.
UPDATE FORUM_CATEGORY SET visibility = 'Besucher' WHERE visibility IS NULL OR TRIM(visibility) = '';
ALTER TABLE FORUM_CATEGORY MODIFY visibility VARCHAR(255) NOT NULL DEFAULT 'Besucher';

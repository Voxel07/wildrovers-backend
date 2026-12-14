-- MariaDB 10.5+. Safe to re-run. Apply after 2026-12-14_team_rules_versions.sql, before deploying
-- the backend that lets Vorstand and Admins edit a published version of the team rules in place.
-- The last edit is recorded, so readers can see that a version was changed after publishing.
ALTER TABLE TEAM_RULES_VERSION ADD COLUMN IF NOT EXISTS updated_at BIGINT NULL;            -- epoch ms
ALTER TABLE TEAM_RULES_VERSION ADD COLUMN IF NOT EXISTS updated_by_name VARCHAR(100) NULL;

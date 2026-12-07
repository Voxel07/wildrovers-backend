-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend that lets Vorstand and Admin
-- edit treasury bookings and exempts Frischlinge and new members from the yearly fee:
-- production uses schema validation.

-- Who last edited a booking and when. Bookings that were never edited keep NULL.
ALTER TABLE TREASURY_ENTRY
    ADD COLUMN IF NOT EXISTS updated_at BIGINT NULL,             -- epoch ms
    ADD COLUMN IF NOT EXISTS updated_by_name VARCHAR(100) NULL;

-- The day an account moved up from Frischling/Besucher to Mitglied or higher. The yearly fee is
-- first due in the year after. NULL (all existing members) means the fee is due every year.
ALTER TABLE USER
    ADD COLUMN IF NOT EXISTS memberSince DATE NULL;

-- Members promoted this year before this change was deployed have no date yet. Set it by hand,
-- e.g.: UPDATE USER SET memberSince = '2026-05-01' WHERE userName = '...';

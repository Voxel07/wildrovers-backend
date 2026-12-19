-- Apply before deploying the backend after 0.4.4. Production validates the database schema.
-- MariaDB 10.5+. Safe to re-run.

-- Treasury: a spending paid directly to a shop or seller (e.g. where an order was placed) instead of
-- to a member or another person. party_name then holds the shop. Existing bookings stay FALSE.
ALTER TABLE TREASURY_ENTRY ADD COLUMN IF NOT EXISTS direct_payment BOOLEAN NOT NULL DEFAULT FALSE;

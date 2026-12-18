-- Apply before deploying the backend. Production validates the database schema.
-- MariaDB 10.5+. Safe to re-run.
--
-- Collective orders: the organizer can let members (from Frischling up) add items to an open
-- order; added_by records who added an item (no foreign key, like FORUM_ORDERS.creator_id).
-- Items get an optional link of their own (e.g. the product page in the shop).
ALTER TABLE FORUM_ORDERS ADD COLUMN IF NOT EXISTS allow_member_items BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS added_by BIGINT NULL;
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS link VARCHAR(2048) NULL;

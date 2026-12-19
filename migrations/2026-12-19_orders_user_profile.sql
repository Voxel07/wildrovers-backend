-- Apply before deploying the backend 0.4.4. Production validates the database schema.
-- MariaDB 10.5+. Safe to re-run.

-- Collective orders: the organizer can let members (from Frischling up) add items to an open
-- order; added_by records who added an item (no foreign key, like FORUM_ORDERS.creator_id).
-- Items get an optional link of their own (e.g. the product page in the shop).
ALTER TABLE FORUM_ORDERS ADD COLUMN IF NOT EXISTS allow_member_items BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS added_by BIGINT NULL;
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS link VARCHAR(2048) NULL;

-- Collective orders: the organizer marks items as ordered at the shop. ordered_on is the day it
-- was ordered (NULL while not ordered); tracking_link is an optional http(s) link to follow the
-- shipment.
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS ordered_on DATE NULL;
ALTER TABLE FORUM_ORDER_ITEMS ADD COLUMN IF NOT EXISTS tracking_link VARCHAR(2048) NULL;

-- Users set the day they joined the team on their profile ("Mitglied seit"). NULL means the
-- registration date is shown. Not to be confused with memberSince, which the fee rules use.
ALTER TABLE `USER` ADD COLUMN IF NOT EXISTS joinedOn DATE NULL;

-- Users set the banner (ribbon) on their team card themselves: USER.ribbon holds its text (at most
-- 15 characters, plain text), ribbonColor its color as #rrggbb (NULL for the default color).
ALTER TABLE `USER` ADD COLUMN IF NOT EXISTS ribbonColor VARCHAR(7) NULL;

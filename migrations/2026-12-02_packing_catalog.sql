-- MariaDB. Apply after 2026-12-01_recurring_event_packing.sql and before deploying the backend.
ALTER TABLE PACKING_INVENTORY
    ADD COLUMN IF NOT EXISTS category VARCHAR(100) NULL,
    ADD COLUMN IF NOT EXISTS unit_price DECIMAL(16,6) NULL;

-- The original price represents the whole stock. Keep it as recorded when there is no stock to divide by.
UPDATE PACKING_INVENTORY
SET unit_price = ROUND(purchase_price / quantity, 6)
WHERE unit_price IS NULL AND purchase_price IS NOT NULL AND quantity > 0;

ALTER TABLE PACKING_ENTRY
    ADD COLUMN IF NOT EXISTS category VARCHAR(100) NULL,
    ADD COLUMN IF NOT EXISTS unit_price DECIMAL(16,6) NULL;

ALTER TABLE PACKING_LIST
    ADD COLUMN IF NOT EXISTS category VARCHAR(100) NULL,
    ADD COLUMN IF NOT EXISTS is_assembly BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE PACKING_OFFER
    ADD COLUMN IF NOT EXISTS category VARCHAR(100) NULL;

-- MariaDB 10.5+. Safe to re-run. Apply after 2026-12-04_treasury.sql and before deploying the
-- backend with treasury receipts, the yearly fee list and several packing lists per event:
-- production uses schema validation.

-- ---------------------------------------------------------------------------------------------
-- Treasury receipts
-- ---------------------------------------------------------------------------------------------
-- Receipts (Belege) of treasury bookings. The image files live in TREASURY_RECEIPTS_UPLOAD_DIR
-- under file_name; deleting a booking removes its rows here (and the backend its files).
CREATE TABLE IF NOT EXISTS TREASURY_RECEIPT (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    entry_id BIGINT NOT NULL,
    file_name VARCHAR(64) NOT NULL,         -- random UUID + .jpg/.png, chosen by the server
    width INT NOT NULL,
    height INT NOT NULL,
    uploaded_by_id BIGINT NULL,             -- Vorstand/Admin who uploaded it, kept without a foreign key
    uploaded_by_name VARCHAR(100) NOT NULL,
    created_at BIGINT NOT NULL,             -- epoch ms
    KEY ix_treasury_receipt_entry (entry_id, id),
    CONSTRAINT fk_treasury_receipt_entry FOREIGN KEY (entry_id) REFERENCES TREASURY_ENTRY(id) ON DELETE CASCADE
);

-- ---------------------------------------------------------------------------------------------
-- Yearly fee rounds
-- ---------------------------------------------------------------------------------------------
-- When a yearly fee was marked as paid and by whom. Marks made before this stay NULL.
ALTER TABLE YEARLY_FEE
    ADD COLUMN IF NOT EXISTS marked_at BIGINT NULL,          -- epoch ms
    ADD COLUMN IF NOT EXISTS marked_by_name VARCHAR(100) NULL;

-- One row per year: the fee and the forum post (in the Mitgliedsbeiträge topic) showing the list.
-- forum_post_id has no foreign key; deleting the post sets it to NULL (the payments stay).
CREATE TABLE IF NOT EXISTS FEE_ROUND (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    fee_year INT NOT NULL,
    amount DECIMAL(12,2) NOT NULL,
    forum_post_id BIGINT NULL,
    created_by_name VARCHAR(100) NOT NULL,
    created_at BIGINT NOT NULL,
    UNIQUE KEY uk_fee_round_year (fee_year),
    UNIQUE KEY uk_fee_round_post (forum_post_id)
);

-- A member's report that they paid, waiting for Vorstand/Admin (PENDING) or rejected (REJECTED).
-- Approving books the fee in TREASURY_ENTRY, marks YEARLY_FEE and deletes the report.
CREATE TABLE IF NOT EXISTS FEE_CLAIM (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    fee_year INT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(10) NOT NULL,
    account VARCHAR(10) NOT NULL,           -- BANK or PAYPAL
    paid_on DATE NOT NULL,
    note VARCHAR(255) NULL,
    claimed_at BIGINT NOT NULL,             -- epoch ms
    decided_by_name VARCHAR(100) NULL,
    decided_at BIGINT NULL,
    reject_reason VARCHAR(255) NULL,
    UNIQUE KEY uk_fee_claim_year_user (fee_year, user_id),
    CONSTRAINT fk_fee_claim_user FOREIGN KEY (user_id) REFERENCES `USER`(id) ON DELETE CASCADE
);

-- ---------------------------------------------------------------------------------------------
-- Several packing lists per event
-- ---------------------------------------------------------------------------------------------
-- An event may now have several attached packing lists (any template or material set, whatever
-- its name). PACKING_LIST.event_id was unique (one attached list per event). Add a plain index
-- first, so the foreign key to EVENT keeps an index, then drop the unique key. It is found by
-- definition so this also works with a Hibernate-generated name.
CREATE INDEX IF NOT EXISTS ix_packing_list_event ON PACKING_LIST (event_id);

SELECT GROUP_CONCAT(CONCAT('DROP INDEX `', REPLACE(INDEX_NAME, '`', '``'), '`') SEPARATOR ', ')
INTO @packing_old_keys
FROM (
    SELECT INDEX_NAME FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'PACKING_LIST' AND NON_UNIQUE = 0
      AND INDEX_NAME <> 'PRIMARY'
    GROUP BY INDEX_NAME
    HAVING GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) = 'event_id'
) old_keys;
SET @packing_ddl = IF(@packing_old_keys IS NULL, 'DO 0', CONCAT('ALTER TABLE PACKING_LIST ', @packing_old_keys));
EXECUTE IMMEDIATE @packing_ddl;

SET @packing_ddl = NULL;
SET @packing_old_keys = NULL;

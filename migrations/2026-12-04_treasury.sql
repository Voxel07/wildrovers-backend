-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend with the team treasury:
-- production uses schema validation, so the table must exist before the new backend starts.
--
-- One row per money movement of the team cash: money coming in, going out, or moved between
-- the team's two accounts (bank account and PayPal). User ids are kept without a foreign key and
-- the names are copied at booking time, so the ledger stays complete when an account is deleted.
CREATE TABLE IF NOT EXISTS TREASURY_ENTRY (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    direction VARCHAR(8) NOT NULL,          -- IN (Einnahme), OUT (Ausgabe), TRANSFER (Umbuchung)
    account VARCHAR(10) NOT NULL,           -- BANK or PAYPAL; for TRANSFER the account the money left
    to_account VARCHAR(10) NULL,            -- TRANSFER only: the account the money went to
    amount DECIMAL(12,2) NOT NULL,          -- always positive; direction gives the sign
    entry_date DATE NOT NULL,               -- when the money moved
    category VARCHAR(20) NOT NULL,          -- MEMBER_FEE, DONATION, INVESTMENT, EXPENSE, REFUND, OTHER, TRANSFER
    description VARCHAR(255) NOT NULL,      -- what it was for
    fee_year INT NULL,                      -- MEMBER_FEE only: the year the fee is for
    fee_marked BOOLEAN NOT NULL DEFAULT FALSE, -- this booking marked the member's YEARLY_FEE as paid
    party_user_id BIGINT NULL,              -- member who paid (IN) or received (OUT), if a member
    party_name VARCHAR(100) NULL,           -- that member's name at booking time, or a free-text name; NULL for TRANSFER
    recorded_by_id BIGINT NULL,             -- Vorstand/Admin who entered the booking
    recorded_by_name VARCHAR(100) NOT NULL,
    created_at BIGINT NOT NULL,             -- epoch ms
    KEY ix_treasury_entry_date (entry_date, id)
);

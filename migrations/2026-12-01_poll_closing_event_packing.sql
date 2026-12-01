-- Apply before deploying the backend. Production validates the database schema.
-- MariaDB 10.5+. Safe to re-run.
ALTER TABLE FORUM_POLLS ADD COLUMN IF NOT EXISTS creator_id BIGINT NULL;
ALTER TABLE FORUM_POLLS ADD COLUMN IF NOT EXISTS closing_date DATE NULL;
ALTER TABLE FORUM_POLLS ADD COLUMN IF NOT EXISTS closed_at BIGINT NULL;
ALTER TABLE EVENT ADD COLUMN IF NOT EXISTS reuses_forum_post BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS PACKING_INVENTORY (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    quantity INT NOT NULL,
    storage_location VARCHAR(200) NOT NULL,
    purchase_date DATE NULL,
    purchase_location VARCHAR(200) NULL,
    purchase_price DECIMAL(12,2) NULL
);

CREATE TABLE IF NOT EXISTS PACKING_LIST (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    event_id BIGINT NULL,
    UNIQUE KEY uk_packing_list_event (event_id),
    CONSTRAINT fk_packing_list_event FOREIGN KEY (event_id) REFERENCES EVENT(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS PACKING_ENTRY (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    list_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    quantity INT NOT NULL,
    is_shared BOOLEAN NOT NULL,
    inventory_id BIGINT NULL,
    CONSTRAINT fk_packing_entry_list FOREIGN KEY (list_id) REFERENCES PACKING_LIST(id) ON DELETE CASCADE,
    CONSTRAINT fk_packing_entry_inventory FOREIGN KEY (inventory_id) REFERENCES PACKING_INVENTORY(id) ON DELETE SET NULL
);

CREATE TABLE IF NOT EXISTS PACKING_CHECK (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    entry_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    from_inventory BOOLEAN NOT NULL,
    quantity INT NOT NULL,
    packed_quantity INT NOT NULL,
    UNIQUE KEY uk_packing_check_user_source (entry_id, user_id, from_inventory),
    CONSTRAINT fk_packing_check_entry FOREIGN KEY (entry_id) REFERENCES PACKING_ENTRY(id) ON DELETE CASCADE,
    CONSTRAINT fk_packing_check_user FOREIGN KEY (user_id) REFERENCES `USER`(id) ON DELETE CASCADE
);

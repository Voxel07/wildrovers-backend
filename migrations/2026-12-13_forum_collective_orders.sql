-- MariaDB 10.5+. Safe to re-run. Apply before deploying the backend with collective orders
-- (Sammelbestellungen): production uses schema validation, so the tables must exist first.
--
-- A collective order belongs to a forum post: a list of items members sign up for with a
-- quantity, and per entry whether it is paid. Deleting the post, an item or a user deletes the
-- dependent rows (the backend also deletes them explicitly).
CREATE TABLE IF NOT EXISTS FORUM_ORDERS (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    post_id BIGINT NOT NULL,
    title VARCHAR(200) NOT NULL,
    description VARCHAR(1000) NULL,
    link VARCHAR(2048) NULL,
    creator_id BIGINT NULL,                 -- kept without a foreign key, like FORUM_POLLS.creator_id
    closing_date DATE NULL,                 -- last day to sign up; NULL for no deadline
    closed_at BIGINT NULL,                  -- epoch ms when the organizer closed it
    created_at BIGINT NOT NULL,             -- epoch ms
    KEY IDX_FORUM_ORDERS_POST (post_id),
    CONSTRAINT fk_forum_orders_post FOREIGN KEY (post_id) REFERENCES FORUM_POSTS(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS FORUM_ORDER_ITEMS (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    name VARCHAR(200) NOT NULL,
    price DECIMAL(10,2) NULL,               -- per piece in euro; NULL when unknown
    position INT NOT NULL,
    KEY IDX_FORUM_ORDER_ITEMS_ORDER (order_id),
    CONSTRAINT fk_forum_order_items_order FOREIGN KEY (order_id) REFERENCES FORUM_ORDERS(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS FORUM_ORDER_ENTRIES (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    quantity INT NOT NULL,
    paid BOOLEAN NOT NULL DEFAULT FALSE,
    paid_at BIGINT NULL,                    -- epoch ms when marked as paid
    updated_at BIGINT NOT NULL,             -- epoch ms
    UNIQUE KEY UK_FORUM_ORDER_ENTRY_ITEM_USER (item_id, user_id),
    KEY IDX_FORUM_ORDER_ENTRIES_ORDER (order_id),
    KEY IDX_FORUM_ORDER_ENTRIES_USER (user_id),
    CONSTRAINT fk_forum_order_entries_order FOREIGN KEY (order_id) REFERENCES FORUM_ORDERS(id) ON DELETE CASCADE,
    CONSTRAINT fk_forum_order_entries_item FOREIGN KEY (item_id) REFERENCES FORUM_ORDER_ITEMS(id) ON DELETE CASCADE,
    CONSTRAINT fk_forum_order_entries_user FOREIGN KEY (user_id) REFERENCES `USER`(id) ON DELETE CASCADE
);

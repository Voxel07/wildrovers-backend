-- Apply before deploying the backend. The legacy Google IDs may remain in EVENT.
CREATE TABLE IF NOT EXISTS EVENT_CALENDAR_ENTRY (
    event_id BIGINT NOT NULL PRIMARY KEY,
    request_key VARCHAR(36) NOT NULL,
    create_payload LONGTEXT NULL,
    calendar_event_id VARCHAR(36) NULL,
    deleted BOOLEAN NOT NULL
);

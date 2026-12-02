-- Existing sync links were created in the default shared calendar.
ALTER TABLE EVENT_CALENDAR_ENTRY
    ADD COLUMN IF NOT EXISTS calendar_id VARCHAR(36) NOT NULL DEFAULT 'shared';

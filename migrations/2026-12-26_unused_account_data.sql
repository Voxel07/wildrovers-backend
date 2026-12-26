-- Unused account data. Safe to run again. Cannot be undone: back up the database first.
-- Stop the old backend, apply this file, then start the new one: the old one does not start without
-- these columns, and the new one cannot create accounts while USER.password (NOT NULL) is there.

-- A second, outdated copy of the password hashes. Logins only use SECRET.password.
ALTER TABLE USER DROP COLUMN IF EXISTS password;

-- Never filled by any page: mentor, visited operations, postal address, phone numbers.
ALTER TABLE USER
  DROP FOREIGN KEY IF EXISTS FK5dxontd0n62th35ftwid5c41y,
  DROP INDEX IF EXISTS FK5dxontd0n62th35ftwid5c41y,
  DROP COLUMN IF EXISTS mentor_id,
  DROP COLUMN IF EXISTS visitedOps;
DROP TABLE IF EXISTS PHONE;
DROP TABLE IF EXISTS Address;
DROP SEQUENCE IF EXISTS ZSEQ_phone_ID;
DROP SEQUENCE IF EXISTS ZSEQ_ADDRESS_ID;

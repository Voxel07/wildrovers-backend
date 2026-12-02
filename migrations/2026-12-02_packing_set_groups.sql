-- MariaDB. Apply before deploying the backend with material set grouping.
ALTER TABLE PACKING_ENTRY
    ADD COLUMN IF NOT EXISTS material_set_group INT NULL,
    ADD COLUMN IF NOT EXISTS material_set_name VARCHAR(150) NULL;

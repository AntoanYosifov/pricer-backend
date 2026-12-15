ALTER TABLE ingestion_run
    ADD COLUMN items_failed integer,
    ADD COLUMN warnings     integer,
    ADD CONSTRAINT ck_ingestion_run_failed_has_error CHECK (status <> 'FAILED' OR error IS NOT NULL);

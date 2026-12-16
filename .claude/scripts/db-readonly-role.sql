-- One-time setup per Postgres volume, run as the owner of the tables (POSTGRES_USER).
-- The role Claude reads through (db-read.sh). It has no password: it logs in only over the
-- container's local socket (trust), never over TCP.
CREATE ROLE pricer_readonly LOGIN;
ALTER ROLE pricer_readonly SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE pricer TO pricer_readonly;
GRANT USAGE ON SCHEMA public TO pricer_readonly;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO pricer_readonly;
-- Tables created later by Flyway (same owner) are readable without re-running this file.
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO pricer_readonly;

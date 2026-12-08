-- Empties everything the harvest, the agents, document generation and the chat stored in the app database, so a
-- harvest starts from scratch. Keeps the users (app_user) and Flyway's history:
--   PGPASSWORD=delveq psql -h localhost -p 5440 -U delveq -d delveq -f backend/dev/wipe-metadata.sql

\set ON_ERROR_STOP on

DO $$
DECLARE tables text;
BEGIN
    SELECT string_agg(format('%I.%I', schemaname, tablename), ', ' ORDER BY tablename) INTO tables
    FROM pg_tables
    WHERE schemaname = 'delveq' AND tablename NOT IN ('app_user', 'flyway_schema_history');
    IF tables IS NOT NULL THEN
        EXECUTE 'TRUNCATE ' || tables || ' RESTART IDENTITY CASCADE';
    END IF;
END $$;

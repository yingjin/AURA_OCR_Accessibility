-- Migration: rename tables from concatenated/lowercase (e.g. userroles) to lowercase_with_underscores (e.g. user_roles).
-- Run once on an existing database that was created with the old schema (PascalCase or lowercase-no-underscores).
-- Usage: psql -U youruser -d yourdb -f migrate_table_names_to_lowercase.sql
-- If a relation does not exist, that rename is skipped (table may already be migrated or not exist).

BEGIN;

-- Rename from lowercase concatenated form (PostgreSQL stores unquoted identifiers in lowercase).
-- If your tables were created with quoted names (e.g. "UserRoles"), use the second block below instead.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_tables WHERE schemaname = 'public' AND tablename = 'userroles') THEN
    ALTER TABLE userroles RENAME TO user_roles;
    RAISE NOTICE 'Renamed userroles -> user_roles';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE 'userroles rename: %', SQLERRM;
END $$;

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_tables WHERE schemaname = 'public' AND tablename = 'userserviceaccess') THEN
    ALTER TABLE userserviceaccess RENAME TO user_service_access;
    RAISE NOTICE 'Renamed userserviceaccess -> user_service_access';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE 'userserviceaccess rename: %', SQLERRM;
END $$;

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_tables WHERE schemaname = 'public' AND tablename = 'usagelog') THEN
    ALTER TABLE usagelog RENAME TO usage_log;
    RAISE NOTICE 'Renamed usagelog -> usage_log';
  END IF;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE 'usagelog rename: %', SQLERRM;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- If your tables were created with QUOTED names (e.g. CREATE TABLE "UserRoles"),
-- run the following block instead of or after the block above.
-- Uncomment and run in psql if needed.
-- ---------------------------------------------------------------------------
/*
BEGIN;
ALTER TABLE "UserRoles" RENAME TO user_roles;
ALTER TABLE "UserServiceAccess" RENAME TO user_service_access;
ALTER TABLE "UsageLog" RENAME TO usage_log;
ALTER TABLE "Users" RENAME TO users;
ALTER TABLE "Roles" RENAME TO roles;
ALTER TABLE "Project" RENAME TO project;
ALTER TABLE "Bitstream" RENAME TO bitstream;
ALTER TABLE "Rawdata" RENAME TO rawdata;
COMMIT;
*/

-- Migration: add enhanceLayoutJsonWithMathpixIfPossible service (create enhanced layout JSON using Mathpix).
-- Run on an existing database to add the new service to CHECK constraints and grant it to the test admin user.
-- Usage: psql -U youruser -d yourdb -f migrate_add_enhanceLayoutJsonWithMathpixIfPossible.sql

BEGIN;

-- Recreate CHECK constraints on user_service_access to include enhanceLayoutJsonWithMathpixIfPossible
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS valid_service;
ALTER TABLE user_service_access ADD CONSTRAINT valid_service CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'detectDigitalBorn',
    'upload',
    'uploadSearchablePDF',
    'uploadLayoutJson',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible'
));

-- Recreate CHECK constraints on usage_log to include enhanceLayoutJsonWithMathpixIfPossible
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
-- Some DBs were migrated with a legacy constraint name (no underscores).
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usagelog_service_name_check;
ALTER TABLE usage_log ADD CONSTRAINT usage_log_service_name_check CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'detectDigitalBorn',
    'upload',
    'uploadSearchablePDF',
    'uploadLayoutJson',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible'
));

-- Grant enhanceLayoutJsonWithMathpixIfPossible to admin test user (icrtest) by default
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'enhanceLayoutJsonWithMathpixIfPossible' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

COMMIT;


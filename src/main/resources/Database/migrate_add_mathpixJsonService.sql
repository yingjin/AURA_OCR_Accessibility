-- Migration: add mathpixJsonService (upload PDF and generate Mathpix JSON in layoutJson).
-- Run on an existing database to add the new service to CHECK constraints and grant it to the test admin user.
-- Usage: psql -U youruser -d yourdb -f migrate_add_mathpixJsonService.sql

BEGIN;

-- Recreate CHECK constraints on user_service_access to include mathpixJsonService
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS valid_service;
ALTER TABLE user_service_access ADD CONSTRAINT valid_service CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'upload',
    'uploadSearchablePDF',
    'uploadLayoutJson',
    'mathpixJsonService'
));

-- Recreate CHECK constraints on usage_log to include mathpixJsonService
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usagelog_service_name_check;
ALTER TABLE usage_log ADD CONSTRAINT usage_log_service_name_check CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'upload',
    'uploadSearchablePDF',
    'uploadLayoutJson',
    'mathpixJsonService'
));

-- Grant mathpixJsonService to admin test user (icrtest) by default
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'mathpixJsonService' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

COMMIT;


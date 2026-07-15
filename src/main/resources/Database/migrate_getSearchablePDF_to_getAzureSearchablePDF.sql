-- Migration: rename service getSearchablePDF to getAzureSearchablePDF (historical).
-- Run on existing database after deploying the code that uses getAzureSearchablePDF.
-- Usage: psql -U youruser -d yourdb -f migrate_getSearchablePDF_to_getAzureSearchablePDF.sql

BEGIN;

-- Update user_service_access: grant getAzureSearchablePDF to users who had getSearchablePDF
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getAzureSearchablePDF' FROM user_service_access WHERE service_name = 'getSearchablePDF'
ON CONFLICT (user_id, service_name) DO NOTHING;

DELETE FROM user_service_access WHERE service_name = 'getSearchablePDF';

-- Update usage_log for historical records
UPDATE usage_log SET service_name = 'getAzureSearchablePDF' WHERE service_name = 'getSearchablePDF';

-- Recreate CHECK constraints to allow getAzureSearchablePDF and drop getSearchablePDF
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS valid_service;
ALTER TABLE user_service_access ADD CONSTRAINT valid_service CHECK (service_name IN (
    'getOCR', 'getAzureSearchablePDF', 'getLayoutJson', 'loadToDB', 'upload', 'uploadSearchablePDF', 'uploadLayoutJson'
));

ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usagelog_service_name_check;
ALTER TABLE usage_log ADD CONSTRAINT usage_log_service_name_check CHECK (service_name IN (
    'getOCR', 'getAzureSearchablePDF', 'getLayoutJson', 'loadToDB', 'upload', 'uploadSearchablePDF', 'uploadLayoutJson'
));

COMMIT;

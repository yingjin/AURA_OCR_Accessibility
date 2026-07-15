-- Migration: add getSearchablePDF service (layout JSON + PDFBox).
-- Run on existing database to add the new service to CHECK constraints.
-- Usage: psql -U youruser -d yourdb -f migrate_add_getSearchablePDF.sql

BEGIN;

-- Recreate CHECK constraints to include getSearchablePDF
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS valid_service;
ALTER TABLE user_service_access ADD CONSTRAINT valid_service CHECK (service_name IN (
    'getOCR', 'getSearchablePDF', 'getAzureSearchablePDF', 'getLayoutJson', 'loadToDB', 'upload', 'uploadSearchablePDF', 'uploadLayoutJson'
));

ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usagelog_service_name_check;
ALTER TABLE usage_log ADD CONSTRAINT usage_log_service_name_check CHECK (service_name IN (
    'getOCR', 'getSearchablePDF', 'getAzureSearchablePDF', 'getLayoutJson', 'loadToDB', 'upload', 'uploadSearchablePDF', 'uploadLayoutJson'
));

-- Grant getSearchablePDF to admin users (optional - adjust username as needed)
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getSearchablePDF' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

COMMIT;

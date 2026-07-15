-- Migration: add taggingPdf service (iText tagged PDF / PDF/UA from layout JSON).
-- Usage: psql -U youruser -d yourdb -f migrate_add_taggingPdf.sql

BEGIN;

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
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf'
));

ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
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
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf'
));

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'taggingPdf' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

COMMIT;

-- Add generateAccessibilityReport service (veraPDF PDF/UA-2 HTML reports).
-- Run: psql -U youruser -d yourdb -f migrate_add_generateAccessibilityReport.sql

BEGIN;

ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS valid_service;
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS user_service_access_service_name_check;
ALTER TABLE user_service_access ADD CONSTRAINT user_service_access_service_name_check CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'detectDigitalBorn',
    'upload',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf',
    'generateAccessibilityReport'
));

ALTER TABLE usage_log DROP CONSTRAINT IF EXISTS usage_log_service_name_check;
ALTER TABLE usage_log ADD CONSTRAINT usage_log_service_name_check CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'detectDigitalBorn',
    'upload',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf',
    'generateAccessibilityReport'
));

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'generateAccessibilityReport' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

COMMIT;

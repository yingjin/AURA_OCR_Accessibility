-- Merge uploadLayoutJson into getLayoutJson (one service with upload + project modes).
-- Run: psql -U youruser -d yourdb -f migrate_merge_uploadLayoutJson_into_getLayoutJson.sql

-- Grant getLayoutJson to anyone who only had uploadLayoutJson
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getLayoutJson'
FROM user_service_access
WHERE service_name = 'uploadLayoutJson'
ON CONFLICT (user_id, service_name) DO NOTHING;

DELETE FROM user_service_access WHERE service_name = 'uploadLayoutJson';

-- Remap historical usage logs
UPDATE usage_log SET service_name = 'getLayoutJson' WHERE service_name = 'uploadLayoutJson';

-- Drop uploadLayoutJson from CHECK constraints
ALTER TABLE user_service_access DROP CONSTRAINT IF EXISTS user_service_access_service_name_check;
ALTER TABLE user_service_access ADD CONSTRAINT user_service_access_service_name_check CHECK (service_name IN (
    'getOCR',
    'getSearchablePDF',
    'getAzureSearchablePDF',
    'getLayoutJson',
    'loadToDB',
    'detectDigitalBorn',
    'upload',
    'uploadSearchablePDF',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf'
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
    'uploadSearchablePDF',
    'mathpixJsonService',
    'enhanceLayoutJsonWithMathpixIfPossible',
    'taggingPdf'
));

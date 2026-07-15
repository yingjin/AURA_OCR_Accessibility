-- Grant generateAccessibilityReport to users who already have taggingPdf.
-- Run: psql -U youruser -d yourdb -f migrate_grant_generateAccessibilityReport_to_tagging_users.sql

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'generateAccessibilityReport'
FROM user_service_access
WHERE service_name = 'taggingPdf'
ON CONFLICT (user_id, service_name) DO NOTHING;

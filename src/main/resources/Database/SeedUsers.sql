-- Seed a test user and service access (run after InitDB.sql).
-- Password for user 'icrtest' is 'password' (bcrypt hash below).
-- When creating/updating users in code, always use PasswordEncoder.encode(plainPassword) and store in password_hash.

-- Ensure admin role exists
INSERT INTO roles (role_name) VALUES ('admin') ON CONFLICT (role_name) DO NOTHING;

INSERT INTO users (username, password_hash, active)
VALUES ('icrtest', '$2a$12$tl3URuUyjMWTqEbajSIFsuBhN65e2hBOpGM0vWbEsPxJPjwznuhr.', true)
ON CONFLICT (username) DO NOTHING;

-- Grant admin role to icrtest (so they can add users from the UI)
INSERT INTO user_roles (user_id, role_id)
SELECT u.user_id, r.role_id FROM users u, roles r WHERE u.username = 'icrtest' AND r.role_name = 'admin'
ON CONFLICT (user_id, role_id) DO NOTHING;

-- Grant all ICR services to icrtest (admin user has access to all services)
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getOCR' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getSearchablePDF' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getAzureSearchablePDF' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'getLayoutJson' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'loadToDB' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'detectDigitalBorn' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'upload' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;
-- Grant mathpixJsonService to icrtest so it can be used from the UI
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'mathpixJsonService' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

-- Grant enhanceLayoutJsonWithMathpixIfPossible to icrtest so it can be used from the UI
INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'enhanceLayoutJsonWithMathpixIfPossible' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'taggingPdf' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'exportPageText' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'generateAccessibilityReport' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

INSERT INTO user_service_access (user_id, service_name)
SELECT user_id, 'runPipeline' FROM users WHERE username = 'icrtest'
ON CONFLICT (user_id, service_name) DO NOTHING;

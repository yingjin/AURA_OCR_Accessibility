-- Setup: createuser -P youruser, createdb -O youruser yourdb
-- Run schema: psql -U youruser -d yourdb -f InitDB.sql
-- Dump: pg_dump -U youruser yourdb > yourdb.dump
-- Restore: psql -U youruser yourdb < yourdb.dump
CREATE TABLE project
(
    project_id SERIAL PRIMARY KEY,
    project_name varchar NOT NULL UNIQUE
);

CREATE TABLE bitstream
(
    bitstream_id SERIAL PRIMARY KEY,
    project_id INTEGER REFERENCES project(project_id),
    bitstream_name VARCHAR NOT NULL UNIQUE
);

CREATE TABLE rawdata
(
    rawdata_id SERIAL PRIMARY KEY,
    bitstream_id INTEGER REFERENCES bitstream(bitstream_id),
    page_num INTEGER NOT NULL,
    page_text VARCHAR NOT NULL,
    UNIQUE (bitstream_id, page_num)
);

CREATE INDEX rawdata_bitstream_idx ON rawdata(bitstream_id);

-- Users: login with username + password (store bcrypt/argon2 hash, never plain text)
CREATE TABLE users
(
    user_id SERIAL PRIMARY KEY,
    username VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    active BOOLEAN NOT NULL DEFAULT true
);

-- Roles (e.g. admin, operator, viewer)
CREATE TABLE roles
(
    role_id SERIAL PRIMARY KEY,
    role_name VARCHAR(64) NOT NULL UNIQUE
);

-- Which roles each user has (a user can have multiple roles)
CREATE TABLE user_roles
(
    user_id INTEGER NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    role_id INTEGER NOT NULL REFERENCES roles(role_id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, role_id)
);

CREATE INDEX user_roles_user_idx ON user_roles(user_id);
CREATE INDEX user_roles_role_idx ON user_roles(role_id);

-- Which services each user is allowed to use (getOCR, getSearchablePDF, getAzureSearchablePDF, getLayoutJson, loadToDB, upload, mathpixJsonService, enhanceLayoutJsonWithMathpixIfPossible)
CREATE TABLE user_service_access
(
    user_id INTEGER NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    service_name VARCHAR(64) NOT NULL,
    PRIMARY KEY (user_id, service_name),
    CONSTRAINT valid_service CHECK (service_name IN (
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
        'exportPageText',
        'generateAccessibilityReport',
        'runPipeline'
    ))
);

CREATE INDEX user_service_access_user_idx ON user_service_access(user_id);

-- Usage log: tracks document processing operations
CREATE TABLE usage_log
(
    log_id SERIAL PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(user_id) ON DELETE SET NULL,
    timestamp TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    filename VARCHAR(512) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('failed', 'completed')),
    filesize BIGINT,
    projectname VARCHAR(255),
    service_name VARCHAR(64) NOT NULL CHECK (service_name IN (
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
        'exportPageText',
        'generateAccessibilityReport',
        'runPipeline'
    ))
);

CREATE INDEX usage_log_user_idx ON usage_log(user_id);
CREATE INDEX usage_log_timestamp_idx ON usage_log(timestamp);
CREATE INDEX usage_log_status_idx ON usage_log(status);
CREATE INDEX usage_log_service_idx ON usage_log(service_name);

--- problem when createuser on Orion server and solution
--- createuser: error: could not connect to database template1: FATAL:  Peer authentication failed for user "postgres"
--- The problem is still your pg_hba.conf file*.

---This line:

--- local   all             postgres                                peer
--- Should be:

--- local   all             postgres                                trust
--- After altering this file, don't forget to restart your PostgreSQL server. On Linux: sudo systemctl restart postgresql (on older systems: sudo service postgresql restart).
---postgres=# show hba_file;
 ---           hba_file
---------------------------------
--- /var/lib/pgsql/data/pg_hba.conf

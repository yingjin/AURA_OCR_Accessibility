# AURA OCR Database Schema

This document describes the PostgreSQL schema used by the AURA OCR application. The schema is created by running `InitDB.sql`.

## Overview

The database supports:

- **Document storage (Load to DB):** Projects, bitstreams (files), and raw page text (`project`, `bitstream`, `rawdata`).
- **Authentication and authorization:** Users, roles, and per-user service access (`users`, `roles`, `user_roles`, `user_service_access`).
- **Audit:** Usage logging for OCR and related operations (`usage_log`).

All table and column names use lowercase; multi-word tables use underscores (e.g. `user_roles`).

---

## Tables

### 1. `project`

Stores project (folder) names used when loading document text into the DB.

| Column         | Type    | Constraints        | Description                |
|----------------|---------|--------------------|----------------------------|
| project_id     | SERIAL  | PRIMARY KEY        | Auto-increment id          |
| project_name   | varchar | NOT NULL, UNIQUE   | Name of the project        |

---

### 2. `bitstream`

Represents a document file within a project. One project has many bitstreams.

| Column         | Type         | Constraints        | Description                |
|----------------|--------------|--------------------|----------------------------|
| bitstream_id   | SERIAL       | PRIMARY KEY        | Auto-increment id          |
| project_id     | INTEGER      | REFERENCES project(project_id) | Parent project   |
| bitstream_name | VARCHAR      | NOT NULL, UNIQUE    | File name (unique globally)|

**Indexes:** None beyond primary key.

---

### 3. `rawdata`

Stores extracted page text for a bitstream. One bitstream has many pages.

| Column       | Type    | Constraints                    | Description        |
|--------------|---------|--------------------------------|--------------------|
| rawdata_id   | SERIAL  | PRIMARY KEY                    | Auto-increment id  |
| bitstream_id | INTEGER | REFERENCES bitstream(bitstream_id) | Parent bitstream   |
| page_num     | INTEGER | NOT NULL                       | Page number (1-based) |
| page_text    | VARCHAR | NOT NULL                       | OCR text for the page |

**Constraints:** UNIQUE (bitstream_id, page_num) — one row per page per bitstream.

**Indexes:** `rawdata_bitstream_idx` on `bitstream_id`.

---

### 4. `users`

Application users (login and profile). Passwords are stored as bcrypt hashes; never store plain text.

| Column       | Type                     | Constraints     | Description                    |
|--------------|---------------------------|-----------------|--------------------------------|
| user_id      | SERIAL                    | PRIMARY KEY     | Auto-increment id              |
| username     | VARCHAR(255)              | NOT NULL, UNIQUE| Login name                     |
| password_hash| VARCHAR(255)              | NOT NULL        | Bcrypt (or similar) hash       |
| created_at   | TIMESTAMP WITH TIME ZONE   | DEFAULT now()   | When the user was created      |
| active       | BOOLEAN                   | NOT NULL, DEFAULT true | Whether the account is enabled |

---

### 5. `roles`

Roles that can be assigned to users (e.g. admin, operator). Used for authorization.

| Column   | Type         | Constraints     | Description          |
|----------|--------------|-----------------|----------------------|
| role_id  | SERIAL       | PRIMARY KEY     | Auto-increment id    |
| role_name| VARCHAR(64)  | NOT NULL, UNIQUE| Role name (e.g. admin)|

---

### 6. `user_roles`

Many-to-many: which roles each user has. A user can have multiple roles.

| Column   | Type    | Constraints                    | Description          |
|----------|---------|--------------------------------|----------------------|
| user_id  | INTEGER | NOT NULL, REFERENCES users(user_id) ON DELETE CASCADE | User  |
| role_id  | INTEGER | NOT NULL, REFERENCES roles(role_id) ON DELETE CASCADE | Role  |

**Constraints:** PRIMARY KEY (user_id, role_id).

**Indexes:** `user_roles_user_idx` on `user_id`; `user_roles_role_idx` on `role_id`.

---

### 7. `user_service_access`

Which ICR services each user is allowed to use. One row per (user, service) pair.

| Column       | Type         | Constraints                    | Description          |
|--------------|--------------|--------------------------------|----------------------|
| user_id      | INTEGER      | NOT NULL, REFERENCES users(user_id) ON DELETE CASCADE | User  |
| service_name | VARCHAR(64)  | NOT NULL                       | Service identifier   |

**Constraints:**

- PRIMARY KEY (user_id, service_name).
- CHECK: `service_name` must be one of the values enforced in `InitDB.sql`
  (includes `runPipeline`, `taggingPdf`, `generateAccessibilityReport`, Mathpix
  services, legacy upload aliases, etc.).

**Indexes:** `user_service_access_user_idx` on `user_id`.

---

### 8. `usage_log`

Audit log of document processing (OCR, searchable PDF, layout JSON, etc.). One row per file/operation.

| Column       | Type                     | Constraints     | Description                    |
|--------------|---------------------------|-----------------|--------------------------------|
| log_id       | SERIAL                    | PRIMARY KEY     | Auto-increment id              |
| user_id      | INTEGER                   | NOT NULL, REFERENCES users(user_id) ON DELETE SET NULL | Who ran the job |
| timestamp    | TIMESTAMP WITH TIME ZONE   | DEFAULT now()   | When the operation ran         |
| filename     | VARCHAR(512)              | NOT NULL        | Name of the file processed     |
| status       | VARCHAR(32)               | NOT NULL        | `'completed'` or `'failed'`   |
| filesize     | BIGINT                    | (nullable)      | File size in bytes             |
| projectname  | VARCHAR(255)              | (nullable)      | Project name if applicable     |
| service_name | VARCHAR(64)               | NOT NULL        | Which service was used         |

**Constraints:**

- CHECK: `status` IN (`'failed'`, `'completed'`).
- CHECK: `service_name` matches the same allowed set as `user_service_access` in `InitDB.sql`.

**Indexes:**  
`usage_log_user_idx` (user_id), `usage_log_timestamp_idx` (timestamp), `usage_log_status_idx` (status), `usage_log_service_idx` (service_name).

---

## Relationship Summary

```
project 1 —— * bitstream 1 —— * rawdata
   (project_id)    (bitstream_id)

users 1 —— * user_roles * —— 1 roles
users 1 —— * user_service_access  (service_name is a string, not FK)
users 1 —— * usage_log
```

- **Document chain:** `project` → `bitstream` → `rawdata` (projects contain files; files have per-page text).
- **Auth:** `users` and `roles` are linked by `user_roles`; `user_service_access` grants per-user service permissions.
- **Audit:** `usage_log` references `users` and records which service was used and whether it completed or failed.

---

## Setup and Migration

- **Create schema:**  
  `psql -U youruser -d yourdb -f InitDB.sql`

- **Seed test user (optional):**  
  `psql -U youruser -d yourdb -f SeedUsers.sql`  
  Creates user `icrtest` with password `password` and admin + all services.

- **Rename old tables to this schema:**  
  If you have existing tables with names like `UserRoles` or `userroles`, run:  
  `psql -U youruser -d yourdb -f migrate_table_names_to_lowercase.sql`

---

## Service Names Reference

These values appear in `user_service_access.service_name` and `usage_log.service_name`
(see also `AuraServiceCatalog.java` and the root README):

| Service name | Description |
|--------------|-------------|
| runPipeline | Orchestrated multi-step remediation |
| getOCR | Extract OCR text |
| getSearchablePDF | AURA searchable PDF from layout JSON |
| getAzureSearchablePDF | Azure searchable PDF |
| getLayoutJson | Layout / tables / formulas JSON |
| enhanceLayoutJsonWithMathpixIfPossible | Mathpix formula merge into layout JSON |
| taggingPdf | Tagged / PDF/UA-oriented accessible PDF |
| generateAccessibilityReport | veraPDF accessibility report |
| loadToDB | Load project JSON into DB |
| detectDigitalBorn | Digital-born PDF detection CSV |
| mathpixJsonService | Mathpix JSON for uploads |
| upload | Legacy single-file upload & OCR |
| uploadSearchablePDF | Legacy upload → searchable PDF |
| uploadLayoutJson | Legacy upload → layout JSON |

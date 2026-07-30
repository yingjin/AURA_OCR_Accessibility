# AURA — OCR & PDF Accessibility Toolkit

**AURA** (Accessible Understanding & Remediation Assistant) is an open-source toolkit for OCR, layout analysis, searchable PDF generation, PDF/UA tagging, and accessibility reporting on digital library documents (including scientific PDFs with formulas and figures).

It ships as:

- A **Spring Boot** backend (Java 17) with authenticated REST APIs and async jobs
- A **React** UI for uploading documents, running pipelines, and inspecting results

This repository is intended for researchers, digital library practitioners, and developers who need reproducible document-understanding and accessibility remediation workflows.

> **JCDL Resources Track:** the software is MIT-licensed, self-hosted, and documented so reviewers can run it without contacting the authors. Third-party cloud APIs (Azure, optional Mathpix / OpenAI / Gemini / Claude) require your own keys—see [Required vs optional services](#required-vs-optional-services). Sample tagged PDFs and veraPDF reports: [`docs/sample results/`](docs/sample%20results/).

---

## Table of contents

1. [Features](#features)
2. [Architecture & repository layout](#architecture--repository-layout)
3. [Prerequisites](#prerequisites)
4. [Required vs optional services](#required-vs-optional-services)
5. [Quick start](#quick-start)
6. [Configuration](#configuration)
7. [Database setup](#database-setup)
8. [Running the backend and UI](#running-the-backend-and-ui)
9. [Usage walkthrough](#usage-walkthrough)
10. [Project directory layout](#project-directory-layout)
11. [Services reference](#services-reference)
12. [Creating admin users](#creating-admin-users)
13. [API examples (curl)](#api-examples-curl)
14. [Troubleshooting](#troubleshooting)
15. [License & citation](#license--citation)
16. [Ethics & third-party terms](#ethics--third-party-terms)

---

## Features

| Capability | Description |
|------------|-------------|
| OCR & layout | Azure Document Intelligence for text, tables, formulas (optional), and layout JSON |
| Searchable PDFs | Overlay OCR text into PDF (AURA pipeline and/or Azure searchable PDF) |
| Formula enhancement | Optional Azure formula regions + Mathpix merge into layout JSON (cached with a formulas marker) |
| Figure alt text | Optional OpenAI / Gemini / Claude vision alt text for PDF/UA tagging (opt-in) |
| Accessible PDFs | PDF/UA-2 tagged PDFs via iText: Form XObject page reuse when safe, font rembedding, PNG raster fallback for Unicode-unsafe math fonts; searchable via an invisible text layer from layout JSON |
| Accessibility reports | veraPDF PDF/UA-2 HTML reports |
| Bookmarks | Heading-based outlines with PDF/UA-2 named destinations (opens the bookmarks pane) |
| Batch / pipeline | `runPipeline` orchestrates multi-step remediation |
| Auth & audit | Users, roles, per-service access, usage logging (PostgreSQL) |

---

## Architecture & repository layout

```
AURA_OCR_Accessibility/
├── LICENSE                          # MIT
├── README.md                        # This file
├── CITATION.cff                     # Citation metadata
├── pom.xml                          # Maven / Spring Boot backend
├── bin/createAdmin.sh               # Create or reset admin users
├── src/main/java/.../icr/           # Backend source
├── src/main/resources/
│   ├── application.properties.example
│   ├── application.properties.local.example
│   └── Database/                    # InitDB.sql, SeedUsers.sql, migrations, SCHEMA.md
├── frontend/                        # React + Vite UI
└── docs/
    ├── sample results/              # Originals, Tagged-*.pdf, veraPDF reports
    └── screen shots/                # UI screenshots
```

**Runtime data** (uploads, OCR JSON, tagged PDFs) live under `doci.baseDIR` on disk—not in this repository.

Storage layout per authenticated user:

```
{doci.baseDIR}/{username}/
├── projects/{projectName}/          # Batch project inputs
│   ├── *.pdf
│   ├── layoutJson/                  # Azure / Mathpix-enhanced layout JSON
│   ├── formulaCrops/                # Formula crop PDFs + mapping sidecars
│   ├── mathpixDocs/                 # Mathpix-generated Word (*.docx)
│   ├── searchablePDF/               # OCRed-*.pdf and Tagged-*.pdf
│   ├── json/
│   └── accessibilityReports/
└── .job-staging/{jobId}/            # Temporary upload staging
```

Tagged PDF generation uses the **original** source PDF for page visuals (not `OCRed-*`). Searchability comes from the invisible text layer built from layout JSON; optional `OCRed-*` searchable PDFs remain a separate output.
---

## Prerequisites

| Tool | Version | Notes |
|------|---------|--------|
| **Java** | 17 | Required to build/run the backend (set `JAVA_HOME` to JDK 17) |
| **Maven** | 3.8+ | Use `./mvnw` from the repo root (no global Maven install needed) |
| **Node.js** | 18+ (LTS) | Frontend only |
| **npm** | 9+ | Comes with Node |
| **PostgreSQL** | 14+ | Auth, service grants, usage log, optional Load-to-DB |
| **Azure** account | — | Document Intelligence resource (endpoint + key) |

macOS (Homebrew) example:

```bash
brew install openjdk@17 postgresql@16 node
# Optional: also install a system Maven; otherwise use ./mvnw
brew services start postgresql@16
export JAVA_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null || echo /opt/homebrew/opt/openjdk@17)"
```

Confirm:

```bash
java -version    # 17
./mvnw -v        # Apache Maven via wrapper
node -v
psql --version
```

---

## Required vs optional services

| Service | Config keys | Needed for |
|---------|-------------|------------|
| **Azure Document Intelligence** | `doci.endpoint`, `doci.key` | OCR, layout JSON, searchable PDF, pipeline |
| **PostgreSQL** | `doci.url`, `doci.username`, `doci.password` | Login, authorization, usage logs |
| **Local disk** | `doci.baseDIR` | All file I/O |
| Mathpix (optional) | `doci.mathpix.api_key` (+ optional `doci.mathpix.app_id`) | Formula enhancement / Mathpix JSON |
| OpenAI / Gemini / Claude (optional) | `doci.openai.api_key` / `doci.gemini.api_key` / `doci.claude.api_key`; `doci.alttext.default-provider` | Figure alt text during tagging (opt-in in UI) |
| Azure Computer Vision | `docv.*` | Legacy / unused by current core paths—safe to leave as placeholders |

Without Azure Document Intelligence you can still start the app and log in, but document processing will fail.

---

## Quick start

```bash
# 1. Clone
git clone https://github.com/yingjin/AURA_OCR_Accessibility.git
cd AURA_OCR_Accessibility

# 2. Config (never commit real keys)
cp src/main/resources/application.properties.example \
   src/main/resources/application.properties
# Edit application.properties — fill Azure, Postgres, and baseDIR

mkdir -p /tmp/aura-assetstore   # or any local path
# Set doci.baseDIR=/tmp/aura-assetstore/ in application.properties

# 3. Database
createuser -P pcast            # choose a password; match doci.password
createdb -O pcast pcast
psql -U pcast -d pcast -f src/main/resources/Database/InitDB.sql
psql -U pcast -d pcast -f src/main/resources/Database/SeedUsers.sql
# Seed user: icrtest / password  (change after first login in production)

# 4. Backend
./mvnw spring-boot:run
# → http://localhost:8081

# 5. Frontend (new terminal)
cd frontend && npm install && npm run dev
# → http://localhost:5173
```

Log in as `icrtest` / `password`, open **Services**, upload a PDF, and run **Run AURA Pipeline** or individual steps.

---

## Configuration

### Files

| File | Purpose |
|------|---------|
| `application.properties.example` | Template committed to git |
| `application.properties` | **Your** secrets (gitignored) |
| `application.properties.local.example` | Extra local overlay template |
| `application.properties.local` | Optional local overrides (gitignored) |

```bash
cp src/main/resources/application.properties.example \
   src/main/resources/application.properties
```

Minimum properties:

```properties
server.port=8081
doci.baseDIR=/path/to/aura-assetstore/
doci.endpoint=https://YOUR_RESOURCE.cognitiveservices.azure.com/
doci.key=YOUR_AZURE_DOC_INTELLIGENCE_KEY
doci.url=jdbc:postgresql://localhost:5432/pcast
doci.username=pcast
doci.password=YOUR_LOCAL_DB_PASSWORD
```

Optional Mathpix / OpenAI / Gemini / Claude (see the example files for full keys).

**Local overlay** (keep production `application.properties` on a server, use local overrides on a laptop):

```bash
cp src/main/resources/application.properties.local.example \
   src/main/resources/application.properties.local
./mvnw spring-boot:run \
  -Dspring.config.additional-location=file:./src/main/resources/application.properties.local
```

### UI service list

`doci.ui.display-services` controls which services appear in the Services tab. Empty = all non-legacy services. See `AuraServiceCatalog.java` for ids.

---

## Database setup

Fresh install:

```bash
psql -U pcast -d pcast -f src/main/resources/Database/InitDB.sql
psql -U pcast -d pcast -f src/main/resources/Database/SeedUsers.sql
```

Upgrading an older database: apply the `migrate_*.sql` scripts in `src/main/resources/Database/` as needed (see comments in each file). Schema documentation: [`src/main/resources/Database/SCHEMA.md`](src/main/resources/Database/SCHEMA.md).

**Seed account (development only):**

| Username | Password | Access |
|----------|----------|--------|
| `icrtest` | `password` | Admin + all services |

Create additional admins with [`bin/createAdmin.sh`](bin/createAdmin.sh) after the backend dependencies are available:

```bash
./bin/createAdmin.sh myadmin 'choose-a-strong-password'
```

---

## Running the backend and UI

### Backend

From the repository root:

```bash
./mvnw spring-boot:run
```

Default URL: `http://localhost:8081`.

If you prefer a local Maven install, `mvn spring-boot:run` works the same.

### Frontend

```bash
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173`. Vite proxies API calls to the backend (see `frontend/vite.config.js`).

Production-style static build (served only if you wire it yourself or copy into a web server):

```bash
cd frontend && npm run build
```

---

## Usage walkthrough

1. Start PostgreSQL, configure `application.properties`, start backend + frontend.
2. Sign in (`icrtest` / `password` for the seed user).
3. Open the **Services** tab.
4. **Option A — upload:** choose a PDF and a service (for example `runPipeline`, `getLayoutJson`, or `taggingPdf`). Jobs run asynchronously; use the UI job status to wait for completion.
5. **Option B — project folder:** place PDFs under  
   `{doci.baseDIR}/{username}/projects/{projectName}/`  
   then run a project-scoped service with that project name (for example `demo`).
6. Download or inspect outputs under `layoutJson/`, `searchablePDF/` (including `Tagged-*.pdf`), and `accessibilityReports/`. Sample checked-in outputs are under [`docs/sample results/`](docs/sample%20results/).

**Minimal integration scenario (pipeline):** Upload one scholarly PDF → Run AURA Pipeline with layout + searchable/tagged PDF + accessibility report → retrieve `Tagged-*.pdf` and the veraPDF report. This is the primary end-to-end path reviewers can exercise once Azure credentials are configured.

**Tagging options (UI):** Force refresh deletes cached layout JSON (may preserve formula-rich cache when formulas were present). Enable formulas turns on Azure’s formula feature and regenerates layout if the cache was built without formulas. Enable figure alt text is opt-in when a vision provider key is configured.

---

## Project directory layout

| Path under project | Contents |
|--------------------|----------|
| `*.pdf` (root of project) | Source documents |
| `layoutJson/` | Layout / structure JSON from Document Intelligence (+ Mathpix merges). Used by Layout Visualization and tagging. |
| `formulaCrops/` | Formula crop PDFs (`*_formula_p*.pdf`), `.formula-crops.mapping.json`, and crop Mathpix JSON caches |
| `mathpixDocs/` | Mathpix-generated Word documents (`*.docx`) |
| `searchablePDF/` | `OCRed-*.pdf` (optional searchable overlay) and `Tagged-*.pdf` (PDF/UA) |
| `json/` | OCR JSON (text-oriented) |
| `accessibilityReports/` | Accessibility / veraPDF reports (`Tagged-*-accessibility-report.html`, etc.) |

---

## Services reference

| Service id | Label | Notes |
|------------|-------|--------|
| `runPipeline` | Run AURA Pipeline | Orchestrates selected steps |
| `getOCR` | Get OCR | Text / JSON OCR |
| `getSearchablePDF` | Get AURA Searchable PDF | Layout + PDFBox overlay → `OCRed-*.pdf` |
| `getAzureSearchablePDF` | Get Azure Searchable PDF | Azure API searchable PDF |
| `getLayoutJson` | Get Layout JSON | Tables, formulas, regions; optional formulas feature + cache marker |
| `enhanceLayoutJsonWithMathpixIfPossible` | Enhance Layout JSON (Mathpix) | Needs Mathpix key |
| `taggingPdf` | Get Accessible PDF (PDF/UA-2) | Tags from **original** PDF + layout JSON; optional vision LLM for figure alt text |
| `generateAccessibilityReport` | Generate Accessibility Report | veraPDF PDF/UA-2 HTML |
| `loadToDB` | Load to DB | Persist page text |
| `detectDigitalBorn` | Detect digital-born PDFs (CSV) | Classification report |
| `mathpixJsonService` | Upload & Mathpix JSON | Needs Mathpix key |

Legacy upload aliases may still appear in grants/logs but are hidden from the default Services tab.

---

## Creating admin users

```bash
# Interactive
./bin/createAdmin.sh

# Non-interactive
./bin/createAdmin.sh alice 'secure-password'
```

Requires `doci.url` / `doci.username` / `doci.password` in `application.properties` (or `DOCI_URL` / `DOCI_USERNAME` / `DOCI_PASSWORD` env overrides). The script uses `mvn` (or `./mvnw` if present).

---

## API examples (curl)

Most processing endpoints require an authenticated session (cookie after login). Prefer the React UI for jobs. For smoke-testing when already authenticated:

```bash
# After obtaining a session cookie via /login
curl -b cookies.txt \
  "http://localhost:8081/getLayoutJson?project=demo"
```

Health of the stack: reach `http://localhost:8081` and `http://localhost:5173`, then log in.

---

## Troubleshooting

| Symptom | What to check |
|---------|----------------|
| App fails at startup on DB | Postgres running; URL/user/password; `InitDB.sql` applied |
| Login fails | SeedUsers applied; password; user `active` |
| OCR / layout fails | Azure `doci.endpoint` / `doci.key`; network to Azure |
| Layout has no formulas | Enable formulas in the UI; force refresh if cache was built without formulas |
| Empty Services list | `doci.ui.display-services` and `user_service_access` grants |
| Frontend shows stale UI | `cd frontend && rm -rf node_modules/.vite && npm run dev`, hard-refresh browser |
| `createAdmin.sh` fails | Run from repo root with `./mvnw` present (or install Maven); config present |
| Permission / path errors | Writable `doci.baseDIR`; no `..` in project names |
| Acrobat “error on this page” | Prefer regenerated `Tagged-*.pdf` after recent tagging fixes (PNG instead of JPX rasters; Form XObject reuse) |
| Bookmarks not visible | Open the Bookmarks pane (tagged PDFs set `PageMode` to UseOutlines when headings exist) |
| Opened wrong accessibility report | Use `Tagged-*-accessibility-report.html`, not the report named after the untagged source |

More frontend tips: [`frontend/README.md`](frontend/README.md).
---

## License & citation

This software is released under the [MIT License](LICENSE).

Please cite this repository when you use it in research (update the DOI/URL after you publish a Zenodo archive or the camera-ready paper):

```bibtex
@software{aura_ocr_accessibility,
  title        = {AURA: OCR and PDF Accessibility Toolkit},
  author       = {{Rice University}},
  year         = {2026},
  url          = {https://github.com/yingjin/AURA_OCR_Accessibility},
  license      = {MIT}
}
```

Structured citation metadata: [`CITATION.cff`](CITATION.cff).

---

## Ethics & third-party terms

- Do not upload documents you are not authorized to process.
- Azure, Mathpix, OpenAI, Gemini, and Claude process submitted document content under **their** terms and privacy policies; configure retention and region appropriately for your institution.
- Human-subject or sensitive materials may require IRB / institutional approval under [ACM research ethics](https://www.acm.org/code-of-ethics) expectations (as referenced by [JCDL 2026 Call for Resources](https://2026.jcdl.org/call-for-resources/)).
- Rotate any API keys that were ever committed or shared; keep secrets only in gitignored property files or a secret manager.

### Maintenance

Issues and pull requests are welcome. For the resource paper / artifact, prefer reporting setup problems via the public GitHub issue tracker so reproductions stay discoverable.

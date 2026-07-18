# JCDL 2026 Resources Track — paper outline (AURA)

Short writing guide for a **2–4 page** (excluding references) ACM `sigconf` resource paper on this repository. Official call: [JCDL 2026 Call for Resources](https://2026.jcdl.org/call-for-resources/).

**Artifact:** https://github.com/yingjin/AURA_OCR_Accessibility (MIT)  
**Deadline:** submission 31 July 2026 AoE; notification 31 Aug; camera-ready 10 Sep.

---

## Suggested page budget

| Pages | Section | Purpose |
|------:|---------|---------|
| ~0.5 | 1. Introduction & motivation | Problem + who benefits |
| ~0.75–1 | 2. Related resources | Contrast existing OCR / PDF/UA tools |
| ~1–1.25 | 3. Design & architecture | What AURA is and how it is structured |
| ~0.5–0.75 | 4. Usage scenario | Concrete end-to-end example (required-style content) |
| ~0.5 | 5. Availability, reuse & maintenance | License, docs, deps, longevity |
| ~0.25–0.5 | 6. Impact & conclusions | Research/practice enabled + next steps |
| — | References | Not counted in the 2–4 pages |

Aim for **3 pages** of body if figures/tables are dense; expand to **4** if you include a small architecture figure and a services table.

---

## Section-by-section outline (AURA-specific)

### 1. Introduction and motivation

**Track asks for:** motivation, target users, impact teaser.

Draft bullets:

- Digital libraries hold large volumes of scanned and born-digital PDFs that fail accessibility and reuse goals (search, screen readers, remediation cost).
- Scholarly PDFs add formulas, figures, and complex layout that generic OCR pipelines under-serve.
- **AURA** packages OCR → layout → searchable / tagged PDF → accessibility reporting as a **reusable, self-hosted pipeline** with UI + APIs.
- **Target users:** digital library technologists, repository managers, accessibility specialists, DH / document-understanding researchers.
- One sentence on openness: public GitHub, MIT, README quick start; third-party APIs (Azure; optional Mathpix/OpenAI) use the *reviewer’s* keys.

### 2. Related resources (novelty)

**Review criterion: Novelty** — significant new contribution or substantial improvement.

Position AURA against (pick 3–5; do not over-survey):

| Class | Examples to contrast | AURA difference (fill with your wording) |
|-------|----------------------|------------------------------------------|
| Cloud OCR only | Azure DI / Google / AWS consoles | Batch + auth + library-oriented project layout |
| PDF remediation suites | Commercial PDF/UA tools | Open pipeline + layout JSON + reports |
| Research OCR toolkits | OCR-D, Tesseract stacks | End-to-end searchable + tagged PDF + UI |
| Layout / formula tools | Mathpix alone, layout parsers alone | Optional Mathpix *merged into* Azure layout |

State novelty clearly in 2–3 sentences: **integrated remediation workflow** for DL collections (pipeline orchestration, per-user project storage, PDF/UA tagging path, veraPDF reports), not a new OCR model.

### 3. Design, structure, and functionality

**Track asks for:** design, structure, intended usage.

Suggested subsections:

1. **Architecture** — Spring Boot backend (Java 17), React UI, PostgreSQL (auth / grants / usage log), disk asset store under `doci.baseDIR/{username}/projects/...`.
2. **Service catalog** — compact table: `runPipeline`, `getLayoutJson`, `getSearchablePDF`, `taggingPdf`, `generateAccessibilityReport`, optional Mathpix / OpenAI steps (see root README).
3. **Pipeline** — upload or project folder → layout JSON → searchable / `Tagged-*.pdf` → accessibility report.
4. **Extensibility** — service grants, `doci.ui.display-services`, async jobs.

One figure works well here: boxes for UI → API → Azure DI → outputs (`layoutJson/`, `searchablePDF/`, `accessibilityReports/`).

### 4. Usage example / integration scenario

**Track encourages:** a usage example. **Review criterion: Utility.**

Recommended scenario (mirror README quick start; keep paper self-contained):

1. Configure `application.properties` from the committed example (Azure DI + Postgres + `baseDIR`).
2. Init DB (`InitDB.sql`, `SeedUsers.sql`).
3. Run backend + frontend; log in.
4. Run **Run AURA Pipeline** on one scholarly PDF.
5. Retrieve `Tagged-*.pdf` and the accessibility report; optionally note layout JSON for downstream research.

Mention setup docs live in the repository README; do **not** paste long shell transcripts in the paper—point to the repo.

### 5. Availability, documentation, and FAIR-aligned reuse

**Review criterion: Availability** (+ FAIR language for software, even though this is not a dataset).

| Principle | What to claim for AURA |
|-----------|-------------------------|
| Findable | Public GitHub URL; `CITATION.cff`; (optional) Zenodo DOI for a tagged release |
| Accessible | Clone without login; MIT license; no paywall for the code |
| Interoperable | REST + layout JSON + standard PDF outputs; ACM ethics note for third-party APIs |
| Reusable | README, example configs, seed user for demos, explicit required vs optional services |

Be honest about **dependencies:** Azure Document Intelligence is required for core OCR/layout; Mathpix/OpenAI are optional. Reviewers must bring their own cloud keys—this is normal for resource papers and should be stated once.

**Ethics:** software does not ship human-subject data; users remain responsible for documents they upload and for cloud-vendor terms.

### 6. Impact, maintenance, and conclusions

**Review criterion: Impact.**

- Enables reproducible accessibility remediation experiments on repository corpora.
- Supports comparative studies (Azure searchable PDF vs AURA overlay; with/without Mathpix formula merge; tagging quality via veraPDF).
- Maintenance plan: GitHub issues; versioned releases; note institutional home (Rice) if appropriate.
- Close with one sentence on future work (e.g., more layout backends, evaluation suite, Docker compose)—only if you will actually pursue them.

---

## Reviewer checklist (map claims → evidence)

Before submit, ensure the paper + repo jointly cover:

| Criterion | Paper claims | Repo evidence |
|-----------|--------------|---------------|
| Novelty | Integrated DL accessibility pipeline | Architecture + services sections / figure |
| Availability | Public URL, MIT, no login barrier | GitHub public; `LICENSE`; working clone |
| Utility | Setup + usage scenario | `README.md` quick start; this outline’s §4 |
| Impact | Research/practice enabled | §6 + concrete scenario |

Also confirm (call rules):

- [ ] 2–4 pages body, ACM `sigconf`, English PDF  
- [ ] Single-blind: names and affiliations on the manuscript  
- [ ] Author list frozen at submission; ORCID for all authors  
- [ ] Resource public **at submission time** (already true for this repo)  
- [ ] If AI tools built core artifacts used in the paper’s claims, disclose in Methods per ACM authorship policy  

---

## Suggested one-paragraph abstract (starter)

> We present AURA, an open-source toolkit for OCR, layout analysis, searchable and tagged PDF generation, and accessibility reporting for digital library collections. AURA combines a Spring Boot service layer and React interface to run configurable remediation pipelines over project folders, with optional formula and figure enrichment via third-party APIs. The MIT-licensed software, documentation, and configuration templates are publicly available so practitioners and researchers can reproduce end-to-end PDF accessibility workflows on their own corpora.

Edit for your institutional voice and any evaluation numbers you add.

---

## Supplementary materials (optional but helpful)

- Tag a GitHub release and archive on Zenodo; put the DOI in the paper and `CITATION.cff`.
- Short demo video (pipeline on one PDF) linked from the paper and README.
- Do **not** submit credentials or institution-only documents as supplements.

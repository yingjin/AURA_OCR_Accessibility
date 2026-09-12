> **Editing notes (keep this block):** In-text citations are numbered like `\cite{kumar2024crisis}` or `\cite{kumar2024crisis,rozej2026repositories}`. Do **not** expand them into author names. Do **not** renumber them or delete the **CITATION-KEY-MAP** section at the end. Leave figure captions/images in place. When finished, download as `.docx` into `docs/paper/AURA_JCDL_edited.docx` and ask to convert back to `main.tex`.

**Authors:** Ying Jin; Jana Robert Oragbon; Devin Von Arx; Alexa Seaton; Sean Smith; Kenneth Evans

**Emails:** ying.jin@rice.edu; jr215@rice.edu; dav8@rice.edu; ams37@rice.edu; mrsmith@rice.edu; ke1@rice.edu

# Abstract

Recent advances in document AI and large language models have created new opportunities for automating accessibility remediation of digital assets in higher education institutions (HEIs). However, large, heterogeneous, and image-rich PDF collections---including electronic theses and dissertations (ETDs), archival materials, handwritten documents, and STEM publications---remain challenging for fully automated remediation due to complex layouts, mathematical expressions, tables, figures, and embedded images. Accessibility compliance remains rare among scholarly PDFs \cite{kumar2024crisis,rozej2026repositories}, while manual remediation is expensive at scale and existing automated solutions often hide intermediate decisions or require coordinating many specialized tools \cite{carnegie2025workflows}.

This resource presents **AURA** (Accessible Understanding & Remediation Assistant), an open-source, self-hosted workflow for PDF accessibility remediation in digital libraries \cite{aura2026}. Rather than introducing a new OCR or accessibility algorithm, AURA orchestrates document analysis, OCR, optional mathematical formula enrichment, optional AI-assisted figure description, structural PDF tagging, and PDF/UA-2 validation into a transparent and reproducible pipeline. Intermediate artifacts---layout JSON, searchable PDFs, validation reports, and optional formula crops---remain available for inspection and institutional customization. By combining extensibility, reproducibility, and institutional configurability, AURA enables libraries and archives to develop scalable remediation workflows aligned with local collections, technical environments, and compliance requirements such as ADA Title II \cite{doj2024titleii}.

# Introduction

Digital libraries preserve and provide access to scholarly, educational, and cultural materials. Higher education institutions rely heavily on PDFs---ETDs, archival collections, course materials, and research publications---to support teaching and research. Ensuring these resources are accessible is an increasingly important aspect of digital stewardship, particularly in light of ADA Title II requirements for accessible digital content from public entities \cite{doj2024titleii,wcag21}.

PDFs primarily encode visual appearance rather than logical structure. Remediation therefore requires reconstructing reading order, headings, tables, figures, mathematical expressions, and other semantic elements that assistive technologies depend on. These difficulties are amplified in heterogeneous digital-library collections that contain scanned pages, handwritten content, image-rich materials, and STEM documents with complex notation. Although OCR, layout analysis, formula recognition, and AI-generated alternative text have advanced rapidly, accessibility compliance across scholarly PDF collections remains rare \cite{kumar2024crisis,rozej2026repositories,wang2021improving}, and manual remediation remains prohibitively expensive at institutional scale.

The core obstacle is not the absence of specialized tools, but the lack of open, transparent, and reproducible workflows that integrate them. OCR engines, document analysis services, formula recognition systems, tagging libraries, and validators are usually developed and evaluated in isolation. Institutions must assemble ad-hoc pipelines with undocumented processing decisions that are difficult to reproduce, audit, or adapt to local requirements.

**AURA** addresses this gap by providing an open-source, self-hosted workflow that orchestrates layout analysis, OCR (including handwritten content), optional mathematical formula enrichment, optional AI-assisted figure description, structural PDF tagging, and automated PDF/UA-2 validation \cite{aura2026,iso14289-2}. The system is organized around a shared intermediate layout representation and deliberately exposes intermediate artifacts so institutions can inspect processing decisions, verify results, and configure or extend selected stages. Designed for parallel background processing, AURA supports single-file or batch submission, continues after logout, and delivers remediated PDFs and supporting artifacts through a download portal.

This paper makes four primary contributions: (1) an open, integrated accessibility remediation workflow unifying document analysis, OCR, optional formula enrichment, optional AI-assisted alternative text, structural tagging, and validation; (2) an extensible architecture centered on a shared intermediate representation that supports consistent downstream processing and component substitution; (3) a transparent processing framework that exposes intermediate artifacts for quality assurance rather than treating remediation as a black box; and (4) a publicly available software resource for self-hosted institutional deployment and community extension.

# Related Work

AURA is positioned as an accessibility remediation *workflow* rather than a new recognition algorithm. Table \[ref:tab:related\] compares representative resources.

### OCR and searchable PDF generation.

OCRmyPDF \cite{ocrmypdf} integrates Tesseract \cite{smith2007tesseract} to produce searchable PDFs and substantially improves text accessibility, but it does not reconstruct higher-level semantics such as headings, figures, tables, or formulas. Cloud document analysis services such as Azure Document Intelligence \cite{azuredi} improve OCR through layout analysis and structured understanding, yet they function as analysis services rather than complete remediation workflows.

### Accessibility remediation tools.

CommonLook PDF \cite{commonlook} and Adobe Acrobat \cite{acrobat} support evaluating and repairing PDF accessibility against PDF/UA and WCAG. The ASU PDF Accessibility Solutions project \cite{asupdfaccessibility} provides an open-source, AWS-hosted workflow combining commercial cloud services for batch remediation. These systems demonstrate the value of combining technologies, yet they often provide limited visibility into intermediate decisions or are tied to proprietary licenses or cloud infrastructures.

### Specialized enrichment.

Mathpix \cite{mathpix} improves recognition of mathematical notation, while multimodal LLMs can generate figure alternate text \cite{kumar2025benchmarking}. These tools address isolated stages; institutions must still coordinate, validate, and incorporate them into remediation pipelines.

### Workflow integration.

The remaining challenge is integrating heterogeneous components into transparent, reproducible workflows adaptable to diverse collections \cite{carnegie2025workflows}. AURA coordinates analysis, OCR, optional formula and figure enrichment, structural tagging, and validation within a unified pipeline, incorporating specialized tools as configurable stages while exposing intermediate artifacts for inspection and extension.

    \begin{table*}[t]
      \centering
      \caption{Comparison of related PDF OCR / accessibility resources}

      \setlength{\tabcolsep}{3pt}
      \begin{tabular}{p{2.2cm}cccc}
        \toprule
        Capability & OCRmyPDF & CommonLook & ASU & AURA \\
        \midrule
        Workflow scope & OCR & Accessibility repair & Integrated cloud & Integrated open \\
        Open source & yes & no & yes & yes \\
        Document layout analysis & Limited & yes & yes & yes \\
        Formula enrichment & no & no & no & Optional \\
        AI figure description & no & Limited & yes & Optional / configurable \\
        Structural PDF tagging & no & yes & yes & yes \\
        Intermediate artifacts exposed & Limited & Limited & Limited & yes \\
        Self-hosted / limited cloud & yes & no & no & yes (layout via Azure) \\
        Accessibility validation & External & yes & yes & yes (veraPDF) \\
        \bottomrule
      \end{tabular}
    \end{table*}

# System Overview and Design Principles

AURA turns heterogeneous PDF collections---scanned pages, born-digital documents, transcripts, ETDs, and related materials---into searchable and PDF/UA-oriented tagged outputs with automated validation. It comprises a Spring Boot backend (Java 17), a React interface, PostgreSQL for authentication and usage logging, and a configurable asset store under institutional control. Long-running work executes as asynchronous jobs so operators can submit single files or project folders and retrieve results later.

![AURA workflow: selectable services for digital-born reporting, searchable PDF generation (Azure layout + optional Mathpix), accessible PDF tagging (optional vision-model alt text + iText), and veraPDF validation, with intermediate artifacts stored for inspection.](media/rId16.png){width="5.833333333333333in" height="5.229633639545057in"}

\<!-- fig:fig:arch --\>

The architecture is organized around a shared intermediate representation from Azure Document Intelligence layout analysis \cite{azuredi}. Downstream services consume this representation rather than operating only on opaque binary PDFs. Figure \[ref:fig:arch\] summarizes the main options. Digital-born detection is optional and writes a CSV report. Searchable PDF generation (layout analysis, optional Mathpix formula enrichment, and text-layer merge) can run independently. Accessible PDF production may be requested on its own: if the document is not yet searchable, the system applies OCR (with optional formula enrichment) before building a structure tree with iText \cite{itext}; figure alternate text via OpenAI, Gemini, or Claude is *optional* and runs only when a provider key is configured and the operator enables it. veraPDF \cite{verapdf} then produces an HTML report against a PDF/UA-2--oriented profile \cite{iso14289-2}. Major artifacts---layout JSON, formula crops, searchable and tagged PDFs, and validation reports---are retained for inspection, including layout visualization overlays (Figure \[ref:fig:viz\]).

Design principles include **transparency** (exposed intermediates), **configurability** (enable or skip formula enrichment, alternate text, and individual services), **institutional control** (self-hosted storage; only layout analysis and optional region crops leave the local environment), **extensibility** (modular service catalog and tagging hooks), and **format preservation** (PDF outputs targeting PDF/UA-2 compliance verified in-loop).

# Accessibility Remediation Workflow

AURA exposes remediation as selectable services rather than a single fixed pipeline. Operators may run steps independently or in combination. Jobs execute asynchronously; results and intermediates are written to per-user storage and retrieved through a Downloads view.

**Digital-born detection** is optional and writes a CSV classification report. **Searchable PDF generation** is optional: Azure layout/OCR runs, formula regions may optionally be cropped and enriched with Mathpix \cite{mathpix}, and a text-layered searchable PDF is produced while preserving visual appearance. **Accessible (tagged) PDF production** can be requested alone. The system determines whether a usable text layer exists; if not, it applies OCR (again with optional Mathpix) before structural tagging. When enabled, figure crops with surrounding context are sent to a chosen vision model to generate alternate text that is merged into the tagged output. **Accessibility validation** runs veraPDF and emits an HTML report. Across all paths, intermediates remain available so operators can inspect OCR and formula overlays, review alternate text, and verify compliance before deposit.

# Implementation and Deployment

AURA is implemented as a Spring Boot backend with a React frontend and PostgreSQL for authentication, per-service access control, and usage logging. Artifacts are stored under a configurable base directory organized by user and optional project folder. An asynchronous job manager returns immediately, continues independently of the HTTP session, and surfaces completed outputs for single-file or batch retrieval.

Deployment is self-hosted. Operators supply Azure Document Intelligence credentials (required), PostgreSQL settings, and a writable asset directory. Mathpix and vision-model keys are optional and needed only when formula enrichment or figure alternate text is enabled. Example configuration templates, database scripts, a seed account, and admin-user utilities are provided; the public README documents quick start, services, and troubleshooting. The MIT-licensed source, documentation, sample inputs/outputs, and templates are published so other institutions can reproduce the workflow without contacting the authors \cite{aura2026,fair2016}. **Availability.** AURA v1.0.0 is released under the MIT license at <https://github.com/yingjin/AURA_OCR_Accessibility>, with configuration templates, database scripts, sample inputs and outputs under `docs/sample results/`, and interface screenshots under `docs/screen shots/`, so institutions can reproduce the workflow without contacting the authors \cite{aura2026,fair2016}.

# Evaluation / Use Cases

We illustrate AURA with representative digital-library materials rather than a large-scale quantitative benchmark. Samples include a full oral-history transcript (PCAST; public license), a scholarly ETD-style document with complex layout, and pages containing handwritten formulas (Rice Research Repository ETD collections; public license). For each, the system can produce layout JSON, an optional searchable text layer, a tagged PDF, and a veraPDF accessibility report.

In the transcript example, the tagged output passes a PDF/UA-2--oriented veraPDF validation profile with no failed checks, providing an end-to-end path from source PDF to validated accessible file. Figure \[ref:fig:verapdf\] shows the same pattern on a formula-bearing sample: the original PDF fails many PDF/UA-2 checks (missing structure tree, metadata, and related requirements), while the AURA-tagged output passes with zero failed checks. The handwritten-formula sample also exercises optional Mathpix enrichment and layout visualization (Figure \[ref:fig:viz\]). The scholarly document case shows structural tagging and optional figure alternate-text generation when vision-model keys are configured. Exposed intermediates support rapid quality review and selective re-processing; residual errors on complex tables, ambiguous figures, and irregular layouts may still require human review. Sample originals, tagged outputs, validation reports, and interface screenshots are included in the public repository under `docs/sample results/`.

![veraPDF PDF/UA-2 reports for a sample document: (a) original source fails validation; (b) AURA-tagged output passes with no failed checks.](media/rId23.png){width="5.833333333333333in" height="4.832012248468941in"}

\<!-- fig:fig:verapdf --\>

![Layout visualization overlaying formula recognition results on a sample page. Intermediate JSON and crops remain available for review.](media/rId26.png){width="5.833333333333333in" height="3.1047036307961506in"}

\<!-- fig:fig:viz --\>

# Discussion, Limitations, and Future Work

AURA's main contribution is organizational rather than algorithmic: it packages layout analysis, optional formula and figure enrichment, searchable and tagged PDF generation, and in-loop validation into a self-hosted workflow that exposes intermediate artifacts. Relative to OCRmyPDF it adds structural tagging and validation; relative to commercial suites it prioritizes openness and inspectability; relative to cloud-centric pipelines it keeps storage and orchestration under local control while allowing selective external enrichment.

Limitations remain. Core layout analysis depends on Azure Document Intelligence. Vision-model alternate text still requires human review for complex figures. Irregular layouts and intricate tables can produce residual tagging errors. AURA is therefore a scalable first-pass and quality-assurance aid, not a complete substitute for professional accessibility review of every document.

For digital libraries facing ADA Title II and similar requirements, the practical impact is the ability to run batch or project-scoped remediation on institutional infrastructure, retain auditable intermediates, and decide which optional services to enable. Future work includes alternative layout backends, richer table handling, shared evaluation corpora, and community extensions. We presented AURA as an open toolkit whose contribution is a transparent, institutionally controllable workflow for heterogeneous PDFs, released under MIT so libraries and researchers can reproduce and extend large-scale accessibility remediation pipelines.

Future work will focus on reducing dependence on a single document-analysis backend by supporting additional layout analysis engines and OCR services. We also plan to improve semantic reconstruction of complex tables, lists, and multi-column layouts, which remain challenging for automated remediation. Another direction is to integrate learning-based quality assessment that automatically identifies pages requiring human review, enabling more efficient large-scale remediation.

Beyond algorithmic improvements, we envision AURA evolving into a community platform. Planned extensions include standardized benchmark datasets for accessibility remediation, plug-in interfaces for integrating new OCR, document understanding, and multimodal models, and reproducible evaluation pipelines that allow institutions to compare alternative remediation strategies on diverse digital library collections.

Rather than proposing another recognition model, AURA provides an open foundation upon which future accessibility tools and document understanding models can be integrated, evaluated, and deployed in institutional digital library workflows.

# Acknowledgments

We thank colleagues and collaborators who provided feedback on the toolkit and documentation.

# References

\[1\] Kumar, Anukriti and Wang, Lucy Lu. Uncovering the New Accessibility Crisis in Scholarly PDFs. 2024.

\[2\] Ro.z. PDF. 2026.

\[3\] Carnegie, Isobel R. S. and Cutler, Christina. Identifying the best web accessibility workflows for legacy archival description data. 2025.

\[4\] Rice University. AURA. 2026.

\[5\] U.S. Department of Justice. Nondiscrimination on the Basis of Disability; Accessibility of Web Information and Services of State and Local Government Entities. 2024.

\[6\] World Wide Web Consortium. Web Content Accessibility Guidelines (WCAG. 2018.

\[7\] Wang, Lucy Lu and Cachola, Isabel and Bragg, Jonathan and Cheng, Evie Yu-Yen and Haupt, Chelsea and Latzke, Matt and Kuehl, Bailey and van Zuylen, Madeleine and Wagner, Linda and Weld, Daniel S.. Improving the Accessibility of Scientific Documents: Current State, User Needs, and a System Solution to Enhance Scientific PDF. 2021.

\[8\] International Organization for Standardization. ISO. 2024.

\[9\] OCRmyPDF Contributors. OCRmyPDF. 2024.

\[10\] Smith, Ray. An Overview of the Tesseract. 2007.

\[11\] Microsoft. Azure. 2024.

\[12\] Allyant. CommonLook. 2024.

\[13\] Adobe. Adobe. 2024.

\[14\] Arizona State University AI Cloud Innovation Center. PDF. 2025.

\[15\] Mathpix. Mathpix. 2024.

\[16\] Kumar, Anukriti and Padath, Tanushree and Wang, Lucy Lu. Benchmarking PDF. 2025.

\[17\] Apryse. iText. 2024.

\[18\] veraPDF Consortium. veraPDF. 2024.

\[19\] Wilkinson, Mark D. and others. The FAIR. 2016.

# CITATION-KEY-MAP (do not edit)

Required for converting back to LaTeX. Leave numbers and keys unchanged.

1 = kumar2024crisis 2 = rozej2026repositories 3 = carnegie2025workflows 4 = aura2026 5 = doj2024titleii 6 = wcag21 7 = wang2021improving 8 = iso14289-2 9 = ocrmypdf 10 = smith2007tesseract 11 = azuredi 12 = commonlook 13 = acrobat 14 = asupdfaccessibility 15 = mathpix 16 = kumar2025benchmarking 17 = itext 18 = verapdf 19 = fair2016

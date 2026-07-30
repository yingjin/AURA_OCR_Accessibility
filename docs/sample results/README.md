# Sample results

Example inputs and AURA outputs for review (aligned with the current PDF/UA tagging pipeline: Form XObject reuse where safe, PNG raster fallback for Unicode-unsafe math fonts, invisible searchable text from layout JSON).

| Sample | Original | Tagged PDF | veraPDF report |
|--------|----------|------------|----------------|
| `augustine_full_transcript.pdf` | yes | yes | yes |
| `CHEN-DOCUMENT-2023.pdf` | yes | yes | yes |
| `handwritten_formulas.pdf` | yes | yes | yes |

Open the **`Tagged-*-accessibility-report.html`** files (not reports named only after the untagged source PDF).

## Provenance

| Sample | Source | License |
|--------|--------|---------|
| `augustine_full_transcript.pdf` | PCAST project | Public license |
| `CHEN-DOCUMENT-2023.pdf` | [Rice Research Repository](https://repository.rice.edu) ETD collections | Public license |
| `handwritten_formulas.pdf` | [Rice Research Repository](https://repository.rice.edu) ETD collections | Public license |

## Layout

| Folder / file | Contents |
|---------------|----------|
| [`original pdfs/`](original%20pdfs/) | Source PDFs |
| [`tagged pdfs/`](tagged%20pdfs/) | `Tagged-*.pdf` outputs |
| [`vera_pdf_reports/`](vera_pdf_reports/) | PDF/UA-2 HTML reports for the tagged PDFs |
| [`digital_born_report.csv`](digital_born_report.csv) | Digital-born detection summary |

Also see UI screenshots under [`../screen shots/`](../screen%20shots/).

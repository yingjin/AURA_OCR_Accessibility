# JCDL Resources paper (ACM `sigconf`)

Ready-to-edit LaTeX aligned with the draft PDF
`AURA_ An Open, Integrated Workflow for PDF Accessibility Remediation in Digital Libraries.pdf`.

## Files

| File | Purpose |
|------|---------|
| `main.tex` | Full draft (`sigconf`) |
| `references.bib` | Bibliography from the draft |
| `figures/` | Workflow, UI, veraPDF, formula visualization |
| `AURA_JCDL_draft.docx` | Upload to Google Docs for prose editing (numbered cites) |
| `ROUNDTRIP.md` | How to edit in Google Docs and convert back to `main.tex` |

## Google Docs editing

Upload `AURA_JCDL_draft.docx`. Keep citations as `[1]`, `[1, 2]`—do not expand to author names. Leave the **CITATION-KEY-MAP** section intact. See `ROUNDTRIP.md`.

When finished, download as `AURA_JCDL_edited.docx` and ask to convert back to `main.tex`.

## Overleaf

1. Start the ACM SIG Proceedings (`sigconf`) template.
2. Upload `main.tex`, `references.bib`, and figures under `figures/`.
3. Compiler: **pdfLaTeX** → BibTeX → pdfLaTeX ×2.
4. Trim to **2–4 pages** excluding references if needed.

## Local

```bash
cd docs/paper
pdflatex main
bibtex main
pdflatex main
pdflatex main
```

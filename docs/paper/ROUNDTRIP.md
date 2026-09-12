# Google Docs ↔ LaTeX round-trip

Keep citations as **numbers** (`[1]`, `[1, 2]`). Do not expand them to author names.

## Edit in Google Docs

1. Upload `AURA_JCDL_draft.docx` to Drive → **Open with Google Docs**.
2. Edit prose freely.
3. **Do not** expand, renumber, or delete citation numbers.
4. **Do not** delete the final **CITATION-KEY-MAP** section.
5. Leave figures/captions in place when possible.
6. When done: **File → Download → Microsoft Word (.docx)**  
   Save as `docs/paper/AURA_JCDL_edited.docx`.

## Convert back to `main.tex`

Ask in chat, for example:

> Convert `docs/paper/AURA_JCDL_edited.docx` back into `main.tex`

Or run locally:

```bash
cd docs/paper
python3 import_from_google_docs.py AURA_JCDL_edited.docx
```

That restores `\cite{...}` into `AURA_JCDL_from_edit.md`. The agent then merges wording into `main.tex` (preamble, ACM metadata, and `\cite` keys stay correct via `citation-map.json`).

## Re-export after LaTeX changes

```bash
cd docs/paper
python3 export_for_google_docs.py
```

## Files

| File | Role |
|------|------|
| `main.tex` / `references.bib` | Source of truth for submission |
| `AURA_JCDL_draft.docx` | Upload this to Google Docs |
| `AURA_JCDL_for_google_docs.md` | Same content as markdown |
| `citation-map.json` | `[n]` → BibTeX key |
| `AURA_JCDL_edited.docx` | Your download from Google Docs |
| `AURA_JCDL_from_edit.md` | Intermediate after import |

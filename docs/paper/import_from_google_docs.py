#!/usr/bin/env python3
"""Convert an edited Google-Docs DOCX/Markdown back toward LaTeX citations.

Restores [1] / [1, 2] markers to \\cite{key} using CITATION-KEY-MAP or citation-map.json.
Writes AURA_JCDL_from_edit.md (with \\cite restored) for merging into main.tex.

Usage:
  python3 import_from_google_docs.py AURA_JCDL_edited.docx
  python3 import_from_google_docs.py AURA_JCDL_for_google_docs.md
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def load_map_from_json() -> dict[int, str]:
    data = json.loads((ROOT / "citation-map.json").read_text())
    return {int(k): v for k, v in data.items()}


def load_map_from_text(text: str) -> dict[int, str] | None:
    m = re.search(
        r"#\s*CITATION-KEY-MAP.*?\n([\s\S]*?)(?:\Z)",
        text,
        re.I,
    )
    if not m:
        return None
    block = m.group(1)
    out: dict[int, str] = {}
    for line in block.splitlines():
        mm = re.match(r"\s*(\d+)\s*=\s*(\S+)\s*$", line)
        if mm:
            out[int(mm.group(1))] = mm.group(2)
    return out or None


def numbers_to_cite(text: str, num_to_key: dict[int, str]) -> str:
    def repl(m: re.Match) -> str:
        nums = [int(x.strip()) for x in m.group(1).split(",")]
        keys = []
        for n in nums:
            if n not in num_to_key:
                raise SystemExit(f"Unknown citation number [{n}] — check CITATION-KEY-MAP")
            keys.append(num_to_key[n])
        return "\\cite{" + ",".join(keys) + "}"

    # Pandoc DOCX round-trip escapes citations as \[1\] / \[1, 2\]
    text = re.sub(r"\\\[(\d+(?:\s*,\s*\d+)*)\\\]", r"[\1]", text)
    # Match [1] or [1, 2] or [1,2] but not [ref:...] and not markdown links [text](url)
    return re.sub(
        r"\[(\d+(?:\s*,\s*\d+)*)\](?!\()",
        repl,
        text,
    )


def main() -> None:
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(1)
    src = Path(sys.argv[1]).expanduser()
    if not src.is_absolute():
        src = (Path.cwd() / src).resolve()
        if not src.exists():
            src = ROOT / Path(sys.argv[1]).name

    if not src.exists():
        raise SystemExit(f"File not found: {src}")

    if src.suffix.lower() == ".docx":
        md_text = subprocess.check_output(
            ["pandoc", str(src), "-t", "markdown", "--wrap=none"],
            text=True,
        )
    else:
        md_text = src.read_text()

    num_to_key = load_map_from_text(md_text) or load_map_from_json()
    if not num_to_key:
        raise SystemExit("No CITATION-KEY-MAP found in document or citation-map.json")

    # Do not rewrite numbers inside the map section or References list lines that are "[n] Author..."
    parts = re.split(r"(?m)^(#\s*References\b.*)$", md_text, maxsplit=1)
    if len(parts) == 1:
        body, refs = md_text, ""
    else:
        # split keeps delimiter when using capturing group incorrectly — handle manually
        m = re.search(r"(?m)^#\s*References\b.*", md_text)
        if not m:
            body, refs = md_text, ""
        else:
            body, refs = md_text[: m.start()], md_text[m.start() :]

    body_restored = numbers_to_cite(body, num_to_key)

    out = body_restored + refs
    out_path = ROOT / "AURA_JCDL_from_edit.md"
    out_path.write_text(out)
    print(f"Wrote {out_path}")
    print(f"Restored citations using {len(num_to_key)} keys.")
    print("Next: ask the agent to merge AURA_JCDL_from_edit.md into main.tex (structure stays in main.tex).")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Export main.tex to a Google-Docs-friendly DOCX with numeric citations.

Preserves a CITATION-KEY-MAP so edits can be converted back to LaTeX safely.
Usage: python3 export_for_google_docs.py
"""
from __future__ import annotations

import json
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def strip_comments(tex: str) -> str:
    out = []
    for line in tex.splitlines():
        if line.lstrip().startswith("%"):
            continue
        out.append(re.sub(r"(?<!\\)%.*", "", line))
    return "\n".join(out)


def brace_inner(text: str, start: int) -> tuple[str, int]:
    """Given index just after '{', return inner text and index after closing '}'."""
    depth = 1
    i = start
    while i < len(text) and depth:
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
        i += 1
    return text[start : i - 1], i


def replace_cmd(text: str, cmd: str, wrap) -> str:
    """Replace \\cmd{...} using wrap(inner) -> str."""
    needle = f"\\{cmd}{{"
    while True:
        m = re.search(re.escape(needle), text)
        if not m:
            break
        inner, end = brace_inner(text, m.end())
        text = text[: m.start()] + wrap(inner) + text[end:]
    return text


def parse_bib(path: Path) -> dict[str, tuple[str, str, str]]:
    bib = path.read_text()
    entries: dict[str, tuple[str, str, str]] = {}
    for m in re.finditer(r"@\w+\{([^,]+),([\s\S]*?)\n\}", bib):
        key = m.group(1).strip()
        body = m.group(2)

        def field(name: str) -> str:
            mm = re.search(rf"{name}\s*=\s*\{{([\s\S]*?)\}}\s*,?", body)
            if not mm:
                mm = re.search(rf'{name}\s*=\s*"([^"]*)"', body)
            if not mm:
                return ""
            return re.sub(r"\s+", " ", mm.group(1)).replace("{", "").replace("}", "").strip()

        entries[key] = (field("author"), field("title"), field("year"))
    return entries


def build_citation_map(tex: str) -> dict[str, str]:
    keys: list[str] = []
    seen: set[str] = set()
    for m in re.finditer(r"\\cite\{([^}]+)\}", tex):
        for k in m.group(1).split(","):
            k = k.strip()
            if k and k not in seen:
                seen.add(k)
                keys.append(k)
    return {str(i): k for i, k in enumerate(keys, 1)}


def cite_to_numbers(tex: str, key_to_num: dict[str, int]) -> str:
    def repl(m: re.Match) -> str:
        nums = []
        for k in m.group(1).split(","):
            k = k.strip()
            if k not in key_to_num:
                raise SystemExit(f"Cite key missing from map: {k}")
            nums.append(str(key_to_num[k]))
        return "[" + ", ".join(nums) + "]"

    return re.sub(r"\\cite\{([^}]+)\}", repl, tex)


def resolve_image(path: str) -> str:
    candidates = [
        ROOT / path,
        ROOT / f"{path}.png",
        ROOT / f"{path}.pdf",
        ROOT / "figures" / Path(path).name,
        ROOT / "figures" / f"{Path(path).name}.png",
    ]
    for c in candidates:
        if c.exists() and c.suffix.lower() in {".png", ".jpg", ".jpeg", ".gif", ".pdf"}:
            return str(c.relative_to(ROOT))
        if c.with_suffix(".png").exists():
            return str(c.with_suffix(".png").relative_to(ROOT))
    return path


def latex_fragment_to_md(s: str, key_to_num: dict[str, int]) -> str:
    s = cite_to_numbers(s, key_to_num)

    def fig_repl(m: re.Match) -> str:
        body = m.group(0)
        img = re.search(r"\\includegraphics(?:\[[^\]]*\])?\{([^}]+)\}", body)
        cap = re.search(r"\\caption\{", body)
        lab = re.search(r"\\label\{([^}]+)\}", body)
        caption = ""
        if cap:
            caption, _ = brace_inner(body, cap.end())
            caption = cite_to_numbers(caption, key_to_num)
            caption = replace_cmd(caption, "texttt", lambda x: f"`{x}`")
            caption = caption.replace("\\&", "&")
        label = lab.group(1) if lab else ""
        path = resolve_image(img.group(1)) if img else ""
        if path:
            return f"\n\n![{caption}]({path})\n\n<!-- fig:{label} -->\n\n"
        return f"\n\n*[Figure ({label}): {caption}]*\n\n"

    s = re.sub(r"\\begin\{figure\*?\}[\s\S]*?\\end\{figure\*?\}", fig_repl, s)

    def table_repl(m: re.Match) -> str:
        return "\n\n```latex\n" + m.group(0).strip() + "\n```\n\n"

    s = re.sub(r"\\begin\{table\*?\}[\s\S]*?\\end\{table\*?\}", table_repl, s)

    s = replace_cmd(s, "section", lambda x: f"\n# {x}\n")
    s = replace_cmd(s, "subsection", lambda x: f"\n## {x}\n")
    s = replace_cmd(s, "paragraph", lambda x: f"\n### {x}\n")
    s = replace_cmd(s, "textbf", lambda x: f"**{x}**")
    s = replace_cmd(s, "emph", lambda x: f"*{x}*")
    s = replace_cmd(s, "textit", lambda x: f"*{x}*")
    s = replace_cmd(s, "texttt", lambda x: f"`{x}`")
    s = replace_cmd(s, "url", lambda x: f"<{x}>")

    s = re.sub(r"\\label\{[^}]+\}", "", s)
    s = re.sub(r"\\ref\{([^}]+)\}", r"[ref:\1]", s)
    s = re.sub(r"\\begin\{acks\}([\s\S]*?)\\end\{acks\}", r"\n# Acknowledgments\n\n\1\n", s)
    s = re.sub(r"\\bibliographystyle\{[^}]+\}", "", s)
    s = re.sub(r"\\bibliography\{[^}]+\}", "", s)
    s = s.replace("\\&", "&")
    s = s.replace("\\%", "%")
    s = s.replace("\\#", "#")
    s = s.replace("\\~", " ")
    s = s.replace("~", " ")
    s = s.replace("---", "—")
    s = s.replace("--", "–")
    s = re.sub(r"[ \t]+\n", "\n", s)
    s = re.sub(r"\n{3,}", "\n\n", s)
    return s.strip()


def main() -> None:
    tex_raw = (ROOT / "main.tex").read_text()
    tex = strip_comments(tex_raw)

    cmap = build_citation_map(tex)
    (ROOT / "citation-map.json").write_text(json.dumps(cmap, indent=2) + "\n")
    key_to_num = {v: int(k) for k, v in cmap.items()}
    bib_entries = parse_bib(ROOT / "references.bib")

    title_m = re.search(r"\\title\{", tex)
    title = brace_inner(tex, title_m.end())[0] if title_m else "AURA"

    md: list[str] = [
        "---",
        f'title: "{title}"',
        "---",
        "",
        "> **Editing notes (keep this block):** In-text citations are numbered like `[1]` or `[1, 2]`. "
        "Do **not** expand them into author names. Do **not** renumber them or delete the "
        "**CITATION-KEY-MAP** section at the end. Leave figure captions/images in place. "
        "When finished, download as `.docx` into `docs/paper/AURA_JCDL_edited.docx` and ask to convert back to `main.tex`.",
        "",
    ]

    # Authors (simple list for context)
    authors = re.findall(r"\\author\{([^}]+)\}", tex)
    emails = re.findall(r"\\email\{([^}]+)\}", tex)
    if authors:
        md.append("**Authors:** " + "; ".join(authors))
        if emails:
            md.append("")
            md.append("**Emails:** " + "; ".join(emails))
        md.append("")

    am = re.search(r"\\begin\{abstract\}([\s\S]*?)\\end\{abstract\}", tex)
    if am:
        md.append("# Abstract")
        md.append("")
        md.append(latex_fragment_to_md(am.group(1), key_to_num))
        md.append("")

    body = tex
    body = re.sub(r"^[\s\S]*?\\maketitle\s*", "", body)
    body = re.sub(r"\\begin\{abstract\}[\s\S]*?\\end\{abstract\}", "", body)
    body = re.sub(r"\\begin\{CCSXML\}[\s\S]*?\\end\{CCSXML\}", "", body)
    body = re.sub(r"\\ccsdesc(?:\[[^\]]*\])?\{[^}]*\}", "", body)
    body = replace_cmd(body, "keywords", lambda x: f"**Keywords:** {x}\n")
    body = re.sub(r"\\begin\{document\}", "", body)
    body = re.sub(r"\\end\{document\}", "", body)

    md.append(latex_fragment_to_md(body, key_to_num))
    md.append("")
    md.append("# References")
    md.append("")
    for i in range(1, len(cmap) + 1):
        key = cmap[str(i)]
        author, title_b, year = bib_entries.get(key, ("", key, ""))
        md.append(f"[{i}] {author}. {title_b}. {year}.")
        md.append("")

    md.append("# CITATION-KEY-MAP (do not edit)")
    md.append("")
    md.append("Required for converting back to LaTeX. Leave numbers and keys unchanged.")
    md.append("")
    for i in range(1, len(cmap) + 1):
        md.append(f"{i} = {cmap[str(i)]}")
    md.append("")

    md_path = ROOT / "AURA_JCDL_for_google_docs.md"
    md_path.write_text("\n".join(md))

    docx_path = ROOT / "AURA_JCDL_draft.docx"
    subprocess.check_call(
        [
            "pandoc",
            str(md_path),
            "-o",
            str(docx_path),
            f"--resource-path={ROOT}:{ROOT / 'figures'}",
        ]
    )
    print(f"Wrote {md_path.name}")
    print(f"Wrote {docx_path.name} ({docx_path.stat().st_size} bytes)")
    print(f"Wrote citation-map.json ({len(cmap)} keys)")


if __name__ == "__main__":
    main()

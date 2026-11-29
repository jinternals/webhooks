#!/usr/bin/env python3
"""Generate llms-full.txt (https://llmstxt.org) from the docs linked in llms.txt.

llms.txt is the single source of truth: every link in it must point at a file in this repository, and every
link outside the "Optional" and "Agent Skills" sections is concatenated, in order, into llms-full.txt.
Relative Markdown links inside the docs are rewritten to absolute GitHub URLs so they still resolve once the
content is read out of context; a relative link to a file that doesn't exist is an error.

Usage:
    python3 scripts/generate_llms_full.py           # (re)write llms-full.txt
    python3 scripts/generate_llms_full.py --check   # exit 1 if llms-full.txt is stale or llms.txt is broken
"""

from __future__ import annotations

import argparse
import posixpath
import re
import sys
from pathlib import Path

REPO = "jinternals/webhooks"
BRANCH = "main"
RAW_BASE = f"https://raw.githubusercontent.com/{REPO}/{BRANCH}/"
BLOB_BASE = f"https://github.com/{REPO}/blob/{BRANCH}/"
TREE_BASE = f"https://github.com/{REPO}/tree/{BRANCH}/"

# Sections of llms.txt that are listed but not inlined into llms-full.txt.
EXCLUDED_SECTIONS = {"Optional", "Agent Skills"}

ROOT = Path(__file__).resolve().parent.parent
LLMS_TXT = ROOT / "llms.txt"
LLMS_FULL = ROOT / "llms-full.txt"

LIST_LINK = re.compile(r"^\s*-\s*\[(?P<title>[^\]]+)\]\((?P<url>[^)\s]+)\)")
# A link or image; the text may contain inline code with brackets (e.g. [`endpoints[]`](...)) or a nested image
# (e.g. [![badge](img.svg)](target.md)), and the target may carry an optional Markdown title.
MD_LINK = re.compile(
    r"(?P<bang>!?)\[(?P<text>(?:[^\[\]`]|`+[^`]+`+|!\[[^\[\]]*\]\([^)\s]*(?:\s+(?:\"[^\"]*\"|'[^']*'))?\))*)\]"
    r"\((?P<target>[^)\s]+)(?P<title>\s+(?:\"[^\"]*\"|'[^']*'))?\)"
)
FENCE = re.compile(r"^\s*(?P<marker>`{3,}|~{3,})")
URL_SCHEME = re.compile(r"^[a-z][a-z0-9+.-]*:", re.IGNORECASE)


class GenerationError(Exception):
    """A problem with llms.txt or the docs that must be fixed by hand."""


def parse_llms_txt() -> list[tuple[str, str, str]]:
    """Return (section, title, repo-relative path) for every list link in llms.txt."""
    entries: list[tuple[str, str, str]] = []
    section = ""
    for number, line in enumerate(LLMS_TXT.read_text(encoding="utf-8").splitlines(), start=1):
        if line.startswith("## "):
            section = line[3:].strip()
            continue
        match = LIST_LINK.match(line)
        if not match:
            continue
        if not section:
            raise GenerationError(f"llms.txt:{number}: list links must be inside a '## ' section")
        url = match.group("url")
        if not url.startswith(RAW_BASE):
            raise GenerationError(f"llms.txt:{number}: link must start with {RAW_BASE}: {url}")
        path = url[len(RAW_BASE):]
        if not (ROOT / path).is_file():
            raise GenerationError(f"llms.txt:{number}: links to a file that does not exist: {path}")
        entries.append((section, match.group("title"), path))
    if not entries:
        raise GenerationError("llms.txt contains no links")
    return entries


def check_docs_coverage(entries: list[tuple[str, str, str]]) -> None:
    """Every Markdown file under docs/ must be listed in llms.txt, so new pages are never forgotten."""
    listed = {path for _, _, path in entries}
    docs = (p.relative_to(ROOT).as_posix() for p in (ROOT / "docs").rglob("*.md"))
    missing = sorted(path for path in docs if path not in listed)
    if missing:
        raise GenerationError(
            "docs not listed in llms.txt (add them to a section, or to 'Optional'): " + ", ".join(missing)
        )


def inline_code_spans(line: str) -> list[tuple[int, int]]:
    """Return [start, end) ranges of inline code spans (CommonMark: a run of N backticks closes only on a run of
    exactly N; a backslash-escaped backtick outside code is literal)."""
    spans: list[tuple[int, int]] = []
    i, n = 0, len(line)
    while i < n:
        if line[i] == "\\":
            i += 2
            continue
        if line[i] != "`":
            i += 1
            continue
        run_end = i
        while run_end < n and line[run_end] == "`":
            run_end += 1
        width = run_end - i
        j = run_end
        close = -1
        while j < n:
            if line[j] != "`":
                j += 1
                continue
            k = j
            while k < n and line[k] == "`":
                k += 1
            if k - j == width:
                close = k
                break
            j = k
        if close == -1:
            i = run_end  # unmatched run: literal backticks
        else:
            spans.append((i, close))
            i = close
    return spans


def absolutize_links(markdown: str, source_path: str) -> str:
    """Rewrite relative links and images to absolute GitHub URLs, leaving code blocks and inline code untouched."""
    base_dir = posixpath.dirname(source_path)
    out: list[str] = []
    fence: str | None = None  # the opening marker (e.g. "```" or "~~~~") while inside a fenced block

    def resolve(target: str) -> tuple[str, str]:
        path, _, anchor = target.partition("#")
        if not path:
            return source_path, anchor
        # A leading "/" is repo-root-relative (as GitHub renders it); anything else is relative to the doc.
        joined = path.lstrip("/") if path.startswith("/") else posixpath.join(base_dir, path)
        resolved = posixpath.normpath(joined)
        if resolved == ".." or resolved.startswith("../") or posixpath.isabs(resolved):
            raise GenerationError(f"{source_path}: relative link escapes the repository: {target}")
        if not (ROOT / resolved).exists():
            raise GenerationError(f"{source_path}: relative link points at a missing path: {target}")
        return resolved, anchor

    def rewrite(match: re.Match[str]) -> str:
        bang, text, target = match.group("bang"), match.group("text"), match.group("target")
        title = match.group("title") or ""
        text = rewrite_outside_inline_code(text)  # rewrite a nested image in link text without touching inline code
        if URL_SCHEME.match(target) or target.startswith("#"):
            return f"{bang}[{text}]({target}{title})"
        resolved, anchor = resolve(target)
        if bang:
            base = RAW_BASE  # images must point at raw bytes to render
        else:
            base = TREE_BASE if (ROOT / resolved).is_dir() else BLOB_BASE
        return f"{bang}[{text}]({base}{resolved}{'#' + anchor if anchor else ''}{title})"

    def rewrite_outside_inline_code(line: str) -> str:
        # Skip a link only when it starts inside an inline code span (e.g. `[a](b)` shown as code); links whose
        # text is code (e.g. [`SPEC.md`](./SPEC.md)) start before the span and are still rewritten.
        spans = inline_code_spans(line)

        def maybe_rewrite(match: re.Match[str]) -> str:
            if any(start <= match.start() < end for start, end in spans):
                return match.group(0)
            return rewrite(match)

        return MD_LINK.sub(maybe_rewrite, line)

    for line in markdown.splitlines():
        marker = FENCE.match(line)
        # CommonMark: a backtick fence's info string can't contain a backtick, so ```foo``` is inline code.
        opens = marker is not None and not (
            marker.group("marker")[0] == "`" and "`" in line[marker.end():]
        )
        if fence is None and opens:
            fence = marker.group("marker")
            out.append(line)
        elif fence is not None:
            # A fence closes only with the same character, at least as long, and nothing else on the line.
            stripped = line.strip()
            if stripped and set(stripped) == {fence[0]} and len(stripped) >= len(fence):
                fence = None
            out.append(line)
        else:
            out.append(rewrite_outside_inline_code(line))
    return "\n".join(out)


def render(entries: list[tuple[str, str, str]]) -> str:
    parts = [
        "# Webhooks Toolkit for Spring Boot — full documentation",
        "",
        "> All user-facing documentation for the Standard Webhooks toolkit for Spring Boot "
        f"(`io.github.jinternals:webhooks-*`), concatenated for AI assistants. Index: {RAW_BASE}llms.txt",
        "",
        "<!-- GENERATED FILE — do not edit. Regenerate with: python3 scripts/generate_llms_full.py -->",
        "",
    ]
    for section, _title, path in entries:
        if section in EXCLUDED_SECTIONS:
            continue
        body = (ROOT / path).read_text(encoding="utf-8").strip()
        parts += [
            "---",
            "",
            f"<!-- source: {path} | {BLOB_BASE}{path} -->",
            "",
            absolutize_links(body, path),
            "",
        ]
    return "\n".join(parts).rstrip() + "\n"


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Generate llms-full.txt from the docs linked in llms.txt.")
    parser.add_argument(
        "--check", action="store_true", help="don't write; exit 1 if llms-full.txt is stale or llms.txt is broken"
    )
    args = parser.parse_args(argv)

    try:
        entries = parse_llms_txt()
        check_docs_coverage(entries)
        content = render(entries)
    except GenerationError as e:
        print(f"error: {e}", file=sys.stderr)
        return 1

    if args.check:
        # Compare bytes, so a CRLF-converted llms-full.txt is reported rather than silently accepted.
        current = LLMS_FULL.read_bytes() if LLMS_FULL.exists() else b""
        if current != content.encode("utf-8"):
            print("error: llms-full.txt is out of date — run: python3 scripts/generate_llms_full.py", file=sys.stderr)
            return 1
        print("llms.txt and llms-full.txt are up to date.")
        return 0

    LLMS_FULL.write_bytes(content.encode("utf-8"))
    print(f"Wrote {LLMS_FULL.relative_to(ROOT)} ({len(content):,} characters).")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

#!/usr/bin/env python3
"""Validate the maintained documentation structure and local links."""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"
errors = []
checked = 0

for path in sorted(DOCS.rglob("*.md")):
    text = path.read_text(encoding="utf-8")
    rel = path.relative_to(ROOT).as_posix()
    if not text.startswith("# "):
        errors.append(f"{rel}: missing leading H1")
    if len(re.findall(r"(?m)^#\s+", text)) != 1:
        errors.append(f"{rel}: expected exactly one H1")
    for heading in ("## Purpose", "## Scope"):
        if heading not in text:
            errors.append(f"{rel}: missing {heading}")
    if "\r" in text:
        errors.append(f"{rel}: CRLF/CR line endings are not allowed; use LF")
    checked += 1

for required in ("README.md", "project/DOCUMENTATION_STANDARD.md", "specification/MATHEMATICAL_FOUNDATIONS.md"):
    if not (DOCS / required).is_file():
        errors.append(f"missing docs/{required}")

# Naming policy: UPPER_SNAKE_CASE, no version, date or status tokens in a file name.
name_pattern = re.compile(r"^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*\.md$")
forbidden = re.compile(r"(^|_)(V?\d+_\d+(_\d+)*|DRAFT|TODO|FINAL|NEW|OLD|TMP|ROUND\d*)(_|\.md$)")
for path in sorted(DOCS.rglob("*.md")):
    if not name_pattern.match(path.name) or forbidden.search(path.name):
        errors.append(f"{path.relative_to(ROOT)}: file name must be UPPER_SNAKE_CASE and must not contain a version, date or status token")

# Documents must not record operational results.
results = re.compile(r"(?i)(\b\d+\s*(ms|MB/s|GB/s)\b|\bpassed\b|\bwere not (run|executed)\b|\brelease workspace\b|\bXeon\b)")
for path in sorted(DOCS.rglob("*.md")):
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if results.search(line):
            errors.append(f"{path.relative_to(ROOT)}:{number}: operational result in a design document: {line.strip()[:80]}")

# Validate repository-local Markdown links in maintained documents.
link_pattern = re.compile(r"\[[^\]]+\]\(([^)]+)\)")
for path in sorted(DOCS.rglob("*.md")):
    text = path.read_text(encoding="utf-8")
    for target in link_pattern.findall(text):
        target = target.split("#", 1)[0].strip()
        if not target or "://" in target or target.startswith("mailto:"):
            continue
        resolved = (path.parent / target).resolve()
        if not resolved.exists():
            errors.append(f"{path.relative_to(ROOT)}: broken local link: {target}")

if errors:
    print(f"DOCUMENTATION VALIDATION FAIL: {len(errors)} issue(s) across {checked} documents")
    for error in errors:
        print(" - " + error)
    sys.exit(1)
print(f"DOCUMENTATION VALIDATION PASS: {checked} maintained documents have one H1, Purpose, Scope, LF endings, and valid local links")

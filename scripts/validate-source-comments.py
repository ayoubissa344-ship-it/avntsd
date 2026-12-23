#!/usr/bin/env python3
"""Reject dangling explicit Javadoc symbol references and untracked TODO markers."""
from __future__ import annotations
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = sorted((ROOT / "src/main/java").rglob("*.java")) + sorted((ROOT / "src/test/java").rglob("*.java"))
CLASS_RE = re.compile(r"\b(?:class|interface|enum|record)\s+(\w+)")
METHOD_RE = re.compile(r"\b(?:public|protected|private|static|final|abstract|synchronized|native|default|\s)+[\w<>?,.\[\] ]+\s+(\w+)\s*\(")
LINK_RE = re.compile(r"\{@link\s+([^\s}]+)")
SEE_RE = re.compile(r"@see\s+([^\s*]+)")
TODO_RE = re.compile(r"\b(?:TODO|FIXME|XXX)\b(.*)")

all_classes: dict[str, Path] = {}
source_data: dict[Path, tuple[str, set[str], set[str], dict[str, str]]] = {}
for path in SOURCES:
    text = path.read_text(encoding="utf-8", errors="replace")
    pkg_match = re.search(r"^\s*package\s+([\w.]+)\s*;", text, re.M)
    package = pkg_match.group(1) if pkg_match else ""
    imports = {m.group(1).split(".")[-1]: m.group(1) for m in re.finditer(r"^\s*import\s+(?:static\s+)?([\w.]+)\s*;", text, re.M)}
    classes = set(CLASS_RE.findall(text))
    methods = set(METHOD_RE.findall(text))
    source_data[path] = (package, classes, methods, imports)
    for cls in classes:
        all_classes[cls] = path

errors: list[str] = []
checked_links = 0
for path, (package, classes, methods, imports) in source_data.items():
    text = path.read_text(encoding="utf-8", errors="replace")
    # Restrict checks to comments, so ordinary source strings do not trigger policy.
    comments = "\n".join(re.findall(r"/\*.*?\*/|//[^\n]*", text, re.S))
    for match in TODO_RE.finditer(comments):
        tail = match.group(1).strip()
        if not re.match(r"\([A-Z][A-Z0-9]+-\d+\)", tail):
            line = text[:text.find(match.group(0))].count("\n") + 1
            errors.append(f"{path.relative_to(ROOT)}:{line}: TODO/FIXME/XXX must carry a tracked issue ID, e.g. TODO(AVNTSD-123)")
    refs = [(m.group(1), m.start()) for m in LINK_RE.finditer(comments)] + [(m.group(1), m.start()) for m in SEE_RE.finditer(comments)]
    for ref, offset in refs:
        checked_links += 1
        symbol, _, member = ref.partition("#")
        target_path = path
        if symbol:
            simple = symbol.split(".")[-1]
            if simple in imports:
                target_path = ROOT / "src" / "main" / "java" / Path(*imports[simple].split("."))
                target_path = target_path.with_suffix(".java")
                if not target_path.exists():
                    target_path = all_classes.get(simple, path)
            elif simple in all_classes:
                target_path = all_classes[simple]
            else:
                line = text[:text.find(ref)].count("\n") + 1
                errors.append(f"{path.relative_to(ROOT)}:{line}: Javadoc reference type does not resolve: {symbol}")
                continue
        target_text = target_path.read_text(encoding="utf-8", errors="replace") if target_path.exists() else ""
        target_methods = set(METHOD_RE.findall(target_text))
        target_classes = set(CLASS_RE.findall(target_text))
        if member and member.split("(")[0] not in target_methods and member.split("(")[0] not in target_classes:
            line = text[:text.find(ref)].count("\n") + 1
            errors.append(f"{path.relative_to(ROOT)}:{line}: Javadoc member does not resolve: {ref}")

if errors:
    print(f"SOURCE COMMENT VALIDATION FAIL: {len(errors)} issue(s); {checked_links} explicit symbol references checked")
    for error in errors:
        print(f" - {error}")
    sys.exit(1)
print(f"SOURCE COMMENT VALIDATION PASS: {len(SOURCES)} Java files; {checked_links} explicit Javadoc references checked; TODO markers are issue-tracked")

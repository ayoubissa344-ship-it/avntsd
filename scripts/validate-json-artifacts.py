#!/usr/bin/env python3
"""Validate JSON syntax, duplicate-key absence, and avntSD artifact schema markers."""
from __future__ import annotations
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED = {".git", "build", "target", ".avntsd", "node_modules"}
errors: list[str] = []
checked = 0

def no_duplicates(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate object key: {key}")
        result[key] = value
    return result

def reject_constant(value):
    raise ValueError(f"non-standard JSON numeric constant: {value}")

for path in sorted(ROOT.rglob("*.json")):
    if any(part in EXCLUDED for part in path.relative_to(ROOT).parts):
        continue
    try:
        data = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=no_duplicates,
                          parse_constant=reject_constant)
        checked += 1
    except Exception as exc:
        errors.append(f"{path.relative_to(ROOT)}: {exc}")
        continue
    if path.parent == ROOT / "schemas" and path.name != "manifest.json":
        if not isinstance(data, dict) or data.get("$schema") != "https://json-schema.org/draft/2020-12/schema":
            errors.append(f"{path.relative_to(ROOT)}: missing Draft 2020-12 schema declaration")
        if not data.get("$id") or not data.get("title") or not isinstance(data.get("type"), str):
            errors.append(f"{path.relative_to(ROOT)}: incomplete JSON Schema metadata")

if errors:
    print(f"JSON ARTIFACT VALIDATION FAIL: {len(errors)} issue(s) across {checked} parsed files")
    for error in errors:
        print(" - " + error)
    sys.exit(1)
print(f"JSON ARTIFACT VALIDATION PASS: {checked} JSON files; duplicate keys and non-standard constants rejected")

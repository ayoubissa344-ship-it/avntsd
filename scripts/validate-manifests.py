#!/usr/bin/env python3
"""Validate directory manifests and repository-local documentation references."""
from __future__ import annotations
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED = {".git", "build", "target", ".idea", ".vscode", ".avntsd"}
errors: list[str] = []
checked = 0
manifest_ids: dict[str, str] = {}

for directory in [ROOT, *sorted(p for p in ROOT.rglob("*") if p.is_dir())]:
    rel_parts = directory.relative_to(ROOT).parts
    if any(part in EXCLUDED for part in rel_parts):
        continue
    manifest_path = directory / "manifest.json"
    if not manifest_path.is_file():
        errors.append(f"{directory.relative_to(ROOT)}: missing manifest.json")
        continue
    try:
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
    except Exception as exc:
        errors.append(f"{manifest_path.relative_to(ROOT)}: invalid JSON: {exc}")
        continue
    checked += 1
    metadata = data if data.get("schema") == "avntsd-directory-manifest/1" else data.get("directory_manifest")
    if not isinstance(metadata, dict) or metadata.get("schema") != "avntsd-directory-manifest/1":
        errors.append(f"{manifest_path.relative_to(ROOT)}: missing supported directory metadata (domain registries must nest directory_manifest)")
        continue
    if not metadata.get("id") or not metadata.get("kind"):
        errors.append(f"{manifest_path.relative_to(ROOT)}: id/kind required")
    manifest_id = metadata.get("id")
    if manifest_id in manifest_ids:
        errors.append(f"{manifest_path.relative_to(ROOT)}: duplicate manifest id {manifest_id} (also {manifest_ids[manifest_id]})")
    elif manifest_id:
        manifest_ids[manifest_id] = str(manifest_path.relative_to(ROOT))
    expected_directory = "." if directory == ROOT else directory.relative_to(ROOT).as_posix()
    if metadata.get("directory") != expected_directory:
        errors.append(f"{manifest_path.relative_to(ROOT)}: directory field must be {expected_directory!r}")
    inventory = metadata.get("inventory", {})
    actual_files = sorted(p.name for p in directory.iterdir() if p.is_file() and p.name != "manifest.json" and not p.name.startswith(".DS_Store"))
    actual_dirs = sorted(p.name for p in directory.iterdir() if p.is_dir() and p.name not in EXCLUDED)
    if inventory.get("files") != actual_files:
        missing = sorted(set(actual_files) - set(inventory.get("files", [])))
        stale = sorted(set(inventory.get("files", [])) - set(actual_files))
        errors.append(f"{manifest_path.relative_to(ROOT)}: file inventory mismatch; unlisted={missing}, stale={stale}")
    if inventory.get("directories") != actual_dirs:
        missing = sorted(set(actual_dirs) - set(inventory.get("directories", [])))
        stale = sorted(set(inventory.get("directories", [])) - set(actual_dirs))
        errors.append(f"{manifest_path.relative_to(ROOT)}: directory inventory mismatch; unlisted={missing}, stale={stale}")
    for field in ("contracts", "documentation", "cli_commands", "dependencies"):
        if not isinstance(metadata.get(field), list):
            errors.append(f"{manifest_path.relative_to(ROOT)}: {field} must be an array")
    for doc in metadata.get("documentation", []):
        if isinstance(doc, str) and not (ROOT / doc).is_file():
            errors.append(f"{manifest_path.relative_to(ROOT)}: documentation reference does not exist: {doc}")
    for contract in metadata.get("contracts", []):
        if not isinstance(contract, dict):
            continue
        owner = contract.get("owner")
        if owner and not (ROOT / owner).is_dir():
            errors.append(f"{manifest_path.relative_to(ROOT)}: contract owner does not exist: {owner}")
        for field in ("validator", "test"):
            value = contract.get(field)
            if value and not (ROOT / value).is_file():
                errors.append(f"{manifest_path.relative_to(ROOT)}: {field} reference does not exist: {value}")
        for value in contract.get("tests", []):
            if not (ROOT / value).is_file():
                errors.append(f"{manifest_path.relative_to(ROOT)}: test reference does not exist: {value}")

# Validate local Markdown links. External URLs and anchors are not filesystem paths.
link_re = re.compile(r"(?<!!)\[[^\]]*\]\(([^)]+)\)")
for md in ROOT.rglob("*.md"):
    if any(part in EXCLUDED for part in md.relative_to(ROOT).parts):
        continue
    for target in link_re.findall(md.read_text(encoding="utf-8", errors="replace")):
        target = target.strip().split()[0].strip("<>")
        if not target or re.match(r"^(?:https?://|mailto:|#)", target):
            continue
        path = target.split("#", 1)[0]
        if not path:
            continue
        if not (md.parent / path).resolve().exists():
            errors.append(f"{md.relative_to(ROOT)}: broken local link: {target}")

# Validate corpus fixture paths without treating advisory-only entries as executable tests.
for manifest in (ROOT / "tests/corpus").rglob("manifest.json"):
    try:
        data = json.loads(manifest.read_text(encoding="utf-8"))
    except Exception:
        continue
    for case in data.get("cases", []):
        fixture = case.get("fixture") or case.get("source_fixture")
        if fixture and not (ROOT / fixture).exists():
            errors.append(f"{manifest.relative_to(ROOT)}: {case.get('id', '<unknown>')} references missing fixture {fixture}")

if errors:
    print(f"MANIFEST VALIDATION FAIL: {len(errors)} issue(s) across {checked} directory manifests")
    for error in errors:
        print(f" - {error}")
    sys.exit(1)
print(f"MANIFEST VALIDATION PASS: {checked} directory manifests; inventories, local Markdown links, and corpus fixture paths are consistent")

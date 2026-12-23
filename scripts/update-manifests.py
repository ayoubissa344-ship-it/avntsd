#!/usr/bin/env python3
"""Create missing directory manifests and refresh inventories without replacing domain registries."""
from __future__ import annotations
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED = {".git", "build", "target", ".idea", ".vscode", ".avntsd"}
KIND = {
    ".": "product-root", "docs": "engineering-documentation", "scripts": "engineering-automation",
    "tests": "test-data", "benchmarks": "benchmark-data", "examples": "examples-root",
    "src": "source-root", "src/main": "production-source", "src/test": "test-source",
    "src/test/java": "test-code", "src/test/resources": "test-fixtures",
    "src/test/java/com/avntsd/unit": "unit-tests", "src/test/java/com/avntsd/integration": "integration-tests",
    "src/test/java/com/avntsd/contracts": "contract-tests",
}

def new_directory_metadata(relative: str) -> dict:
    ident = "avntsd." + ("root" if relative == "." else relative.replace("/", ".").replace("-", "_"))
    return {
        "schema": "avntsd-directory-manifest/1", "id": ident,
        "directory": "." if relative == "." else relative,
        "kind": KIND.get(relative, "managed-directory"), "ownership": "avntSD-maintained",
        "contracts": [], "documentation": [], "cli_commands": [], "dependencies": [],
        "change_policy": {"update_manifest_with_structure_changes": True,
                          "unlisted_files_allowed": False, "unlisted_directories_allowed": False},
    }

directories = [ROOT]
for path in sorted(ROOT.rglob("*")):
    if path.is_dir() and not any(part in EXCLUDED for part in path.relative_to(ROOT).parts):
        directories.append(path)

for directory in directories:
    relative = directory.relative_to(ROOT).as_posix()
    manifest_path = directory / "manifest.json"
    if manifest_path.exists():
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        except Exception as exc:
            raise SystemExit(f"Refusing to overwrite invalid manifest {manifest_path}: {exc}")
        if manifest.get("schema") == "avntsd-directory-manifest/1":
            metadata = manifest
        else:
            # Some directories own a domain registry named manifest.json (e.g. CVE corpus).
            # Preserve that schema and payload; attach directory ownership metadata alongside it.
            metadata = manifest.setdefault("directory_manifest", new_directory_metadata(relative))
            if metadata.get("schema") != "avntsd-directory-manifest/1":
                raise SystemExit(f"Refusing to overwrite unknown nested directory manifest in {manifest_path}")
    else:
        manifest = new_directory_metadata(relative)
        metadata = manifest
    metadata["inventory"] = {
        "files": sorted(p.name for p in directory.iterdir() if p.is_file() and p.name != "manifest.json" and not p.name.startswith(".DS_Store")),
        "directories": sorted(p.name for p in directory.iterdir() if p.is_dir() and p.name not in EXCLUDED),
    }
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"UPDATED {len(directories)} directory manifests (domain-specific registries preserved)")

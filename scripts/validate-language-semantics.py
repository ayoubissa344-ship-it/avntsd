#!/usr/bin/env python3
"""Validate canonical C/C++ semantic coverage claims and test links."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
registry_path = ROOT / "contracts/language-semantics.json"
try:
    data = json.loads(registry_path.read_text(encoding="utf-8"))
except Exception as exc:
    raise SystemExit(f"LANGUAGE REGISTRY FAIL: {exc}")
errors = []
if data.get("schema") != "avntsd-language-semantics-registry/1":
    errors.append("unsupported registry schema")
profiles = {item.get("id"): item for item in data.get("frontend_profiles", [])}
if set(profiles) != {"C17", "C23", "CPP17", "CPP20", "CPP23"}:
    errors.append("profile set must explicitly enumerate C17/C23/C++17/C++20/C++23")
for key, item in profiles.items():
    expected = "ENABLED" if key in {"C17", "CPP17"} else "NOT_ENABLED"
    if item.get("frontend") != expected:
        errors.append(f"{key}: frontend state must be {expected}")
ids = set()
for feature in data.get("features", []):
    ident = feature.get("id", "")
    if not ident or ident in ids:
        errors.append(f"missing or duplicate feature id: {ident!r}")
    ids.add(ident)
    if not feature.get("clang_ast_kinds"):
        errors.append(f"{ident}: at least one Clang AST kind is required")
    if not feature.get("notes", "").strip():
        errors.append(f"{ident}: an explicit support boundary is required")
    for test in feature.get("tests", []):
        if not (ROOT / test).is_file():
            errors.append(f"{ident}: declared test does not exist: {test}")
    if feature.get("lowering_status") == "PARTIAL" and feature.get("analysis_status") == "PARTIAL" and not feature.get("tests"):
        errors.append(f"{ident}: partial implementation needs executable test evidence")
if len(ids) < 30:
    errors.append(f"expected broad language-feature inventory, found {len(ids)}")
policy = data.get("policy", {})
for key in ("parse_is_not_lowering", "lowering_is_not_semantics", "unsupported_constructs_must_not_be_silently_dropped", "feature_promotion_requires_tests_and_documented_semantics"):
    if policy.get(key) is not True:
        errors.append(f"policy invariant missing or false: {key}")
if errors:
    print(f"LANGUAGE REGISTRY FAIL: {len(errors)} issue(s)")
    for error in errors:
        print(" - " + error)
    raise SystemExit(1)
print(f"LANGUAGE REGISTRY PASS: {len(profiles)} profiles; {len(ids)} feature rules; C17 and C++17 active; higher standards explicitly disabled")

#!/usr/bin/env python3
"""Validate that the V8 review profile remains explicit about provenance and blocked validation."""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
path = ROOT / "contracts" / "v8-security-review-profile.json"
profile = json.loads(path.read_text(encoding="utf-8"))
errors = []
if profile.get("schema") != "avntsd-v8-security-review-profile/1": errors.append("unexpected schema")
if profile.get("profileId") != "v8-security-review": errors.append("unexpected profileId")
if profile.get("target", {}).get("project") != "V8": errors.append("target project must be V8")
if profile.get("target", {}).get("status") != "PROFILE_DEFINED_NOT_V8_VALIDATED": errors.append("profile must not claim V8 validation")
required = set(profile.get("requiredBuildProvenance", []))
minimum = {"v8GitCommit", "gnArguments", "compilerVersion", "targetTriple", "compileCommandsSha256", "selectedTranslationUnits", "excludedTranslationUnitsAndReasons"}
if not minimum.issubset(required): errors.append(f"missing required provenance: {sorted(minimum - required)}")
if len(profile.get("focusAreas", [])) < 5: errors.append("expected at least five subsystem focus areas")
if len(profile.get("semanticGates", [])) < 8: errors.append("semantic gates are incomplete")
policy = profile.get("analysisPolicy", {})
for key in ("requireBuildDerivedCompileDatabase", "requirePinnedRevision", "requireExplicitExclusionAccounting", "requireDiagnosticsPreserved", "unsupportedSemanticsMustRemainInconclusive", "verifiedMeansSelectedPropertyUnderDeclaredModelOnly", "independentReproductionRequiredForConfirmedVulnerability"):
    if policy.get(key) is not True: errors.append(f"analysis policy must require {key}")
current = profile.get("currentValidation", {})
if current.get("status") != "BLOCKED_NO_V8_CHECKOUT_OR_COMPILE_DATABASE": errors.append("current V8 execution must remain blocked")
if current.get("v8TranslationUnitsAnalyzed") != 0 or current.get("v8FindingsProduced") != 0: errors.append("do not claim V8 findings without source intake")
if current.get("compatibilityEstablished") is not False: errors.append("V8 compatibility must not be asserted")
if errors:
    print(f"V8 PROFILE VALIDATION FAIL: {len(errors)} issue(s)")
    for error in errors: print(" - " + error)
    sys.exit(1)
print(f"V8 PROFILE VALIDATION PASS: {len(profile['focusAreas'])} focus areas, {len(profile['requiredBuildProvenance'])} provenance fields, {len(profile['semanticGates'])} semantic gates; V8 validation correctly marked blocked")

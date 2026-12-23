#!/usr/bin/env python3
"""Validate CVE intake records and enforce provenance/review admission gates."""
import json, re, sys
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "tests/corpus/real-world-candidates/manifest.json"
data = json.loads(MANIFEST.read_text(encoding="utf-8"))
errors=[]; cases=data.get("cases", []); ids=[c.get("id") for c in cases]
if len(ids)!=len(set(ids)): errors.append("duplicate CVE identifiers")
if data.get("schema")!="avntsd-real-world-candidate-corpus/3": errors.append("unexpected schema")
counts={k:0 for k in ("ADVISORY_INDEXED","FIXED_COMMIT_PINNED","ANALYZER_EVALUATED","INDEPENDENTLY_REVIEWED","BENCHMARK_ELIGIBLE")}
fixed_pins=vulnerable_pins=fixtures=reviews=eligible=0
for c in cases:
    cid=c.get("id","<missing-id>"); stage=c.get("intake_status")
    if not re.fullmatch(r"CVE-\d{4}-\d{4,}",cid): errors.append(f"{cid}: invalid CVE identifier")
    if not c.get("authoritative_sources") or not all(str(u).startswith("https://") for u in c["authoritative_sources"]): errors.append(f"{cid}: missing HTTPS provenance")
    if stage not in ("ADVISORY_INDEXED","FIXED_COMMIT_PINNED"): errors.append(f"{cid}: invalid intake_status {stage}")
    if stage=="ADVISORY_INDEXED":
        if c.get("fixed_revision") or c.get("vulnerable_revision") or c.get("source_fixture"):
            errors.append(f"{cid}: indexed-only record must not claim pins or fixture")
        counts["ADVISORY_INDEXED"]+=1
    pin=c.get("fixed_revision") or {}; sha=pin.get("commit","")
    if re.fullmatch(r"[0-9a-f]{40}",sha) and pin.get("url","").endswith(sha):
        fixed_pins+=1; counts["FIXED_COMMIT_PINNED"]+=1
    elif stage=="FIXED_COMMIT_PINNED": errors.append(f"{cid}: missing immutable fixing commit pin")
    vulnerable=c.get("vulnerable_revision")
    if isinstance(vulnerable,dict) and re.fullmatch(r"[0-9a-f]{40}",vulnerable.get("commit","")): vulnerable_pins+=1
    fixture=c.get("source_fixture")
    if fixture:
        path=(ROOT/fixture).resolve()
        if not path.is_relative_to(ROOT) or not path.is_file(): errors.append(f"{cid}: fixture path missing or escapes repository")
        else: fixtures+=1
    review=c.get("independent_review") or {}
    reviewed=(review.get("status")=="APPROVED" and review.get("reviewer") and review.get("fixture_author") and review.get("reviewer")!=review.get("fixture_author") and review.get("reviewed_at"))
    if reviewed: reviews+=1
    ready=bool(vulnerable and fixture and reviewed and c.get("avntsd_expected") not in (None,"","NOT_EVALUATED") and c.get("analysis_artifact"))
    if c.get("analysis_status")=="EVALUATED" and not (vulnerable and fixture and c.get("analysis_artifact")): errors.append(f"{cid}: evaluated status without vulnerable pin, fixture, and artifact")
    if c.get("benchmark_eligible"):
        if not ready: errors.append(f"{cid}: benchmark_eligible set before all admission gates pass")
        else: eligible+=1
if data.get("independent") and (reviews!=len(cases) or eligible!=len(cases)): errors.append("corpus claims independence before every case is reviewed and eligible")
if data.get("benchmark_eligible") and eligible!=len(cases): errors.append("manifest claims benchmark eligibility before all cases are eligible")
print(f"CVE RECORDS: {len(cases)}")
print(f"ADVISORY INDEXED: {counts['ADVISORY_INDEXED']}")
print(f"FIXED COMMIT PINS: {fixed_pins}/{len(cases)}")
print(f"VULNERABLE COMMIT PINS: {vulnerable_pins}/{len(cases)}")
print(f"FIXTURES: {fixtures}/{len(cases)}")
print(f"INDEPENDENT REVIEWS: {reviews}/{len(cases)}")
print(f"BENCHMARK ELIGIBLE: {eligible}/{len(cases)}")
print(f"INDEPENDENT: {bool(data.get('independent'))}")
if errors:
 print("VALIDATION ERRORS:"); [print(" - "+e) for e in errors]; sys.exit(1)
print("CORPUS METADATA VALID; staged admission gates enforced")

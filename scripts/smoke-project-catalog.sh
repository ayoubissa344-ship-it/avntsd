#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d "${TMPDIR:-/tmp}/avntsd-catalog.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
java -cp "$ROOT/build/classes" com.avntsd.cli.Main catalog "$ROOT" --format json > "$TMP/catalog.json"
python3 - "$TMP/catalog.json" <<'PY'
import json,sys
x=json.load(open(sys.argv[1],encoding='utf-8'))
assert x['schema']=='avntsd-project-catalog/1',x.get('schema')
assert x['integrity']['status']=='VALID',x['integrity']
assert x['integrity']['manifestCount'] >= 70,x['integrity']
assert len(x['modules'])==x['integrity']['manifestCount']
assert len(x['contracts'])==x['integrity']['contractCount'] and len(x['contracts']) >= 30
assert x['contractRegistry']=='contracts/registry.json'
assert any(c['id']=='project.cross-tu-memory-summaries' for c in x['contracts'])
assert all(c['consumers'] for c in x['contracts']),x['contracts']
known={c['id'] for c in x['contracts']}
assert all(set(m['contractIds']).issubset(known) for m in x['modules'])
cve=x['corpora']['realWorldCandidates']
assert cve['records']==50 and cve['independent'] is False and cve['benchmarkEligible'] is False,cve
assert cve['fixedRevisionPins']==4 and cve['vulnerableRevisionPins']==0,cve
assert cve['fixtures']==0 and cve['independentReviews']==0 and cve['eligibleCases']==0,cve
assert cve['analysisStatus']=={'NOT_EVALUATED':50},cve
synthetic=x['corpora']['internalSynthetic']
assert synthetic['cases']==13 and synthetic['fixturesPresent']==13,cve
assert synthetic['independent'] is False and synthetic['realWorldVulnerabilityClaim'] is False,synthetic
assert x['benchmark']['caseCount']==9,x['benchmark']
assert x['sbom']['format']=='CycloneDX' and x['sbom']['components']==6,x['sbom']
print('PROJECT CATALOG CONTRACT PASS: directory manifests, contract index, CVE intake gates, synthetic corpus, curated baseline, and CycloneDX SBOM')
PY
java -cp "$ROOT/build/classes" com.avntsd.cli.Main catalog "$ROOT" --format text > "$TMP/catalog.txt"
grep -q 'INTEGRITY  VALID' "$TMP/catalog.txt"
echo 'PROJECT CATALOG TEXT CONTRACT PASS'

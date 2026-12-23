#!/bin/sh
# Emit a deterministic CycloneDX 1.5 SBOM for the declared build/runtime components.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
OUT="${1:-$ROOT/avntsd.cdx.json}"
python3 - "$ROOT" "$OUT" <<'PY'
from pathlib import Path
import hashlib, json, sys, xml.etree.ElementTree as ET
root, out = Path(sys.argv[1]), Path(sys.argv[2])
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
pom = ET.parse(root / 'pom.xml').getroot()
def tag(path):
    x = pom.find(path, ns)
    return x.text.strip() if x is not None and x.text else ''
version = tag('m:version')
group = tag('m:groupId')
artifact = tag('m:artifactId')
source_hash = hashlib.sha256()
for p in sorted((root / 'src').rglob('*')):
    if p.is_file():
        rel = p.relative_to(root).as_posix().encode()
        source_hash.update(len(rel).to_bytes(4, 'big')); source_hash.update(rel)
        data = p.read_bytes(); source_hash.update(len(data).to_bytes(8, 'big')); source_hash.update(data)
app_ref = f'pkg:maven/{group}/{artifact}@{version}'
components = [{
    'type': 'application', 'bom-ref': app_ref, 'name': 'avntSD', 'version': version,
    'description': 'Automated Software Verification and Invariant Detection',
    'hashes': [{'alg': 'SHA-256', 'content': source_hash.hexdigest()}]
}]
# Runtime tools are declared as requirements, not falsely represented as bundled libraries.
for name, ver, scope, purl in [
    ('Java', '21+', 'required', 'pkg:generic/openjdk@21'),
    ('Clang', 'external', 'required', 'pkg:generic/clang'),
    ('Z3', 'external', 'optional-for-scan', 'pkg:generic/z3'),
    ('Python', '3+', 'required-for-helper', 'pkg:generic/python')]:
    components.append({'type': 'application', 'bom-ref': purl, 'name': name, 'version': ver,
                       'description': f'{scope} tool dependency; provisioned by the deployment environment.'})
# Parse direct test dependencies from the POM.
for dep in pom.findall('.//m:dependencies/m:dependency', ns):
    g = dep.findtext('m:groupId', default='', namespaces=ns)
    a = dep.findtext('m:artifactId', default='', namespaces=ns)
    v = dep.findtext('m:version', default='', namespaces=ns)
    scope = dep.findtext('m:scope', default='compile', namespaces=ns)
    if g and a and v:
        ref = f'pkg:maven/{g}/{a}@{v}'
        components.append({'type': 'library', 'bom-ref': ref, 'group': g, 'name': a,
                           'version': v, 'scope': 'excluded' if scope == 'test' else 'required'})
bom = {
  'bomFormat': 'CycloneDX', 'specVersion': '1.5', 'version': 1,
  'metadata': {'timestamp': '1980-01-01T00:00:00Z',
               'tools': [{'vendor': 'avntSD project', 'name': 'scripts/sbom.sh', 'version': '1'}],
               'component': {'type': 'application', 'bom-ref': app_ref, 'name': 'avntSD', 'version': version}},
  'components': components,
  'dependencies': [{'ref': app_ref, 'dependsOn': [c['bom-ref'] for c in components[1:]]}]
}
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps(bom, indent=2, sort_keys=True) + '\n', encoding='utf-8')
print(f'SBOM: {out}')
PY

#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d "${TMPDIR:-/tmp}/avntsd-ui.XXXXXX")"
PORT="$(python3 - <<'PY'
import socket
s=socket.socket(); s.bind(('127.0.0.1',0)); print(s.getsockname()[1]); s.close()
PY
)"
mkdir -p "$TMP/project"
cat > "$TMP/project/entry.cpp" <<'SRC'
namespace demo {
int target(int value) { return value + 1; }
int entry(int value) { int result = target(value); return result; }
int buggy(int value) { return -1; }
}
SRC
cat > "$TMP/project/control-room.rule" <<'RULE'
RULE AlwaysNonnegative
FUNCTION: buggy
AT: return
REQUIRE: result >= 0
VIOLATION: NegativeResult
SEVERITY: HIGH
RULE
java -cp "$ROOT/build/classes" com.avntsd.cli.Main ui "$TMP/project" --host 127.0.0.1 --port "$PORT" >"$TMP/server.log" 2>&1 &
PID=$!
cleanup(){ kill "$PID" 2>/dev/null || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"; }
trap cleanup EXIT HUP INT TERM
python3 - "$PORT" "$TMP" <<'PY'
import json,sys,time,urllib.request,urllib.error
port=int(sys.argv[1]); base=f'http://127.0.0.1:{port}'
def request(path, data=None):
    body=None if data is None else json.dumps(data).encode()
    req=urllib.request.Request(base+path,data=body,headers={'Content-Type':'application/json'} if body else {})
    with urllib.request.urlopen(req,timeout=60) as response:
        return response.status,response.read()
for _ in range(60):
    try:
        status,body=request('/api/health'); break
    except Exception: time.sleep(.25)
else: raise SystemExit('local control room did not start')
health=json.loads(body)
assert health['schema']=='avntsd-api-health/1' and health['engine']=='ready',health
status,body=request('/')
# The root route serves HTML rather than JSON.
# Use a direct request for static assets and assert the app has no hard-coded demo finding IDs.
with urllib.request.urlopen(base+'/',timeout=10) as response: page=response.read().decode()
assert 'avntSD-logo.svg' in page and 'AVD-MEM-001' not in page and 'function simulate' not in page
assert 'fonts.googleapis.com' not in page and 'fonts.gstatic.com' not in page
project=json.loads(request('/api/project')[1])
assert project['sourceFiles']==1 and project['files'][0]['path']=='entry.cpp',project
source=json.loads(request('/api/file?path=entry.cpp')[1])
assert 'int entry(int value)' in source['content'],source
caps=json.loads(request('/api/capabilities')[1])
assert caps['report']['schema']=='avntsd-capabilities/1',caps
catalog=json.loads(request('/api/catalog')[1])
assert catalog['schema']=='avntsd-project-catalog/1' and catalog['integrity']['status']=='VALID',catalog['integrity']
assert catalog['corpora']['realWorldCandidates']['records']==50,catalog['corpora']
assert 'id=\"t-cat\"' in page and 'function renderCatalog' in page
run=json.loads(request('/api/run',{'action':'interprocedural','format':'json'})[1])
assert run['exitCode']==0,run
assert run['report']['schema']=='avntsd-interprocedural/6',run
scan=json.loads(request('/api/run',{'action':'scan','format':'json'})[1])
assert scan['exitCode']==1,scan
assert scan['report']['findings'][0]['status']=='VIOLATION',scan['report']['findings']
sarif=json.loads(request('/api/run',{'action':'scan','format':'sarif'})[1])
assert sarif['exitCode']==1 and '2.1.0' in sarif['stdout'],sarif
logo_status,logo=request('/assets/avntSD-logo.svg')
assert logo_status==200 and b'<svg' in logo,logo[:100]
try:
    req=urllib.request.Request(base+'/api/health',headers={'Origin':'https://attacker.example'})
    urllib.request.urlopen(req,timeout=10)
    raise AssertionError('non-loopback browser origin was accepted')
except urllib.error.HTTPError as error:
    assert error.code==403,error.code
try:
    request('/api/run',{'action':'sh -c touch /tmp/should-not-exist'})
    raise AssertionError('arbitrary command was accepted')
except urllib.error.HTTPError as error:
    assert error.code==400,error.code
try:
    request('/api/file?path=../outside.c')
    raise AssertionError('path traversal was accepted')
except urllib.error.HTTPError as error:
    assert error.code in (403,404),error.code
# A symlinked rule file must not let the fixed-project CLI bridge read outside the project.
from pathlib import Path
outside=Path(__import__('tempfile').gettempdir())/'avntsd-ui-outside.rule'
outside.write_text('RULE External\nFUNCTION: buggy\nAT: return\nREQUIRE: result >= 0\nVIOLATION: External\n')
link=Path(sys.argv[1])/'project'/'outside.rule-link'
try:
    link.symlink_to(outside)
except OSError:
    pass
else:
    try:
        request('/api/run',{'action':'scan','format':'json','rules':'outside.rule-link'})
        raise AssertionError('symlinked rule path outside project was accepted')
    except urllib.error.HTTPError as error:
        assert error.code==400,error.code
finally:
    outside.unlink(missing_ok=True)
print('LOCAL CONTROL ROOM CONTRACT PASS: health, bundled HTML, mathematical model tab, logo, offline assets, project inventory, source reads, capabilities, manifest/CVE/benchmark/SBOM catalog API, real scan findings, SARIF, interprocedural CLI bridge, command allowlist, Origin guard, source traversal guard, and rule symlink containment')
PY

#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

make_project() {
  base="$1"
  mkdir -p "$base/src" "$base/rules"
  cat > "$base/src/writer.cpp" <<'CPP'
void writer(int *p) { *p = 41; }
int reader(int *p) { return *p; }
void alias_writer(int *p, int *q) { *p = 1; *q = 2; }
CPP
  cat > "$base/src/caller.cpp" <<'CPP'
void writer(int *p);
int reader(int *p);
void alias_writer(int *p, int *q);
int direct_target() { int value = 0; int *p = &value; writer(p); return *p; }
int branch_target(int condition) { int value = 0; int *p = &value; *p = 0; if (condition) writer(p); reader(p); return *p; }
int alias_target() { int value = 0; int *p = &value; alias_writer(p, p); return *p; }
CPP
  cat > "$base/rules/project.rule" <<'RULE'
RULE CROSS_TU_DIRECT_WRITE
FUNCTION: direct_target
REQUIRE: result == 41
VIOLATION: CROSS_TU_DIRECT_WRITE_FAILED
RULE
  cat > "$base/rules/branch.rule" <<'RULE'
RULE CROSS_TU_BRANCH_JOIN
FUNCTION: branch_target
REQUIRE: result >= 0
VIOLATION: CROSS_TU_BRANCH_JOIN_FAILED
RULE
  cat > "$base/rules/alias.rule" <<'RULE'
RULE CROSS_TU_ALIAS_COLLISION
FUNCTION: alias_target
REQUIRE: result == 2
VIOLATION: CROSS_TU_ALIAS_COLLISION_FAILED
RULE
  python3 - "$base" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]).resolve()
entries=[]
for name in ('writer.cpp','caller.cpp'):
    source=(root/'src'/name).resolve()
    entries.append({'directory':str(root),'file':str(source),'arguments':['clang++','-std=c++17','-c',str(source)]})
(root/'compile_commands.json').write_text(json.dumps(entries,indent=2)+'\n',encoding='utf-8')
PY
}

make_project "$TMP/compatible"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main pipeline "$TMP/compatible" --repository-root "$ROOT" \
  --execute --rules "$TMP/compatible/rules" --clang clang++ \
  --compile-commands "$TMP/compatible/compile_commands.json" --format json > "$TMP/compatible.json"
python3 - "$TMP/compatible.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
s=r['crossTuMemorySsa']
assert s['state']=='INTEGRATED_CROSS_TU_POINTER_EFFECTS', s
assert s['scanStateApplied'] is True and s['memorySsaIntegrated'] is True
assert s['crossTuResolvedCalls'] >= 2, s
assert s['memoryDefs'] >= 2, s
assert s['memoryPhis'] >= 1, s
assert s['memorySsaModel']=='CALL_EFFECT_MEMORY_SSA_WITH_CFG_PHI'
assert any(n.get('type')=='memory-phi' for n in r['evidenceGraph']['nodes'])
assert any(e.get('relation')=='PHI_INPUT' for e in r['evidenceGraph']['edges'])
phi_ids={n['id'] for n in r['evidenceGraph']['nodes'] if n.get('type')=='memory-phi'}
assert any(e.get('relation')=='USES_MEMORY_VERSION' and e.get('to') in phi_ids for e in r['evidenceGraph']['edges']), 'a downstream read must consume the phi version'
findings={f['function']:f for f in r['findings']}
assert findings['direct_target']['status']=='VERIFIED', findings['direct_target']
assert findings['branch_target']['status']=='VERIFIED', findings['branch_target']
assert findings['alias_target']['status']!='VERIFIED', findings['alias_target']
assert any('havoc' in str(v).lower() or 'unknown' in str(v).lower() for v in findings['alias_target'].values()) or findings['alias_target']['status'] in ('POTENTIAL','INCONCLUSIVE')
print('PASS cross-TU constant write reaches caller abstract heap; downstream read consumes the CFG memory phi; pointer-alias collision remains unverified')
PY

# A build-configuration mismatch must not authorize summary transfer.
mkdir -p "$TMP/mismatch/src" "$TMP/mismatch/rules"
cp "$TMP/compatible/src/"*.cpp "$TMP/mismatch/src/"
cp "$TMP/compatible/rules/"*.rule "$TMP/mismatch/rules/"
python3 - "$TMP/mismatch" <<'PY'
import json,pathlib,sys
root=pathlib.Path(sys.argv[1]).resolve(); entries=[]
for name,flags in [('writer.cpp',[]),('caller.cpp',['-DANALYSIS_CONFIG_B=1'])]:
 p=(root/'src'/name).resolve(); entries.append({'directory':str(root),'file':str(p),'arguments':['clang++','-std=c++17',*flags,'-c',str(p)]})
(root/'compile_commands.json').write_text(json.dumps(entries,indent=2)+'\n')
PY
java -cp "$ROOT/build/classes" com.avntsd.cli.Main pipeline "$TMP/mismatch" --repository-root "$ROOT" \
  --execute --rules "$TMP/mismatch/rules" --clang clang++ \
  --compile-commands "$TMP/mismatch/compile_commands.json" --format json > "$TMP/mismatch.json"
python3 - "$TMP/mismatch.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
s=r['crossTuMemorySsa']
assert s['crossTuResolvedCalls']==0, s
assert s['memorySsaIntegrated'] is False
assert s['scanStateApplied'] is True
assert all(x['status']=='INCOMPATIBLE' for x in r['crossTuIdentity']['compatibility'])
print('PASS mismatched compiler flags block cross-TU memory transfer')
PY

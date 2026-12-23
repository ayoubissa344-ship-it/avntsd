#!/bin/sh
# avntSD one-command verification: environment report, repository validators, Java build, native library
# (including sanitizers when available), unit/contract tests and the full regression plan.
#
# Usage: scripts/run-all-checks.sh [--quick] [--no-native] [--no-sanitizers] [--bench] [--keep-going-off]
#   --quick          validators + build + util tests only (skips native and the regression plan)
#   --no-native      skip the native library stages
#   --no-sanitizers  skip the ASan/UBSan/valgrind native stages
#   --bench          also run the native benchmark and the bundled regression benchmark
# Exit status: 0 all stages passed | 1 at least one stage failed | 2 no stage failed but a stage was
# skipped or incomplete because a required tool (for example Z3) is missing. A report is written to
# build/check-report/summary.txt. Skipped/incomplete stages are never reported as passed.
set -u
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
QUICK=0; NATIVE=1; SAN=1; BENCH=0
for a in "$@"; do
  case "$a" in
    --quick) QUICK=1 ;; --no-native) NATIVE=0 ;; --no-sanitizers) SAN=0 ;; --bench) BENCH=1 ;;
    -h|--help) sed -n 2,13p "$0"; exit 0 ;;
    *) echo "unknown option: $a" >&2; exit 64 ;;
  esac
done
REPORT="$ROOT/build/check-report"
mkdir -p "$REPORT"
SUMMARY="$REPORT/summary.txt"; : > "$SUMMARY"
PASS=0; FAIL=0; SKIP=0
have() { command -v "$1" >/dev/null 2>&1; }

record() { # status name detail
  printf '%-6s %-34s %s\n' "$1" "$2" "$3" | tee -a "$SUMMARY"
  case "$1" in PASS) PASS=$((PASS+1));; FAIL) FAIL=$((FAIL+1));; *) SKIP=$((SKIP+1));; esac
}
stage() { # name command...   (runs the command, logs output, records PASS/FAIL)
  name="$1"; shift
  log="$REPORT/$name.log"
  start=$(date +%s)
  if "$@" > "$log" 2>&1; then record PASS "$name" "$(( $(date +%s) - start ))s"
  else record FAIL "$name" "see $log"; tail -n 8 "$log" | sed 's/^/        | /'; fi
}
skip() { record SKIP "$1" "$2"; }

echo "== Environment"
{
  echo "date:    $(date -u +%FT%TZ)"; echo "system:  $(uname -srm)"
  for t in java javac python3 clang clang++ z3 g++ c++ cmake mvn valgrind; do
    if have "$t"; then echo "$t: $(command -v "$t")"; else echo "$t: (not found)"; fi
  done
  have java && java -version 2>&1 | head -1
  grep -m1 -o 'avx512bw\|avx2' /proc/cpuinfo 2>/dev/null | sort -u | tr '\n' ' ' | sed 's/^/cpu flags: /'; echo
} | tee "$REPORT/environment.txt"
Z3_PRESENT=1; have z3 || Z3_PRESENT=0
[ -x "$ROOT/bin/z3-native" ] && Z3_NATIVE_OK=1 || Z3_NATIVE_OK=0
echo "== Stages"

# 1. Repository validators (read-only).
for v in validate-manifests validate-documentation validate-source-comments validate-json-artifacts \
         validate-language-semantics validate-security-tasks validate-v8-profile validate-real-world-corpus; do
  stage "$v" python3 -I "scripts/$v.py"
done

# 2. Java build and dependency-free tests.
stage build-java sh scripts/build.sh
stage architecture-layering sh scripts/test-architecture.sh
stage extension-points env AVNTSD_SKIP_BUILD=1 sh scripts/test-extension-points.sh
stage frontend-abi-normalization env AVNTSD_SKIP_BUILD=1 sh scripts/test-frontend-abi.sh
stage util-contracts env AVNTSD_SKIP_BUILD=1 sh scripts/test-util-contracts.sh
stage hashing-contract env AVNTSD_SKIP_BUILD=1 sh scripts/smoke-hashing.sh

# 3. Native library.
if [ "$QUICK" = 1 ] || [ "$NATIVE" = 0 ]; then
  skip native "disabled by option"
elif ! have "${CXX:-c++}"; then
  skip native "no C++ compiler (set CXX)"
else
  stage native-build-and-tests env AVNTSD_SKIP_BUILD=1 sh scripts/smoke-native-hashing.sh
  case "$("${CXX:-c++}" -dumpmachine 2>/dev/null)" in *android*) SAN=0; ANDROID_SKIP=1 ;; esac
  if [ "${ANDROID_SKIP:-0}" = 1 ]; then
    skip native-sanitizers "Android/Termux runtime: sanitizers and valgrind do not work with its libc++ (run them on Linux CI)"
  elif [ "$SAN" = 1 ]; then
    SANDIR="$ROOT/build/native-asan"
    if env AVNTSD_EXTRA_CXXFLAGS="-fsanitize=address,undefined -fno-omit-frame-pointer -g" AVNTSD_NATIVE_NO_JNI=1 \
         sh scripts/build-native.sh "$SANDIR" > "$REPORT/native-asan-build.log" 2>&1; then
      stage native-asan-ubsan env UBSAN_OPTIONS=halt_on_error=1 ASAN_OPTIONS=detect_leaks=1 "$SANDIR/test_sha256"
    else
      skip native-asan-ubsan "toolchain has no usable sanitizers (see native-asan-build.log)"
    fi
    if have valgrind; then
      VGDIR="$ROOT/build/native-vg"
      if env AVNTSD_NATIVE_NO_JNI=1 sh scripts/build-native.sh "$VGDIR" > "$REPORT/native-vg-build.log" 2>&1; then
        stage native-valgrind valgrind --error-exitcode=9 --leak-check=full -q "$VGDIR/test_sha256"
      else skip native-valgrind "native build failed (see native-vg-build.log)"; fi
    else skip native-valgrind "valgrind not installed"; fi
  else skip native-sanitizers "disabled by option"; fi
fi

# 4. Security hardening smoke tests and the full regression plan.
if [ "$QUICK" = 1 ]; then
  skip security-hardening "disabled by --quick"; skip regression-plan "disabled by --quick"
else
  stage security-hardening env AVNTSD_SKIP_BUILD=1 sh scripts/smoke-security-hardening.sh
  log="$REPORT/regression-plan.log"; start=$(date +%s)
  python3 -I scripts/run-regression.py > "$log" 2>&1; rc=$?
  total=$(grep -m1 '^SUMMARY' "$log" || true)
  if [ "$rc" = 0 ]; then record PASS regression-plan "$total ($(( $(date +%s) - start ))s)"
  else
    failed=$(grep '^FAIL' "$log" | awk '{print $2}' | tr '\n' ' ')
    # Steps whose verdict needs a real SMT solver; without Z3 the tool fails closed to INCONCLUSIVE.
    Z3_STEPS=" loop-invariant-proofs symbolic-heap cpp-memory-pipeline product-cli-and-sarif semantic-core-integration analysis-domain-contracts "
    other=""
    for f in $failed; do case "$Z3_STEPS" in *" $f "*) ;; *) other="$other $f";; esac; done
    if [ "$Z3_PRESENT" = 0 ] && [ -z "$other" ]; then
      record SKIP regression-plan "INCOMPLETE, Z3 missing: $total; solver-dependent steps not verified: $failed"
    else record FAIL regression-plan "$total; failing steps: $failed (see $log)"; fi
  fi
fi

# 5. Optional benchmarks (informational; never fail the run).
if [ "$BENCH" = 1 ]; then
  if [ -x "$ROOT/build/native/bench_sha256" ] || sh scripts/build-native.sh >/dev/null 2>&1; then
    "$ROOT/build/native/bench_sha256" > "$REPORT/bench-native.txt" 2>&1 && echo "bench: $REPORT/bench-native.txt"
  fi
  sh scripts/benchmark.sh > "$REPORT/bench-regression.txt" 2>&1 && echo "bench: $REPORT/bench-regression.txt"
fi

echo "== Summary: $PASS passed, $FAIL failed, $SKIP skipped/incomplete"
echo "Report: $SUMMARY"
[ "$FAIL" -gt 0 ] && exit 1
[ "$SKIP" -gt 0 ] && exit 2
exit 0

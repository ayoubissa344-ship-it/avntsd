#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
mkdir -p "$ROOT/build/test-classes"
rm -rf "$ROOT/build/test-classes" && mkdir -p "$ROOT/build/test-classes"
"$ROOT/scripts/javac.sh" --release 21 -encoding UTF-8 -cp "$ROOT/build/classes" -d "$ROOT/build/test-classes" "$ROOT/src/test/java/com/avntsd/unit/analysis/AnalysisDomainContractTest.java"
java -ea -cp "$ROOT/build/classes:$ROOT/build/test-classes" com.avntsd.unit.analysis.AnalysisDomainContractTest "$ROOT/bin/z3-native"

"$ROOT/bin/avntsd" capabilities | grep -q "LOCAL_MEMORY"
"$ROOT/bin/avntsd" interprocedural "$ROOT/examples/analysis/interprocedural.avir.json" | grep -q "SUMMARY AVAILABLE"
"$ROOT/bin/avntsd" integer-check 'unsigned long int' add 18446744073709551615 1 | grep -q "STATUS=UNSIGNED_WRAP"
"$ROOT/bin/avntsd" integer-check char8_t add 255 1 | grep -q "OPERATION_TYPE=int"
"$ROOT/bin/avntsd" integer-check char16_t add 32767 1 | grep -q "OPERATION_TYPE=int"
"$ROOT/bin/avntsd" integer-check char32_t add 4294967295 1 | grep -q "OPERATION_TYPE=unsigned int"
"$ROOT/bin/avntsd" integer-check wchar_t add 2147483647 1 | grep -q "OPERATION_TYPE=int"
# Native execution must be an explicit opt-in, even for a direct replay command.
set +e
"$ROOT/bin/avntsd" replay "$ROOT/examples/analysis/replay-demo.cpp" --function decrement --args 4 --expect 3 --compiler clang++ > "$ROOT/build/replay-optin.txt" 2>&1
REPLAY_GUARD_RC=$?
set -e
[ "$REPLAY_GUARD_RC" -eq 2 ]
grep -q -- '--unsafe-allow-native-execution' "$ROOT/build/replay-optin.txt"

"$ROOT/bin/avntsd" replay "$ROOT/examples/analysis/replay-demo.cpp" --function decrement --args 4 --expect 3 --compiler clang++ --unsafe-allow-native-execution | grep -q "REPLAY MATCHED"
"$ROOT/bin/avntsd" replay "$ROOT/examples/analysis/replay-demo.cpp" --function decrement --model "$ROOT/examples/analysis/decrement-model.txt" --parameters value --property 'result >= value' --compiler clang++ --unsafe-allow-native-execution | grep -q "REPLAY COUNTEREXAMPLE_REPRODUCED"
echo "ANALYSIS DOMAIN CLI PASS: capabilities, interprocedural summaries, integer semantics, direct replay and model replay"

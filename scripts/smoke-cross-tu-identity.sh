#!/bin/sh
set -eu
D="$(cd "$(dirname "$0")/.." && pwd)"
"$D/scripts/build.sh" >/dev/null
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
cat > "$TMP/CrossTuIdentityCheck.java" <<'JAVA'
import com.avntsd.analysis.CrossTuIdentity;
public class CrossTuIdentityCheck {
  static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
  public static void main(String[] args) {
    var a = new CrossTuIdentity.TranslationUnit("src/a.cpp", "a1", "cfg", "c++17", "x86_64-linux-gnu");
    var b = new CrossTuIdentity.TranslationUnit("src/b.cpp", "b1", "cfg", "c++17", "x86_64-linux-gnu");
    check(CrossTuIdentity.compare(a,b).status() == CrossTuIdentity.Compatibility.COMPATIBLE, "matching build metadata must pass");
    var unknown = new CrossTuIdentity.TranslationUnit("src/c.cpp", "c1", "", "", "");
    check(CrossTuIdentity.compare(a,unknown).status() == CrossTuIdentity.Compatibility.INDETERMINATE, "unknown metadata must block merge");
    var wrongAbi = new CrossTuIdentity.TranslationUnit("src/d.cpp", "d1", "cfg", "c++17", "aarch64-linux-gnu");
    check(CrossTuIdentity.compare(a,wrongAbi).status() == CrossTuIdentity.Compatibility.INCOMPATIBLE, "ABI mismatch must fail");
    var wrongFlags = new CrossTuIdentity.TranslationUnit("src/e.cpp", "e1", "cfg-debug", "c++17", "x86_64-linux-gnu");
    check(CrossTuIdentity.compare(a,wrongFlags).status() == CrossTuIdentity.Compatibility.INCOMPATIBLE, "compile config mismatch must fail");
    var ext = new CrossTuIdentity.SymbolIdentity("_Z3foov", "external", "x86_64-linux-gnu", a.id());
    var local = new CrossTuIdentity.SymbolIdentity("helper", "internal", "x86_64-linux-gnu", a.id());
    check(ext.mergeableAcrossTranslationUnits(), "external ABI-qualified symbol must be mergeable");
    check(!local.mergeableAcrossTranslationUnits(), "internal symbol must remain TU-local");
    var global = new CrossTuIdentity.MemoryLocation(CrossTuIdentity.MemoryScope.EXTERNAL_GLOBAL, "g", "", "x86_64-linux-gnu");
    var localObject = new CrossTuIdentity.MemoryLocation(CrossTuIdentity.MemoryScope.LOCAL, "x", a.id(), "x86_64-linux-gnu");
    check(global.safeForCrossTuMerge(), "qualified external global must be eligible");
    check(!localObject.safeForCrossTuMerge(), "local object must not be cross-TU eligible");
    check(!new CrossTuIdentity.MemoryLocation(CrossTuIdentity.MemoryScope.EXTERNAL_GLOBAL, "g", "", "").safeForCrossTuMerge(), "unknown ABI must block global identity");
    System.out.println("PASS cross-TU compatibility, symbol linkage, memory scope and fail-closed gates");
  }
}
JAVA
"$D/scripts/javac.sh" --release 21 -cp "$D/build/classes" -d "$TMP" "$TMP/CrossTuIdentityCheck.java"
java -cp "$D/build/classes:$TMP" CrossTuIdentityCheck

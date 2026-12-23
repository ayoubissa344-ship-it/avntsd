#!/bin/sh
# Build a reproducible source distribution with invariant public filenames.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
OUT="${1:-$ROOT/dist}"
mkdir -p "$OUT"
OUT="$(CDPATH= cd -- "$OUT" && pwd)"

"$ROOT/scripts/validate-manifests.py"
"$ROOT/scripts/validate-source-comments.py"
"$ROOT/scripts/validate-documentation.py"
"$ROOT/scripts/build.sh"
"$ROOT/scripts/test-architecture.sh"
command -v python3 >/dev/null 2>&1 || { echo "ERROR: python3 is required to create a reproducible source archive" >&2; exit 2; }
command -v sha256sum >/dev/null 2>&1 || { echo "ERROR: sha256sum is required" >&2; exit 2; }
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
PKG="$TMP/avntsd"
mkdir -p "$PKG"
for item in README.md LICENSE LICENSE_STATUS.md CHANGELOG.md CONTRIBUTING.md SECURITY.md CODE_OF_CONDUCT.md native manifest.json pom.xml .gitignore .gitattributes bin docs examples benchmarks contracts scripts schemas src tests .github; do
  [ ! -e "$ROOT/$item" ] || cp -R "$ROOT/$item" "$PKG/"
done
rm -rf "$PKG/build" "$PKG/target" "$PKG/dist" "$PKG/.git" "$PKG/.avntsd"
"$PKG/scripts/sbom.sh" "$PKG/avntsd.cdx.json"
"$PKG/scripts/validate-manifests.py"
"$PKG/scripts/validate-source-comments.py"
find "$PKG" -type d -name .avntsd -prune -exec rm -rf {} +

# Fixed timestamps, sorted paths and preserved POSIX modes make the ZIP reproducible.
python3 - "$PKG" "$OUT/avntsd.zip" <<'PY'
from pathlib import Path
import os, stat, sys, zipfile
root = Path(sys.argv[1])
archive = Path(sys.argv[2])
with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
    files = sorted((p for p in root.rglob("*") if p.is_file()), key=lambda p: p.relative_to(root.parent).as_posix())
    for path in files:
        arcname = path.relative_to(root.parent).as_posix()
        info = zipfile.ZipInfo(arcname, date_time=(1980, 1, 1, 0, 0, 0))
        info.create_system = 3
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = (stat.S_IFREG | (path.stat().st_mode & 0o777)) << 16
        info.flag_bits |= 0x800
        zf.writestr(info, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
with zipfile.ZipFile(archive) as zf:
    bad = zf.testzip()
    if bad:
        raise SystemExit(f"archive integrity failure: {bad}")
PY
(
  cd "$OUT"
  sha256sum avntsd.zip > avntsd.sha256
)
printf 'PACKAGE: %s/avntsd.zip\n' "$OUT"
printf 'SHA256:  %s/avntsd.sha256\n' "$OUT"

#!/bin/sh
# Export or validate a compile_commands.json from an existing GN/Ninja build directory.
set -eu
usage() {
  echo "Usage: $0 <build-directory> [output-compile_commands.json]" >&2
  echo "Uses GN's existing compile_commands.json when present, otherwise Ninja's compdb tool." >&2
}
[ "$#" -ge 1 ] && [ "$#" -le 2 ] || { usage; exit 2; }
BUILD_DIR=$(CDPATH= cd -- "$1" 2>/dev/null && pwd) || { echo "ERROR: build directory does not exist: $1" >&2; exit 2; }
OUTPUT=${2:-"$BUILD_DIR/compile_commands.json"}
case "$OUTPUT" in /*) ;; *) OUTPUT="$PWD/$OUTPUT" ;; esac
mkdir -p "$(dirname -- "$OUTPUT")"
TMP=$(mktemp "$(dirname -- "$OUTPUT")/.compile_commands.XXXXXX")
trap 'rm -f "$TMP"' EXIT HUP INT TERM

if [ -f "$BUILD_DIR/compile_commands.json" ]; then
  cp "$BUILD_DIR/compile_commands.json" "$TMP"
else
  [ -f "$BUILD_DIR/build.ninja" ] || { echo "ERROR: neither compile_commands.json nor build.ninja exists in $BUILD_DIR" >&2; exit 2; }
  command -v ninja >/dev/null 2>&1 || { echo "ERROR: ninja is required to export the compilation database" >&2; exit 2; }
  ninja -C "$BUILD_DIR" -t compdb > "$TMP"
fi
python3 - "$TMP" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
try:
    data = json.loads(p.read_text(encoding="utf-8"))
except Exception as exc:
    raise SystemExit(f"ERROR: invalid compilation database JSON: {exc}")
if not isinstance(data, list):
    raise SystemExit("ERROR: compilation database root must be an array")
for i, entry in enumerate(data):
    if not isinstance(entry, dict):
        raise SystemExit(f"ERROR: entry {i} is not an object")
    if not isinstance(entry.get("directory"), str) or not entry["directory"]:
        raise SystemExit(f"ERROR: entry {i} has no directory")
    if not isinstance(entry.get("file"), str) or not entry["file"]:
        raise SystemExit(f"ERROR: entry {i} has no source file")
    if not (isinstance(entry.get("arguments"), list) and entry["arguments"] and all(isinstance(x, str) for x in entry["arguments"])) and not (isinstance(entry.get("command"), str) and entry["command"].strip()):
        raise SystemExit(f"ERROR: entry {i} requires non-empty arguments[] or command")
print(f"VALID compile_commands.json: {len(data)} entries")
PY
mv "$TMP" "$OUTPUT"
trap - EXIT HUP INT TERM
printf 'COMPILE_DATABASE: %s\n' "$OUTPUT"

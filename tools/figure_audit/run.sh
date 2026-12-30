#!/bin/sh
# Compiles the real pure engine plus FigureDump.kt with the local kotlinc and writes contact sheets.
# Usage: tools/figure_audit/run.sh [acting] [figure style] [motion feel]; OUT=/tmp/audit, SKIP_BUILD=1 reuses the last build
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
H="$ROOT/tools/localjvm"
KOTLIN_HOME=${KOTLIN_HOME:-/tmp/kotlinc}
[ -x "$KOTLIN_HOME/bin/kotlinc" ] || "$H/setup.sh"
CP="$KOTLIN_HOME/lib/kotlin-stdlib.jar:$KOTLIN_HOME/lib/kotlin-reflect.jar"
M="$ROOT/app/src/main/java/com/example"
BUILD=${BUILD:-/tmp/figure_audit_build}
if [ "${SKIP_BUILD:-}" != "1" ]; then
  MAIN=$(sed "s#^#$M/#" "$H/main_files.txt" | tr '\n' ' ')
  rm -rf "$BUILD"; mkdir -p "$BUILD/main" "$BUILD/audit"
  "$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -cp "$CP" -d "$BUILD/main" "$H/stubs/serialization.kt" "$H/stubs/cuetime.kt" "$H/stubs/androidlog.kt" $MAIN
  "$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -Xfriend-paths="$BUILD/main" -cp "$BUILD/main:$CP" -d "$BUILD/audit" "$ROOT"/tools/figure_audit/*.kt
fi
OUT=${OUT:-/tmp/audit}
mkdir -p "$OUT"
java -cp "$BUILD/main:$BUILD/audit:$CP" figureaudit.FigureDumpKt "${1:-NORMAL}" "${2:-NATURAL}" "${3:-NATURAL}" > "$OUT/prims.txt"
python3 "$ROOT/tools/figure_audit/render.py" "$OUT/prims.txt" "$OUT"

#!/bin/sh
# T1: renders a PNG contact sheet of what the real shared engine produces (see README.md).
#   tools/contact/run.sh [script.json] [--out PATH] [--times 1,2.5,4 | --range a:b:step | --n N] [--cols C] [--tile WxH]
#                        [--landscape] [--env speech|silence|noisy] [--acting OFF|SUBTLE|NORMAL|BOLD] [--audio SEC]
#                        [--wav NARRATION.wav] [--music-wav MUSIC.wav] [--wav-start SEC]   (WP3.7: audio-reactive overlays; see README.md)
# The engine is compiled once with the standalone kotlinc of tools/localjvm and cached under $OUT, keyed by a content stamp.
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
H="$ROOT/tools/localjvm"
C="$ROOT/tools/contact"
KOTLIN_HOME=${KOTLIN_HOME:-/tmp/kotlinc}
OUT=${OUT:-/tmp/contact-out}
[ -x "$KOTLIN_HOME/bin/kotlinc" ] || "$H/setup.sh"
CP="$KOTLIN_HOME/lib/kotlin-stdlib.jar:$KOTLIN_HOME/lib/kotlin-reflect.jar"
M="$ROOT/app/src/main/java/com/example"
T="$ROOT/app/src/test/java/com/example"
MAIN=$(sed "s#^#$M/#" "$H/main_files.txt" | tr '\n' ' ')
STUBS="$H/stubs/serialization.kt $H/stubs/mouthshape.kt $H/stubs/androidlog.kt"
TOOL="$H/LocalJson.kt $T/EngineHarness.kt $T/TestEnvelopes.kt $C/ContactSheet.kt"
mkdir -p "$OUT"
S1=$(cat $STUBS $MAIN | sha1sum | awk '{print $1}')
if [ "$(cat "$OUT/main.stamp" 2>/dev/null)" != "$S1" ]; then
  rm -rf "$OUT/main" "$OUT/tool" "$OUT/tool.stamp"; mkdir -p "$OUT/main"
  "$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -cp "$CP" -d "$OUT/main" $STUBS $MAIN
  echo "$S1" > "$OUT/main.stamp"
fi
S2=$(cat $TOOL | sha1sum | awk '{print $1}')
if [ "$(cat "$OUT/tool.stamp" 2>/dev/null)" != "$S2" ]; then
  rm -rf "$OUT/tool"; mkdir -p "$OUT/tool"
  "$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -cp "$OUT/main:$CP" -d "$OUT/tool" $TOOL
  echo "$S2" > "$OUT/tool.stamp"
fi
exec java -Djava.awt.headless=true -Drepo.root="$ROOT" -cp "$OUT/main:$OUT/tool:$CP" contact.ContactSheetKt "$@"

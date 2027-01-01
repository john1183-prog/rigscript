#!/bin/sh
# Compiles the pure engine plus the JVM tests with a standalone kotlinc (no Gradle, no Android) and runs them.
# Usage: tools/localjvm/run.sh [fully.qualified.TestClass ...]   (default: the classes below)
# Output of the golden test lands in $OUT/run/build/golden-actual/.
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
H="$ROOT/tools/localjvm"
KOTLIN_HOME=${KOTLIN_HOME:-/tmp/kotlinc}
OUT=${OUT:-/tmp/localjvm-out}
[ -x "$KOTLIN_HOME/bin/kotlinc" ] || "$H/setup.sh"
CP="$KOTLIN_HOME/lib/kotlin-stdlib.jar:$KOTLIN_HOME/lib/kotlin-reflect.jar"
M="$ROOT/app/src/main/java/com/example"
T="$ROOT/app/src/test/java/com/example"
MAIN=$(sed "s#^#$M/#" "$H/main_files.txt" | tr '\n' ' ')
TEST=$(sed "s#^#$T/#" "$H/test_files.txt" | tr '\n' ' ')
# RUN_ONLY=1 reuses the last compile in $OUT (a full compile and a full run do not fit in one short shell call).
if [ "${RUN_ONLY:-}" != "1" ]; then
rm -rf "$OUT"
mkdir -p "$OUT/main" "$OUT/test" "$OUT/run"
"$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -cp "$CP" -d "$OUT/main" \
  "$H/stubs/serialization.kt" "$H/stubs/cuetime.kt" "$H/stubs/androidlog.kt" $MAIN
"$KOTLIN_HOME/bin/kotlinc" -nowarn -jvm-target 17 -Xfriend-paths="$OUT/main" -cp "$OUT/main:$CP" -d "$OUT/test" \
  "$H/stubs/junit.kt" "$H/LocalJson.kt" "$H/LocalDocCodec.kt" "$H/LocalFixtures.kt" "$H/LocalRunner.kt" $TEST
fi
[ "${COMPILE_ONLY:-}" = "1" ] && exit 0
rm -rf "$OUT/run"; mkdir -p "$OUT/run"
CLASSES=${*:-"com.example.TestEnvelopesTest com.example.FixtureParseTest com.example.GoldenCompareTest com.example.EngineInvariantTest com.example.SpringParityTest com.example.ExportAudioPlanTest com.example.ExportLogTest com.example.AudioMathTest com.example.GlesEligibilityTest com.example.GlesAcceptanceTest com.example.DiagnosticsDspTest com.example.DiagnosticsFixturesTest com.example.DiagnosticsFramesTest com.example.DiagnosticsReportTest com.example.ActingLayerTest com.example.ActingMotionTest com.example.FaceGeometryTest com.example.FaceMotionTest com.example.MouthMotionTest com.example.MoodMotionTest com.example.ShowcaseSampleTest com.example.IntentSchemaTest com.example.ActVerbTest com.example.EmoteExpanderTest com.example.KineticTextTest com.example.OverlayBehaviorTest com.example.OnsetDetectorTest com.example.BandAnalyzerTest com.example.AudioReactTest com.example.OverlayTransitionTest com.example.OverlayChartTest com.example.TranscriptTest com.example.PromptPackTest com.example.PromptSchemaTest com.example.ScriptPatchTest com.example.ReviewSheetPlanTest com.example.SrtWriterTest com.example.LimbEndsTest com.example.CameraReactTest com.example.ScriptMarkersTest com.example.ScriptValidatorRulesTest com.example.RepairHintsTest com.example.ExportBackendPlanTest com.example.ExportSettingsRendererTest com.example.TrailGeometryTest com.example.OverlayParityRulesTest com.example.TextLayoutMathTest com.example.CaptionFitTest com.example.CaptionBreaksTest com.example.TextRasterScaleTest com.example.PolygonFringeTest com.example.EditorLimitsTest com.example.PerfReportTest com.example.DocJsonTest com.example.ProjectDocTest com.example.DocPatchTest com.example.DocStoreTest com.example.DocStoreUpdateTest com.example.EditorPresenterTest com.example.DocTextTest com.example.AiPatchTest com.example.DocSingleWriterTest com.example.DocSelfCheckTest com.example.DocLaunchSafetyTest com.example.DocPerfProbeTest com.example.DocIncrementalTest com.example.DocTextApplyTest com.example.ControlModelTest com.example.ThemeSpecTest com.example.StressDecodeTest com.example.TimePairsTest com.example.LiveConsoleTest com.example.IncrementalPreviewTest com.example.SettingsRegistryTest com.example.RigcheckGapTest com.example.ChunkedTextTest com.example.TextPagerTest com.example.TimelineBarsTest com.example.RepairPromptSizeTest com.example.SynthTest com.example.SynthCuesTest com.example.SoundItemsTest com.example.MediaTest com.example.VideoMathTest com.example.PathTest com.example.PathEditTest com.example.VideoReverseTest com.example.SoundDriveTest com.example.PatternGridTest com.example.MotionFeelTest com.example.NaturalPosesTest com.example.WalkerTest com.example.FigureDrawTest com.example.CastTest com.example.GoldenTest"}
status=0
(cd "$OUT/run" && java -Drepo.root="$ROOT" -Drigscript.updateSheet="${UPDATE_SHEET:-}" -cp "$OUT/main:$OUT/test:$CP" localjvm.LocalRunnerKt $CLASSES > out.txt 2>&1) || status=$?
grep -v '^CAPTURE|' "$OUT/run/out.txt" || true
exit $status

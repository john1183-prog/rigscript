package figureaudit

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppearanceSettings
import com.example.data.ScriptEvent
import com.example.engine.Expression
import com.example.engine.FaceGeometry
import com.example.engine.FigureDrawOrder
import com.example.engine.FigureStyle
import com.example.engine.MotionFeel
import com.example.engine.NaturalPoses
import com.example.engine.MouthShape
import com.example.engine.PlaybackEngine
import com.example.engine.ResolvedFace
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.acting.ActingContext
import com.example.engine.acting.ActingIntensity
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/*
 * Visual audit of every figure action, from the REAL engine (compile with tools/figure_audit/run.sh, never by CI).
 * Prints drawing primitives in 1080x1920 canvas pixels; render.py turns them into contact sheets.
 * The forward kinematics below is computeFkMatrices written without android.graphics.Matrix.
 */
private const val W = 1080f
private const val H = 1920f
private var appearance = AppearanceSettings()
private var style = FigureStyle.NATURAL
private var feel = MotionFeel.NATURAL

private fun f(v: Float) = String.format(Locale.US, "%.2f", v)

private fun dumpFigure(engine: PlaybackEngine) {
    val bones = StickFigureRig.BONES
    val angles = engine.renderAngles
    val dim = W
    val scale = dim * (engine.currentFigureScale ?: appearance.characterScale)
    val rootX = W * (engine.currentFigureX ?: appearance.rootAnchorX)
    val rootY = H * (engine.currentFigureY ?: appearance.rootAnchorY) + engine.currentHipBobOffset * scale
    val abs = FloatArray(bones.size)
    val tipX = FloatArray(bones.size)
    val tipY = FloatArray(bones.size)
    val width = appearance.boneStrokeNormalized * dim
    val stretch = engine.currentStretch
    val lines = Array(bones.size) { StringBuilder() }
    for (i in bones.indices) {
        val b = bones[i]
        val parent = b.parentId?.let { StickFigureRig.BONE_INDEX.getValue(it) }
        abs[i] = (parent?.let { abs[it] } ?: 0f) + angles[i]
        val sx = parent?.let { tipX[it] } ?: rootX
        val sy = parent?.let { tipY[it] } ?: rootY
        val len = b.normalizedLength * scale * (if (b.id == "head") appearance.neckLengthMultiplier else if (b.id == "torso") stretch else 1f)
        val rad = Math.toRadians(abs[i].toDouble())
        val ex = sx + (len * cos(rad)).toFloat()
        val ey = sy + (len * sin(rad)).toFloat()
        tipX[i] = ex; tipY[i] = ey
        if (b.isHeadBone) {
            val hsm = appearance.headScaleMultiplier
            val r = b.headNormalizedRadius * scale * hsm
            if (stretch == 1f) lines[i].appendLine("C ${f(ex)} ${f(ey)} ${f(r)} H")
            else { val k = kotlin.math.sqrt(stretch); lines[i].appendLine("E ${f(ex)} ${f(ey)} ${f(r / k)} ${f(r * k)} ${f(FaceGeometry.headRotationDeg(ex, ey, sx, sy))} H") }
            val face = engine.renderFace ?: ResolvedFace().setLegacy(engine.currentExpression, 1f)
            val mouth = FaceGeometry.mouthClearOfEyes(
                FaceGeometry.mouth(ex, ey, sx, sy, r, engine.currentMouthShape, engine.currentAmplitude, face, hsm),
                ex, ey, sx, sy, r, face.eyeRadiusFrac, hsm, appearance)
            lines[i].appendLine("E ${f(mouth.cx)} ${f(mouth.cy)} ${f(mouth.halfWidth)} ${f(mouth.halfHeight)} ${f(mouth.rotationDeg)} F")
            val eyes = FaceGeometry.eyes(ex, ey, sx, sy, r, face, hsm, appearance)
            for (e in listOf(eyes.left, eyes.right)) lines[i].appendLine("E ${f(e.cx)} ${f(e.cy)} ${f(e.halfWidth)} ${f(e.halfHeight)} ${f(e.rotationDeg)} F")
            FaceGeometry.brows(eyes, face)?.let { brows ->
                for (l in listOf(brows.left, brows.right)) lines[i].appendLine("L ${f(l.sx)} ${f(l.sy)} ${f(l.ex)} ${f(l.ey)} ${f(brows.halfWidth * 2f)} F")
            }
        } else {
            lines[i].appendLine("L ${f(sx)} ${f(sy)} ${f(ex)} ${f(ey)} ${f(width)} B")
        }
    }
    for (i in FigureDrawOrder.of(style.name)) print(lines[i])
}

private fun engineFor(events: List<ScriptEvent>, intensity: ActingIntensity): PlaybackEngine {
    val e = PlaybackEngine()
    e.amplitudeSettings = AmplitudeSettings(motionFeel = feel.name)
    e.actingContext = ActingContext(intensity, ActingContext.seedForProject("audit"))
    e.loadTimeline(TimelineCompiler.compile(AnimScript(events = events), NaturalPoses.resolver(style) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }))
    return e
}

private fun tile(sheet: String, row: Int, col: Int, label: String, engine: PlaybackEngine, t: Float) {
    engine.seekTo(t)
    println("T $sheet $row $col ${label.replace(' ', '_')} ${f(engine.currentFigureX ?: appearance.rootAnchorX)}")
    dumpFigure(engine)
}

private fun ev(t: Float, pose: String?, dur: Float = 0.5f, ease: String = "ease_in_out", expression: String? = null, act: String? = null,
               actTarget: String? = null) = ScriptEvent(timeSec = t, pose = pose, duration = dur, ease = ease, expression = expression,
    act = act, actTarget = actTarget)

fun main(args: Array<String>) {
    val intensity = ActingIntensity.parse(args.getOrNull(0))
    style = FigureStyle.parse(args.getOrNull(1))
    feel = MotionFeel.parse(args.getOrNull(2))
    // 1. every built-in pose, settled
    StickFigureRig.BUILT_IN_POSES.forEachIndexed { k, p ->
        val e = engineFor(listOf(ev(0f, "stand_straight", 0.1f), ev(0.5f, p.id)), intensity)
        tile("poses", k / 5, k % 5, p.id, e, 3.0f)
    }
    // 2. transitions, sampled through the move and its settle
    val pairs = listOf("stand_straight>wave", "wave>stand_straight", "stand_straight>jump", "stand_straight>sit",
        "stand_straight>tired", "explain>point_right", "point_left>point_right", "celebrate>sleepy", "stand_straight>think",
        "walk_a>walk_b", "jog_a>jog_b", "shrug>open_hands", "sit>stand_straight", "jump>stand_straight")
    val fracs = floatArrayOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1.0f, 1.25f, 1.6f)
    pairs.forEachIndexed { row, pair ->
        val (a, b) = pair.split(">")
        val e = engineFor(listOf(ev(0f, a, 0.1f), ev(1.0f, b, 0.6f)), intensity)
        fracs.forEachIndexed { col, k -> tile("transitions", row, col, "$pair@${f(k)}", e, 1.0f + 0.6f * k) }
    }
    // 3. intent verbs on a standing figure
    val verbs = listOf("nod", "shake_head", "emphasize", "react_surprise", "react_think", "react_laugh", "react_sad", "look_away",
        "look_at:left", "point_at:right", "point_at:up", "point_at:left")
    val times = floatArrayOf(0.1f, 0.25f, 0.4f, 0.6f, 0.85f, 1.2f, 1.8f, 2.6f)
    verbs.forEachIndexed { row, v ->
        val parts = v.split(":")
        val e = engineFor(listOf(ev(0f, "stand_straight", 0.1f), ev(1.0f, null, 0.5f, act = parts[0], actTarget = parts.getOrNull(1))), intensity)
        times.forEachIndexed { col, dt -> tile("verbs", row, col, "$v@$dt", e, 1.0f + dt) }
    }
    // 3b. dense frames of a few big moves (shows wind-up, arcs, squash and stretch)
    listOf("stand_straight>celebrate", "stand_straight>jump", "sit>present").forEachIndexed { row, pair ->
        val (a, b) = pair.split(">")
        val e = engineFor(listOf(ev(0f, a, 0.1f), ev(1.0f, b, 0.8f)), intensity)
        floatArrayOf(0f, 0.09f, 0.18f, 0.3f, 0.42f, 0.55f, 0.66f, 0.76f, 0.87f, 1.0f).forEachIndexed { col, k ->
            tile("dense", row, col, "$pair@${f(k)}", e, 1.0f + 0.8f * k)
        }
    }
    // 4. expressions
    listOf("normal", "wide", "squint", "worried", "angry", "happy").forEachIndexed { k, x ->
        val e = engineFor(listOf(ev(0f, "stand_straight", 0.1f, expression = x)), intensity)
        tile("faces", 0, k, x, e, 2.0f)
    }
}

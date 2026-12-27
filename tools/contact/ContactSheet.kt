package contact

import com.example.EngineHarness
import com.example.TestEnvelopes
import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppearanceSettings
import com.example.engine.FaceGeometry
import com.example.engine.KineticText
import com.example.engine.LimbEnds
import com.example.engine.OverlayResolver
import com.example.engine.PlaybackEngine
import com.example.engine.ResolvedOverlay
import com.example.engine.SceneAtmosphere
import com.example.engine.SceneShape
import com.example.engine.StickFigureRig
import com.example.engine.TextLayoutMath
import com.example.engine.acting.ActingContext
import com.example.engine.acting.ActingStage
import localjvm.LocalJson
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * T1: a contact sheet of what the shared engine produces, so a reviewer can SEE composition, timing and motion without a
 * device. It runs the real PlaybackEngine (acting layer included) and OverlayResolver at chosen times and draws the result
 * with Java2D: figure (bones from `renderAngles` through StickFigureRig, face from FaceGeometry), overlay shapes, text and
 * kinetic text units, captions. NOT pixel-identical to Android (text is approximated with drawString, no scene shapes,
 * atmosphere or camera shake, glow is a few translucent strokes); it is for composition, timing and motion review.
 * Usage: see tools/contact/README.md.
 */

private class Options {
    var script: String? = null
    var out = "/tmp/contact/sheet.png"
    var times: List<Float>? = null
    var n = 12
    var cols = 0
    var tileW = 0
    var tileH = 0
    var landscape = false
    var env = "speech"
    var acting = "NORMAL"
    var audioSec = 0f
    var wav: String? = null
    var musicWav: String? = null
    var wavStart = 0f
    var hands = false
    var feet = false
    var dump: String? = null
}

private fun parseArgs(args: Array<String>): Options {
    val o = Options()
    var i = 0
    fun next(): String { i++; return args[i] }
    while (i < args.size) {
        when (val a = args[i]) {
            "--out" -> o.out = next()
            "--times" -> o.times = next().split(",").filter { it.isNotBlank() }.map { it.trim().toFloat() }
            "--range" -> {
                val p = next().split(":").map { it.toFloat() }
                val from = p[0]; val to = p[1]; val step = if (p.size > 2) p[2] else 1f
                val l = ArrayList<Float>()
                var t = from
                while (t <= to + 1e-4f && l.size < 400) { l.add(t); t += step }
                o.times = l
            }
            "--n" -> o.n = next().toInt()
            "--cols" -> o.cols = next().toInt()
            "--tile" -> { val p = next().lowercase().split("x"); o.tileW = p[0].toInt(); o.tileH = p[1].toInt() }
            "--landscape" -> o.landscape = true
            "--hands" -> o.hands = true
            "--feet" -> o.feet = true
            "--dump" -> o.dump = next()
            "--env" -> o.env = next()
            "--acting" -> o.acting = next().uppercase()
            "--audio" -> o.audioSec = next().toFloat()
            "--wav" -> o.wav = next()
            "--music-wav" -> o.musicWav = next()
            "--wav-start" -> o.wavStart = next().toFloat()
            else -> if (a.startsWith("--")) error("unknown option $a") else o.script = a
        }
        i++
    }
    if (o.tileW == 0) { if (o.landscape) { o.tileW = 384; o.tileH = 216 } else { o.tileW = 216; o.tileH = 384 } }
    if (o.cols == 0) o.cols = if (o.tileW > o.tileH) 3 else 5
    return o
}

private fun col(argb: Long, opacity: Float = 1f): Color {
    val a = (((argb shr 24) and 0xFF) * opacity).toInt().coerceIn(0, 255)
    return Color(((argb shr 16) and 0xFF).toInt(), ((argb shr 8) and 0xFF).toInt(), (argb and 0xFF).toInt(), a)
}

private fun Graphics2D.tr(x: Float, y: Float) = translate(x.toDouble(), y.toDouble())

/** One laid-out text block: wrapped lines as [start, end) ranges of the text, the font and its metrics. */
private class Lay(val font: Font, val fm: FontMetrics, val lines: List<IntArray>, val text: String, val align: String) {
    val lh: Float = fm.height.toFloat()
    val ascent: Float = fm.ascent.toFloat()
    val totalH: Float = lines.size * lh
    fun lineW(l: IntArray): Float = fm.stringWidth(text.substring(l[0], l[1])).toFloat()
    fun lineLeft(l: IntArray): Float = when (align) { "left" -> 0f; "right" -> -lineW(l); else -> -lineW(l) / 2f }
    fun lineTop(i: Int): Float = -totalH / 2f + i * lh
}

private class FrameDrawer(val appearance: AppearanceSettings) {
    private val bones = StickFigureRig.BONES
    private val n = StickFigureRig.BONE_COUNT

    fun draw(g: Graphics2D, e: PlaybackEngine, w: Int, h: Int, t: Float) {
        val ov = e.currentFigureOverrides
        val minDim = min(w, h).toFloat()
        val figureScaleDim = if (w < h) w.toFloat() else h * (9f / 16f)
        val scale = figureScaleDim * (ov.scale ?: appearance.characterScale)
        val rootX = w * (ov.x ?: appearance.rootAnchorX)
        val rootY = h * (ov.y ?: appearance.rootAnchorY) + e.currentHipBobOffset * scale
        val base = g.transform

        // Camera (zoom and pan; shake is not drawn): same composition as RigRenderer.draw.
        val zoom = max(0.1f, e.currentCameraZoom)
        g.tr(w / 2f, h / 2f); g.scale(zoom.toDouble(), zoom.toDouble()); g.tr(-w / 2f, -h / 2f)
        g.tr(e.currentCameraPanX * w / zoom, e.currentCameraPanY * h / zoom)

        // Background / scene bands.
        val bgColor = ov.bgColor ?: appearance.exportBgColor
        val groundFrac = ov.groundLineYFraction ?: appearance.groundLineYFraction
        val big = Rectangle2D.Float(-w.toFloat(), -h.toFloat(), w * 3f, h * 3f)
        val sky = e.currentSkyColor
        val ground = e.currentGroundColor
        val gradientNow = ov.backgroundStyle == "gradient" || (sky == null && ground == null && (ov.backgroundStyle ?: appearance.backgroundStyle) == "gradient")
        if (gradientNow) {
            val end = ov.backgroundGradientColor ?: appearance.backgroundGradientColor
            g.paint = GradientPaint(0f, 0f, col(bgColor), 0f, h.toFloat(), col(end)); g.fill(big)
        } else if (sky != null || ground != null) {
            val hz = h * (e.currentHorizonY ?: groundFrac)
            g.color = col(sky ?: bgColor); g.fill(Rectangle2D.Float(-w.toFloat(), -h.toFloat(), w * 3f, hz + h))
            g.color = col(ground ?: bgColor); g.fill(Rectangle2D.Float(-w.toFloat(), hz, w * 3f, h * 2f))
        } else {
            g.color = col(bgColor); g.fill(big)
        }
        if (ov.showGroundLine ?: appearance.showGroundLine) {
            g.color = col(ov.groundLineColor ?: appearance.groundLineColor); g.stroke = BasicStroke(2f)
            g.draw(Line2D.Float(-w.toFloat(), h * groundFrac, w * 2f, h * groundFrac))
        }

        // FK and bone anchors for parented overlays.
        val mats = fk(e.renderAngles, rootX, rootY, scale)
        val timeResolved = e.currentOverlays
        val anchors = HashMap<String, Pair<Float, Float>>()
        if (timeResolved.any { it.parentBone != null }) {
            for (i in 0 until n) {
                val b = bones[i]
                val len = b.normalizedLength * scale * (if (b.isHeadBone) appearance.neckLengthMultiplier else 1f)
                val p = floatArrayOf(len, 0f).let { mapPoint(mats[i], it[0], it[1]) }
                anchors[b.id] = (p[0] / w) to (p[1] / h)
            }
        }
        val resolved = if (timeResolved.isNotEmpty()) OverlayResolver.applyParenting(timeResolved, anchors) else emptyList()
        val (worldOv, screenOv) = resolved.partition { !it.screenSpace }
        val (behind, front) = worldOv.partition { !it.inFrontOfFigure }

        for (l in behind) drawOverlay(g, w, h, l)
        if ((ov.opacity ?: 1f) > 0.001f) drawFigure(g, e, mats, scale, figureScaleDim, ov.boneColor, ov.headColor, ov.headScale, ov.mouthColor, ov.eyeColor, ov.eyebrowColor, ov.opacity ?: 1f)
        for (l in front) drawOverlay(g, w, h, l)
        g.transform = base

        for (l in screenOv) drawOverlay(g, w, h, l)
        e.currentCaption?.takeIf { it.isNotBlank() }?.let { drawCaption(g, w, h, it) }
    }

    /** The main figure at the engine's current time as plain numbers in pixels (camera not applied), for prototypes. */
    fun dump(e: PlaybackEngine, w: Int, h: Int, t: Float): String {
        val ov = e.currentFigureOverrides
        val figureScaleDim = if (w < h) w.toFloat() else h * (9f / 16f)
        val scale = figureScaleDim * (ov.scale ?: appearance.characterScale)
        val mats = fk(e.renderAngles, w * (ov.x ?: appearance.rootAnchorX), h * (ov.y ?: appearance.rootAnchorY) + e.currentHipBobOffset * scale, scale)
        val out = StringBuilder("t %.4f %.3f\n".format(java.util.Locale.ROOT, t, appearance.boneStrokeNormalized * figureScaleDim))
        fun row(vararg v: Any) = out.append(v.joinToString(" ") { if (it is Float) "%.2f".format(java.util.Locale.ROOT, it) else it.toString() }).append('\n')
        for (i in 0 until n) {
            val b = bones[i]
            val len = b.normalizedLength * scale * (if (b.isHeadBone) appearance.neckLengthMultiplier else 1f)
            val s = mapPoint(mats[i], 0f, 0f)
            val d = mapPoint(mats[i], len, 0f)
            if (!b.isHeadBone) { row("bone", b.id, s[0], s[1], d[0], d[1]); continue }
            val headScale = ov.headScale ?: appearance.headScaleMultiplier
            val r = b.headNormalizedRadius * scale * headScale
            row("head", d[0], d[1], r)
            val face = e.renderFace
            val m = if (face != null) FaceGeometry.mouth(d[0], d[1], s[0], s[1], r, e.currentMouthShape, e.currentAmplitude, face, headScale)
                    else FaceGeometry.mouth(d[0], d[1], s[0], s[1], r, e.currentMouthShape, e.currentAmplitude, e.currentExpression, headScale)
            row("mouth", m.cx, m.cy, m.halfWidth, m.halfHeight, m.rotationDeg)
        }
        return out.toString()
    }

    private fun fk(angles: FloatArray, rootX: Float, rootY: Float, scale: Float): Array<AffineTransform> {
        val out = Array(n) { AffineTransform() }
        for (i in 0 until n) {
            val b = bones[i]
            val m = out[i]
            val pid = b.parentId
            if (pid == null) {
                m.translate(rootX.toDouble(), rootY.toDouble())
            } else {
                val p = StickFigureRig.BONE_INDEX[pid] ?: continue
                m.setTransform(out[p]); m.translate((bones[p].normalizedLength * scale).toDouble(), 0.0)
            }
            m.rotate(Math.toRadians(angles[i].toDouble()))
        }
        return out
    }

    private fun mapPoint(m: AffineTransform, x: Float, y: Float): FloatArray {
        val src = doubleArrayOf(x.toDouble(), y.toDouble()); val dst = DoubleArray(2)
        m.transform(src, 0, dst, 0, 1)
        return floatArrayOf(dst[0].toFloat(), dst[1].toFloat())
    }

    private fun drawFigure(
        g: Graphics2D, e: PlaybackEngine, mats: Array<AffineTransform>, scale: Float, figureScaleDim: Float,
        boneC: Long?, headC: Long?, headScaleOv: Float?, mouthC: Long?, eyeC: Long?, browC: Long?, opacity: Float
    ) {
        val boneCol = col(boneC ?: appearance.boneColor, opacity)
        val headCol = col(headC ?: boneC ?: appearance.headColor, opacity)
        val headScale = headScaleOv ?: appearance.headScaleMultiplier
        val stroke = BasicStroke(appearance.boneStrokeNormalized * figureScaleDim, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val face = e.renderFace
        for (i in 0 until n) {
            val b = bones[i]
            val len = b.normalizedLength * scale * (if (b.isHeadBone) appearance.neckLengthMultiplier else 1f)
            val s = mapPoint(mats[i], 0f, 0f)
            val d = mapPoint(mats[i], len, 0f)
            if (b.isHeadBone) {
                val r = b.headNormalizedRadius * scale * headScale
                g.color = headCol
                g.fill(Ellipse2D.Float(d[0] - r, d[1] - r, 2 * r, 2 * r))
                if (appearance.showMouth) {
                    val m = if (face != null) FaceGeometry.mouth(d[0], d[1], s[0], s[1], r, e.currentMouthShape, e.currentAmplitude, face, headScale)
                            else FaceGeometry.mouth(d[0], d[1], s[0], s[1], r, e.currentMouthShape, e.currentAmplitude, e.currentExpression, headScale)
                    g.color = col(mouthC ?: appearance.mouthColor, opacity)
                    fillOval(g, m.cx, m.cy, m.halfWidth, m.halfHeight, m.rotationDeg)
                }
                if (appearance.showEyes) {
                    val eyes = if (face != null) FaceGeometry.eyes(d[0], d[1], s[0], s[1], r, face, headScale, appearance)
                               else FaceGeometry.eyes(d[0], d[1], s[0], s[1], r, e.currentEyeOpenness, e.currentExpression, headScale, appearance)
                    g.color = col(eyeC ?: appearance.eyeColor, opacity)
                    fillOval(g, eyes.left.cx, eyes.left.cy, eyes.left.halfWidth, eyes.left.halfHeight, eyes.left.rotationDeg)
                    fillOval(g, eyes.right.cx, eyes.right.cy, eyes.right.halfWidth, eyes.right.halfHeight, eyes.right.rotationDeg)
                    val brows = if (face != null) FaceGeometry.brows(eyes, face) else FaceGeometry.brows(eyes, e.currentExpression)
                    if (brows != null) {
                        g.color = col(browC ?: appearance.eyebrowColor, opacity)
                        g.stroke = BasicStroke(brows.halfWidth * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                        g.draw(Line2D.Float(brows.left.sx, brows.left.sy, brows.left.ex, brows.left.ey))
                        g.draw(Line2D.Float(brows.right.sx, brows.right.sy, brows.right.ex, brows.right.ey))
                    }
                }
            } else {
                g.color = boneCol; g.stroke = stroke
                g.draw(Line2D.Float(s[0], s[1], d[0], d[1]))
                val kind = if (appearance.showHands || appearance.showFeet) LimbEnds.kindOf(b.id) else LimbEnds.NONE
                if (kind == LimbEnds.HAND && appearance.showHands) {
                    val hr = LimbEnds.handRadius(appearance.handRadiusNormalized, figureScaleDim)
                    g.fill(Ellipse2D.Float(d[0] - hr, d[1] - hr, 2 * hr, 2 * hr))
                } else if (kind == LimbEnds.FOOT && appearance.showFeet) {
                    val toe = LimbEnds.toe(s[0], s[1], d[0], d[1], LimbEnds.sideOf(b.id), appearance.footLengthNormalized * figureScaleDim)
                    g.draw(Line2D.Float(d[0], d[1], toe[0], toe[1]))
                }
            }
        }
    }

    private fun fillOval(g: Graphics2D, cx: Float, cy: Float, hw: Float, hh: Float, rotDeg: Float) {
        val at = g.transform
        if (rotDeg != 0f) g.rotate(Math.toRadians(rotDeg.toDouble()), cx.toDouble(), cy.toDouble())
        g.fill(Ellipse2D.Float(cx - hw, cy - hh, 2 * hw, 2 * hh))
        g.transform = at
    }

    // ── overlays ───────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun drawOverlay(g: Graphics2D, w: Int, h: Int, l: ResolvedOverlay) {
        if (l.opacity <= 0.001f) return
        val minDim = min(w, h).toFloat()
        val at = g.transform
        if (l.trailPoints.size >= 2) {
            g.color = col(l.color, l.opacity * 0.5f); g.stroke = BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val p = Path2D.Float()
            l.trailPoints.forEachIndexed { i, pt -> if (i == 0) p.moveTo(pt.first * w, pt.second * h) else p.lineTo(pt.first * w, pt.second * h) }
            g.draw(p)
        }
        g.tr(w * l.x, h * l.y)
        if (l.rotationDeg != 0f) g.rotate(Math.toRadians(l.rotationDeg.toDouble()))
        if (l.scale != 1f) g.scale(l.scale.toDouble(), l.scale.toDouble())
        when (l.type) {
            "shape" -> drawShape(g, w, h, minDim, l)
            "text" -> drawText(g, w, h, l)
            "figure" -> drawSecondaryFigure(g, w, h, l)
        }
        g.transform = at
    }

    /** Hand copy of RigRenderer.computeOverlayShapeParts (circle, line, arrow, cross, rect); update here if that changes. */
    private fun shapePath(l: ResolvedOverlay, w: Int, h: Int, minDim: Float): List<Pair<java.awt.Shape, Boolean>> {
        val out = ArrayList<Pair<java.awt.Shape, Boolean>>()
        when (l.shape) {
            "circle" -> { val r = (l.radius ?: 0.1f) * minDim; out.add(Ellipse2D.Float(-r, -r, 2 * r, 2 * r) to true) }
            "line" -> { val hw = (l.height ?: 0.01f) * h / 2f; val hl = (l.width ?: 0.2f) * w / 2f
                out.add(BasicStroke(hw * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(Line2D.Float(-hl, 0f, hl, 0f)) to true) }
            "arrow" -> {
                val sw = (l.height ?: 0.012f) * h; val hl = (l.width ?: 0.2f) * w / 2f; val head = sw * 3f; val hh = sw * 2f
                out.add(BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(Line2D.Float(-hl, 0f, hl - head, 0f)) to true)
                val tri = Path2D.Float(); tri.moveTo(hl, 0f); tri.lineTo(hl - head, -hh); tri.lineTo(hl - head, hh); tri.closePath(); out.add(tri to true)
            }
            "cross" -> {
                val th = (l.width ?: 0.03f) * w; val total = (l.height ?: 0.2f) * h; val arm = total * 0.6f; val vh = total / 2f
                val cy = -vh + total * 0.32f
                out.add(Rectangle2D.Float(-th / 2f, -vh, th, total) to true)
                out.add(Rectangle2D.Float(-arm / 2f, cy - th / 2f, arm, th) to true)
            }
            else -> { val hw = (l.width ?: 0.3f) * w / 2f; val hh = (l.height ?: 0.15f) * h / 2f; out.add(Rectangle2D.Float(-hw, -hh, 2 * hw, 2 * hh) to true) }
        }
        return out
    }

    private fun drawShape(g: Graphics2D, w: Int, h: Int, minDim: Float, l: ResolvedOverlay) {
        val parts = shapePath(l, w, h, minDim)
        if (l.glow) {
            val gr = (l.glowRadius * minDim).coerceAtLeast(1f)
            for (k in 1..3) {
                g.color = col(l.glowColor, l.opacity * 0.18f); g.stroke = BasicStroke(gr * k * 0.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                for ((s, _) in parts) { g.draw(s); g.fill(s) }
            }
        }
        val gc = l.gradientColor
        if (gc != null) {
            val span = if (l.shape == "circle") (l.radius ?: 0.1f) * minDim else (l.height ?: 0.15f) * h / 2f
            g.paint = GradientPaint(0f, -span, col(l.color, l.opacity), 0f, span, col(gc, l.opacity))
        } else g.color = col(l.color, l.opacity)
        for ((s, _) in parts) g.fill(s)
    }

    private fun layout(g: Graphics2D, text: String, fraction: Float, bold: Boolean, align: String, w: Int, h: Int, anchorX: Float): Lay {
        val maxW = TextLayoutMath.availableWidthPx(align, anchorX, w)
        var size = max(h * fraction, 8f)
        val style = if (bold) Font.BOLD else Font.PLAIN
        var font = Font(Font.SANS_SERIF, style, 12).deriveFont(size)
        var fm = g.getFontMetrics(font)
        val words = KineticText.wordRanges(text)
        var guard = 0
        while (guard++ < 40 && size > 6f) {
            val widest = (0 until words.size / 2).maxOfOrNull { fm.stringWidth(text.substring(words[2 * it], words[2 * it + 1])) } ?: 0
            if (widest <= maxW) break
            size *= 0.92f; font = font.deriveFont(size); fm = g.getFontMetrics(font)
        }
        val lines = ArrayList<IntArray>()
        var ps = 0
        while (ps <= text.length) {
            var pe = text.indexOf('\n', ps); if (pe < 0) pe = text.length
            val para = text.substring(ps, pe)
            val wr = KineticText.wordRanges(para)
            if (wr.isEmpty()) lines.add(intArrayOf(ps, ps))
            else {
                var ls = wr[0]; var le = wr[1]
                for (k in 1 until wr.size / 2) {
                    val ne = wr[2 * k + 1]
                    if (fm.stringWidth(para.substring(ls, ne)) <= maxW) le = ne
                    else { lines.add(intArrayOf(ps + ls, ps + le)); ls = wr[2 * k]; le = ne }
                }
                lines.add(intArrayOf(ps + ls, ps + le))
            }
            ps = pe + 1
        }
        return Lay(font, fm, lines, text, align)
    }

    private fun drawText(g: Graphics2D, w: Int, h: Int, l: ResolvedOverlay) {
        val text = l.text
        if (text.isNullOrBlank()) return
        val lay = layout(g, text, l.fontSize, l.bold, l.align, w, h, l.x)
        g.font = lay.font
        val units = l.textUnits
        val gc = l.gradientColor
        fun paintFor(a: Float, cy: Float) {
            if (gc != null) g.paint = GradientPaint(0f, -lay.totalH / 2f - cy, col(l.color, a), 0f, lay.totalH / 2f - cy, col(gc, a)) else g.color = col(l.color, a)
        }
        fun glowString(s: String, x: Float, y: Float, a: Float) {
            if (!l.glow) return
            val r = (l.glowRadius * h).coerceAtLeast(1f)
            g.color = col(l.glowColor, a * 0.12f)
            for (k in 0 until 8) { val ang = k * Math.PI / 4; g.drawString(s, x + (r * cos(ang)).toFloat(), y + (r * sin(ang)).toFloat()) }
        }
        if (units == null) {
            for ((i, ln) in lay.lines.withIndex()) {
                val s = text.substring(ln[0], ln[1]); if (s.isEmpty()) continue
                val x = lay.lineLeft(ln); val y = lay.lineTop(i) + lay.ascent
                glowString(s, x, y, l.opacity); paintFor(l.opacity, 0f); g.drawString(s, x, y)
            }
            return
        }
        for (u in units) {
            val a = (l.opacity * u.opacity).coerceIn(0f, 1f)
            if (a <= 0.001f || u.start < 0 || u.end > text.length || u.end <= u.start) continue
            val idx = lay.lines.indexOfFirst { u.start >= it[0] && u.start < max(it[1], it[0] + 1) }
            if (idx < 0) continue
            val ln = lay.lines[idx]
            val wUnit = lay.fm.stringWidth(text.substring(u.start, u.end)).toFloat()
            val x0 = lay.lineLeft(ln) + lay.fm.stringWidth(text.substring(ln[0], u.start))
            val cx = x0 + wUnit / 2f; val cy = lay.lineTop(idx) + lay.lh / 2f
            val at = g.transform
            g.tr(cx + u.offsetX * w, cy + u.offsetY * h)
            if (u.scale != 1f) g.scale(u.scale.toDouble(), u.scale.toDouble())
            val s = text.substring(u.start, u.end); val bx = -wUnit / 2f; val by = lay.ascent - lay.lh / 2f
            glowString(s, bx, by, a); paintFor(a, cy); g.drawString(s, bx, by)
            g.transform = at
        }
    }

    private fun drawSecondaryFigure(g: Graphics2D, w: Int, h: Int, l: ResolvedOverlay) {
        val angles = l.figurePoseAngles ?: return
        val figureScaleDim = if (w < h) w.toFloat() else h * (9f / 16f)
        val fs = figureScaleDim * 0.3f
        val ms = Array(n) { AffineTransform() }
        val c = col(l.color, l.opacity)
        g.color = c; g.stroke = BasicStroke(0.06f * fs, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        var hx = 0f; var hy = 0f; var hr = 0f
        for (i in 0 until n) {
            val b = bones[i]; val m = ms[i]; val pid = b.parentId
            if (pid == null) m.rotate(Math.toRadians(angles[i].toDouble()))
            else { val p = StickFigureRig.BONE_INDEX[pid] ?: continue; m.setTransform(ms[p]); m.translate((bones[p].normalizedLength * fs).toDouble(), 0.0); m.rotate(Math.toRadians(angles[i].toDouble())) }
            val len = b.normalizedLength * fs * (if (b.isHeadBone) appearance.neckLengthMultiplier else 1f)
            val s = mapPoint(m, 0f, 0f); val d = mapPoint(m, len, 0f)
            if (b.isHeadBone) { hx = d[0]; hy = d[1]; hr = b.headNormalizedRadius * fs; g.fill(Ellipse2D.Float(hx - hr, hy - hr, 2 * hr, 2 * hr)) }
            else g.draw(Line2D.Float(s[0], s[1], d[0], d[1]))
        }
        if (hr > 0f) {
            val f = FaceGeometry.secondary(hr, l.figureExpression)
            g.color = appearance.eyeColor.let { col(it, l.opacity) }
            g.fill(Ellipse2D.Float(hx - f.eyeOffsetX - f.eyeRx, hy + f.eyeOffsetY - f.eyeRy, 2 * f.eyeRx, 2 * f.eyeRy))
            g.fill(Ellipse2D.Float(hx + f.eyeOffsetX - f.eyeRx, hy + f.eyeOffsetY - f.eyeRy, 2 * f.eyeRx, 2 * f.eyeRy))
            g.stroke = BasicStroke(max(1f, hr * 0.08f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val my = hy + f.mouthDy
            if (f.mouthCurved) { val q = Path2D.Float(); q.moveTo(hx - f.mouthHalfW, my + f.curveEndDy); q.quadTo(hx, my + f.curveCtrlDy, hx + f.mouthHalfW, my + f.curveEndDy); g.draw(q) }
            else g.draw(Line2D.Float(hx - f.mouthHalfW, my, hx + f.mouthHalfW, my))
        }
    }

    private fun drawCaption(g: Graphics2D, w: Int, h: Int, text: String) {
        val size = max(h * appearance.captionTextSizeFraction, 8f)
        val font = Font(Font.SANS_SERIF, Font.PLAIN, 12).deriveFont(size)
        val fm = g.getFontMetrics(font)
        val maxW = (w * appearance.captionMaxWidthFraction).toInt()
        val lines = ArrayList<String>()
        var cur = ""
        for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val tryLine = if (cur.isEmpty()) word else "$cur $word"
            if (fm.stringWidth(tryLine) <= maxW || cur.isEmpty()) cur = tryLine else { lines.add(cur); cur = word }
        }
        if (cur.isNotEmpty()) lines.add(cur)
        val pad = w * appearance.captionPaddingFraction
        val bw = (lines.maxOfOrNull { fm.stringWidth(it) } ?: 0) + 2 * pad
        val bh = lines.size * fm.height + 2 * pad
        val bx = (w - bw) / 2f; val by = h * (1f - appearance.captionBottomMarginFraction) - bh
        g.color = col(appearance.captionBgColor); g.fill(Rectangle2D.Float(bx, by, bw, bh))
        g.font = font; g.color = col(appearance.captionTextColor)
        for ((i, s) in lines.withIndex()) g.drawString(s, (w - fm.stringWidth(s)) / 2f, by + pad + i * fm.height + fm.ascent)
    }
}

/** A 16-bit PCM WAV (any channel count) mixed down to mono floats, and its sample rate. */
private fun readWavMono(f: File): Pair<FloatArray, Int> {
    val ais = javax.sound.sampled.AudioSystem.getAudioInputStream(f)
    val fmt = ais.format
    require(fmt.sampleSizeInBits == 16 && fmt.encoding == javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED) { "only 16-bit signed PCM WAV is read (${fmt})" }
    val bytes = ais.readAllBytes()
    val ch = fmt.channels
    val frames = bytes.size / (2 * ch)
    val out = FloatArray(frames)
    val bb = java.nio.ByteBuffer.wrap(bytes).order(if (fmt.isBigEndian) java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until frames) { var sum = 0f; for (c in 0 until ch) sum += bb.short; out[i] = sum / ch / 32768f }
    return out to fmt.sampleRate.toInt()
}

/** WP3.7: the loudness bands of a WAV, as the engine would read them (the real BandAnalyzer, smoothing and sampling), placed at [start] seconds of the script. */
private fun bandTrackOf(path: String): com.example.engine.BandTrack {
    val (x, sr) = readWavMono(File(path))
    return com.example.engine.BandTrack(com.example.engine.BandAnalyzer.analyze(x, sr))
}

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val o = parseArgs(args)
    val root = File(System.getProperty("repo.root") ?: ".")
    val given = File(o.script ?: "docs/samples/v2_showcase.json")
    val scriptFile = if (given.isAbsolute || given.exists()) given else File(root, given.path)
    val script: AnimScript = LocalJson.decodeScript(scriptFile.readText(Charsets.UTF_8))

    val keyframes = EngineHarness.compile(script)
    val total = EngineHarness.totalSec(keyframes, o.audioSec)
    val envelope = when (o.env) { "silence" -> TestEnvelopes.silence(total); "noisy" -> TestEnvelopes.noisy(total); else -> TestEnvelopes.speechLike(total) }
    val appearance = AppearanceSettings(actingIntensity = o.acting, showHands = o.hands, showFeet = o.feet)
    val aspect = if (o.tileW > o.tileH) 16f / 9f else 9f / 16f
    val engine = EngineHarness.create(script, envelope, AmplitudeSettings(), keyframes).also {
        it.actingContext = ActingContext.create(
            o.acting, "contact", envelope, EngineHarness.ENV_FPS,
            mouthShapes = IntArray(envelope.size) { i -> EngineHarness.mouthFor(envelope[i]) },
            stage = ActingStage.of(aspect, appearance.rootAnchorX, appearance.rootAnchorY, appearance.characterScale)
        )
    }
    // WP3.7: audio-reactive overlays need loudness. --wav is the narration, --music-wav the music (it loops); --wav-start shifts both.
    if (o.wav != null || o.musicWav != null) {
        val narration = o.wav?.let { bandTrackOf(it) }
        val music = o.musicWav?.let { bandTrackOf(it) }
        val inner = com.example.engine.BandSources(narration, music, true)
        val start = o.wavStart.toDouble()
        engine.audioBands = object : com.example.engine.AudioReactSource {
            override fun level(source: Int, band: Int, preset: Int, timeSec: Double): Float =
                if (timeSec < start) 0f else inner.level(source, band, preset, timeSec - start)
        }
    }
    engine.loadCameraReact(script.cameraReact) // WP3.7: camera windows read the same audio
    val times = o.times ?: List(o.n) { (it + 0.5f) * total / o.n }

    val gap = 6; val header = 22
    val cols = min(o.cols, times.size).coerceAtLeast(1)
    val rows = (times.size + cols - 1) / cols
    val sheet = BufferedImage(gap + cols * (o.tileW + gap), header + gap + rows * (o.tileH + gap), BufferedImage.TYPE_INT_RGB)
    val sg = sheet.createGraphics()
    sg.color = Color(0x20, 0x20, 0x20); sg.fillRect(0, 0, sheet.width, sheet.height)
    sg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    sg.color = Color.WHITE; sg.font = Font(Font.SANS_SERIF, Font.PLAIN, 13)
    sg.drawString("${scriptFile.name}  acting=${o.acting}  env=${o.env}${if (o.wav != null) "  wav=" + File(o.wav!!).name + "@" + o.wavStart else ""}${if (o.musicWav != null) "  music=" + File(o.musicWav!!).name else ""}  total=${"%.1f".format(total)}s  ${times.size} tiles", gap, 16)

    val drawer = FrameDrawer(appearance)
    val dumped = StringBuilder()
    for ((idx, t) in times.withIndex()) {
        val tile = BufferedImage(o.tileW, o.tileH, BufferedImage.TYPE_INT_ARGB)
        val g = tile.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.clip = Rectangle2D.Float(0f, 0f, o.tileW.toFloat(), o.tileH.toFloat())
        EngineHarness.seekFrame(engine, envelope, t)
        drawer.draw(g, engine, o.tileW, o.tileH, t)
        if (o.dump != null) dumped.append(drawer.dump(engine, o.tileW, o.tileH, t))
        // label: time, expression-free facts only (what the engine says is on screen)
        g.clip = null
        val ids = engine.currentOverlays.filter { it.opacity > 0.001f }.map { it.id }
        val extra = buildList {
            if (engine.currentSceneShape != SceneShape.NONE) add("scene:${engine.currentSceneShape}")
            if (engine.currentSceneAtmosphere != SceneAtmosphere.NONE) add("atm:${engine.currentSceneAtmosphere}")
            if (engine.currentCameraZoom != 1f) add("zoom ${"%.2f".format(engine.currentCameraZoom)}")
        }
        val lines = listOf("t=${"%.2f".format(t)}") + listOfNotNull(ids.take(3).joinToString(",").takeIf { it.isNotEmpty() }, extra.joinToString(" ").takeIf { it.isNotEmpty() })
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
        val fm = g.fontMetrics
        val bw = (lines.maxOf { fm.stringWidth(it) } + 8).coerceAtMost(o.tileW)
        g.color = Color(0, 0, 0, 150); g.fillRect(0, 0, bw, lines.size * fm.height + 4)
        g.color = Color.WHITE
        for ((i, s) in lines.withIndex()) g.drawString(s, 4, 2 + fm.ascent + i * fm.height)
        g.dispose()
        val cx = gap + (idx % cols) * (o.tileW + gap); val cy = header + gap + (idx / cols) * (o.tileH + gap)
        sg.drawImage(tile, cx, cy, null)
    }
    sg.dispose()
    o.dump?.let { File(it).absoluteFile.apply { parentFile?.mkdirs() }.writeText(dumped.toString()) }
    val outFile = File(o.out)
    outFile.absoluteFile.parentFile?.mkdirs()
    ImageIO.write(sheet, "png", outFile)
    println("wrote ${outFile.path} (${sheet.width}x${sheet.height}, ${times.size} tiles): " + times.joinToString(" ") { "%.2f".format(it) })
}

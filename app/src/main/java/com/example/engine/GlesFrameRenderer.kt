package com.example.engine

import com.example.engine.draw.PathDrawing
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import com.example.data.ReferenceOverlay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * GLES export rewrite (see V2_DECISIONS.md).
 *
 * Owns one EGL context/surface pair bound to a [Surface] (in practice, a
 * [android.media.MediaCodec] Surface-input encoder's input surface) and a
 * single dedicated thread that context stays current on for its entire life.
 *
 * THREAD MODEL (unchanged from Phase 1 — the EGL thread-affinity risk still
 * applies equally here): an EGL context is current on exactly one thread.
 * [VideoExporter.export] runs inside `withContext(Dispatchers.Default)` — a
 * SHARED pool where a coroutine can legally resume on a different thread
 * after any suspension point. Every EGL/GLES call in this class is funnelled
 * through [dispatcher] — a single-thread executor, one per instance —
 * following the Grafika CodecInputSurface/TextureMovieEncoder pattern.
 *
 * COORDINATE SYSTEM: OpenGL clip space is [-1,+1] both axes, Y-up. Canvas
 * pixel coordinates are Y-down, origin top-left. Every position in
 * [GlesFigureFrame] is in Canvas pixels; [toClipX]/[toClipY] convert them.
 *
 * PHASE 2 SCOPE: background clear, round-capped bone lines, filled circles
 * (head, joints) — via signed-distance-field shaders, anti-aliased to a
 * constant ~1 SCREEN pixel regardless of a segment's/circle's own size (see
 * [drawRoundCappedLine]/[drawCircle] doc comments — an earlier draft used a
 * fixed epsilon in normalised space instead, which scaled the AA band with
 * segment length and would have looked inconsistent across e.g. the torso
 * vs. a finger-scale joint; caught and fixed on review, not on a device).
 * PHASE 3 (V2_DECISIONS.md) added mouth/eyes/eyebrows: ovals via a
 * gradient-corrected ellipse SDF (see [drawOval]/[OVAL_FRAG] doc comments —
 * this needed real per-fragment correction, not just the circle shader's
 * technique, because the mouth/eye shapes are genuinely eccentric, not
 * near-circular), eyebrows reusing the existing line primitive.
 * PHASE 4 added background/scene shapes/atmosphere: sky/ground bands and
 * the background gradient, mountains/city/trees/clouds/stars, ground line,
 * and fog/rain/snow — via [SOLID_FRAG] (see its own doc comment for why
 * that's a plain interpolated fill, not an SDF, unlike everything above)
 * plus the existing circle/line primitives reused as-is for trees/clouds/
 * stars/snow/rain/ground-line. Text / captions / overlays remain later
 * phases.
 *
 * WP1.3: ONE EGL context can drive several output surfaces — dual-aspect
 * export has one encoder input surface per aspect. [drawFigureFrame]'s
 * `targetIndex` picks which surface a frame is drawn to and presented on
 * (`eglMakeCurrent` is switched only when the target changes). Programs and
 * textures are shared by the context; the size-dependent caches (captions,
 * overlay text, reference text, glow FBOs) are keyed by canvas size.
 */
class GlesFrameRenderer(private val outputSurfaces: List<Surface>) {

    /** The single-target form: one encoder surface. */
    constructor(outputSurface: Surface) : this(listOf(outputSurface))

    private val targetCount: Int = outputSurfaces.size.also {
        require(it > 0) { "GlesFrameRenderer needs at least one output surface" }
    }

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "GlesExportThread") }

    /** Every EGL/GLES call must go through this — see class doc comment. */
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext  = EGL14.EGL_NO_CONTEXT
    /** One window surface per output surface, same order (target 0, 1, ...); all share [eglContext]. */
    private val eglSurfaces = ArrayList<EGLSurface>()
    /** Which target's surface is current on the render thread; -1 when none. */
    private var currentTarget = -1
    private var initialized = false

    /**
     * Captured inside [init] (which runs on [dispatcher]), so any call to
     * [drawFigureFrame] can verify it's actually running on the thread that
     * holds the EGL context current — see that function's doc comment for
     * why this exists: a first draft got this wrong at the one real call
     * site, and the resulting failure (`eglSwapBuffers failed`, no further
     * detail) took real reasoning to trace back to a thread-affinity bug
     * rather than something wrong with the swap itself. This assertion
     * turns that same mistake, if it recurs, into an immediate and
     * unambiguous error instead.
     */
    private var ownerThread: Thread? = null

    private var lineCapProgram = 0
    private var circleProgram  = 0
    private var ovalProgram    = 0
    private var solidProgram   = 0
    private var blurProgram    = 0
    private var texProgram     = 0
    /** Built when a colour-adjusted picture is first drawn, so an export without one is as before. */
    private var texAdjustProgram = 0
    private var vertexBuf: FloatBuffer = allocFloatBuffer(24)

    /**
     * Text phase (V2_DECISIONS.md) — texture-quad hybrid: rasterize via
     * Android's real `Canvas`/`StaticLayout`/`TextPaint` (same engine
     * `RigRenderer.drawCaption` uses — reusing real font shaping/AA
     * instead of reimplementing text rendering in GLSL), upload as a GL
     * texture, draw as a quad. [captionBgPaint]/[captionTextPaint] are
     * DELIBERATELY separate instances from `RigRenderer`'s own fields of
     * the same name, not shared — this renderer runs on its own dedicated
     * [dispatcher] thread (see class doc comment), and `RigRenderer`'s
     * preview drawing can run concurrently on a different thread (preview
     * animating while an export runs in the background); a shared mutable
     * `Paint` written from two threads at once is a real data race, not a
     * theoretical one. Values mirror `RigRenderer`'s exactly — see
     * `ensureCaptionTexture`'s doc comment for what "mirror" has to mean
     * here for the rasterized pixels to actually match preview.
     */
    private val captionBgPaint   = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x99000000L.toInt() }
    private val captionTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.LEFT }

    /**
     * One already-rasterized-and-uploaded caption texture, plus its
     * SCREEN-space box bounds (already resolved — position depends only
     * on the wrapped text's own measured height, same as
     * `RigRenderer.drawCaption`'s `boxTop` math, so there's nothing left
     * for a caller to compute). Captions are screen-space (see
     * [GlesFigureFrame]'s own doc comment on `atmosphereCommands`), so
     * these bounds are NOT camera-transformed and never need to be.
     */
    private class CaptionTexture(val texId: Int, val boxL: Float, val boxT: Float, val boxR: Float, val boxB: Float)

    /**
     * Keyed on every input the rasterization depends on (text + the
     * canvas dimensions it was measured against — dual-aspect export
     * renders two different resolutions of the same project, so the key
     * MUST include width/height or the second aspect would silently reuse
     * the first's texture at the wrong size) — same reasoning as
     * `RigRenderer.cachedShrunkTextSize`'s own cache key. Capped like that
     * cache too, though a real script's distinct caption strings are
     * typically far fewer than distinct overlay-text layers.
     */
    private val captionTextureCache = LinkedHashMap<String, CaptionTexture>()

    /**
     * Text phase, `type == "text"` overlays — separate instance from
     * [captionTextPaint] (different style knobs — gradient/glow/bold/align
     * per layer, vs. captions' one fixed style) and, same as
     * [captionTextPaint]/[captionBgPaint], deliberately not shared with
     * `RigRenderer`'s own `gmsTextPaint` field for the identical
     * thread-safety reason documented there.
     */
    private val overlayTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    /**
     * A rasterized overlay-text bitmap's GL texture plus its LOCAL bounding
     * box (unscaled, unrotated, relative to the layer's own origin —
     * INCLUDES the glow-blur padding margin when the layer glows, so the
     * whole bitmap — not just the tight glyph bounds — maps correctly into
     * world space). [localL]/[localR] are asymmetric around 0 depending on
     * [ResolvedOverlay.align] (LEFT: `[0, width]`; RIGHT: `[-width, 0]`;
     * CENTER: `[-width/2, width/2]`) — matching exactly where
     * `Canvas.drawText`'s `Paint.Align` places text relative to the x
     * coordinate passed to it, which is always local 0 here. [localT]/
     * [localB] are always symmetric — [RigRenderer.drawGmsText]'s
     * `baselineOffset` always centers vertically regardless of alignment.
     */
    private class OverlayTextTexture(
        val texId: Int,
        /** Quad bounds in UNSCALED local units (the layer's own coordinate system, before its scale and the camera zoom). */
        val localL: Float, val localT: Float, val localR: Float, val localB: Float,
        /** The scale the bitmap was rasterized at (R2/R5, [TextRasterScale]); 1 for the old unscaled bitmap. */
        val rasterScale: Float,
        /** The bitmap's size in pixels: the quad's on-screen size when the text is shown at [rasterScale]. */
        val pixelW: Int, val pixelH: Int
    )

    /** Keyed on every rasterization input — see [CaptionTexture]'s cache doc comment for the same reasoning, extended here to cover gradient/glow/bold/align too, since all of those affect the rendered pixels. */
    private val overlayTextTextureCache = LinkedHashMap<String, OverlayTextTexture>()

    /** Kinetic text (WP3.1): the per-unit boxes of a word/char layer, keyed by every layout input and the unit count (the twin of RigRenderer's cache). */
    private val overlayUnitLayoutCache = HashMap<String, OverlayUnitLayout>()

    /**
     * Text phase, sub-phase 3 (V2_DECISIONS.md) — reference overlay's IMAGE
     * sub-case. A SINGLE slot, not a keyed cache like [captionTextureCache]/
     * [overlayTextTextureCache]: unlike text, there's only ever ONE
     * reference-overlay bitmap per project (set once by the user in the
     * editor), so there's nothing to key by — just "is this still the same
     * [Bitmap] reference as last frame, or has the user swapped it." Compared
     * by IDENTITY (`!==`), not content equality — matches how the project
     * itself treats a re-imported image as a wholly new [Bitmap] instance,
     * never mutated in place.
     */
    private var refImageTexId = 0
    private var refImageBitmapRef: Bitmap? = null

    /**
     * Reference overlay's TEXT sub-case — separate `TextPaint`/`Paint` pair
     * from [captionTextPaint]/[captionBgPaint] and [overlayTextPaint] (each
     * sub-case has its own distinct style knobs), for the same thread-safety
     * reasoning documented on [captionBgPaint].
     */
    private val refTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val refBgPaint   = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x99000000L.toInt() }

    /** One rasterized reference-overlay-text bitmap's texture, plus its LOCAL (unscaled) half-extents — always symmetric around the origin, unlike [OverlayTextTexture] (no align concept here — [RigRenderer.drawReferenceOverlay]'s TEXT case is always center-anchored). */
    private class ReferenceTextTexture(val texId: Int, val halfW: Float, val halfH: Float)
    /** Keyed on every rasterization input including the canvas size; a few entries, because a dual-aspect export alternates two sizes. */
    private val refTextTextureCache = LinkedHashMap<String, ReferenceTextTexture>()

    /**
     * Offscreen ping-pong pair for overlay-shape glow's two-pass Gaussian
     * blur — see [drawGlowShape]'s doc comment. Allocated lazily on first
     * use per canvas size (sizes aren't known at [init] time —
     * [drawFigureFrame] receives them per-call) and kept, one pair per
     * size: a dual-aspect export alternates two sizes frame by frame, and
     * reallocating two full-frame textures every frame would be far too slow.
     */
    private class GlowFbos(val fboA: Int, val texA: Int, val fboB: Int, val texB: Int)
    private val glowFbosBySize = LinkedHashMap<Long, GlowFbos>()
    /** Where a translucent drawing is put together before it is laid over the frame (L4.6): size to (framebuffer, texture). */
    private val unionFboBySize = LinkedHashMap<Long, Pair<Int, Int>>()

    private companion object {
        /** Imported pictures held as textures at once (four of the largest size). */
        const val MEDIA_TEXTURE_BYTES = 64L * 1024 * 1024
        // Matches VideoExporter's own TAG convention — separate constant
        // (not shared/imported) since these are logically distinct log
        // sources even though this file's failures are usually surfaced
        // through a VideoExporter caller. Used by init()'s GPU/driver
        // logging — error-hardening pass, V2_DECISIONS.md.
        const val TAG = "GlesFrameRenderer"

        /** Glow FBO pairs kept at once (one per canvas size in use). */
        const val MAX_GLOW_SIZES = 4

        /** R3 (WP1.4): anti-alias filled polygons with [PolygonFringe]. A switch, so it is one line to turn off if a device disagrees. */
        const val POLYGON_ANTIALIAS = true

        // Round-capped line via a signed-distance field against the segment [0,1] on u.
        // a_uv: u = position along axis normalised by segment length (0=start, 1=end,
        // extended past both ends by the cap radius); v = signed lateral offset, ALSO
        // normalised by segment length — see drawRoundCappedLine's doc comment for why
        // both must share that same normalisation for the distance math to be valid.
        const val LINE_VERT = """
            attribute vec2 a_pos;
            attribute vec2 a_uv;
            varying   vec2 v_uv;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_uv = a_uv; }
        """

        const val LINE_FRAG = """
            precision mediump float;
            uniform vec4  u_color;
            uniform float u_halfW;     // half-width in uv space (halfWidthPixels / segLenPixels)
            uniform float u_aaWidth;   // AA transition half-band, same uv-normalised units
            varying vec2  v_uv;
            void main() {
                float cu = clamp(v_uv.x, 0.0, 1.0);
                float du = v_uv.x - cu;
                float dv = v_uv.y;
                float dist = sqrt(du*du + dv*dv);
                float alpha = 1.0 - smoothstep(u_halfW - u_aaWidth, u_halfW + u_aaWidth, dist);
                gl_FragColor = vec4(u_color.rgb, u_color.a * alpha);
            }
        """

        // Circle SDF. a_uv is normalised so length(uv) == 1.0 exactly at the circle's
        // true radius, regardless of how much extra quad padding surrounds it for the
        // AA falloff to render into — see drawCircle's doc comment; a first draft
        // conflated "quad padding" with "uv scale" and rendered every circle ~2% too
        // large as a result. Caught and fixed on review, not on a device.
        const val CIRCLE_VERT = """
            attribute vec2 a_pos;
            attribute vec2 a_uv;
            varying   vec2 v_uv;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_uv = a_uv; }
        """

        const val CIRCLE_FRAG = """
            precision mediump float;
            uniform vec4  u_color;
            uniform float u_aaWidth;   // AA transition half-band, in units of the circle's own radius
            varying vec2  v_uv;
            void main() {
                float dist  = length(v_uv);
                float alpha = 1.0 - smoothstep(1.0 - u_aaWidth, 1.0 + u_aaWidth, dist);
                gl_FragColor = vec4(u_color.rgb, u_color.a * alpha);
            }
        """

        // Ellipse SDF, Phase 3 (mouth/eyes — V2_DECISIONS.md). UNLIKE the circle
        // shader above, this can't reuse a single UV-scale trick: an ellipse's
        // boundary curvature varies by angle whenever rx != ry, and the mouth's
        // CLOSED shape and a blinking eye both get genuinely eccentric (~8:1+).
        // Naively scaling UV by 1/rx,1/ry and smoothstepping length(uv) — the
        // direct ellipse analogue of the circle shader's technique — would give
        // an AA band whose SCREEN-pixel width varies around the perimeter,
        // exactly the class of bug this file's history already caught twice for
        // the line and circle shaders (see class doc comment). Instead this
        // evaluates the implicit ellipse function f(x,y)=(x/rx)²+(y/ry)²-1 and
        // divides by its gradient magnitude per-fragment — a standard
        // first-order approximation to true Euclidean distance from an implicit
        // function — so the AA band stays ~constant in screen pixels at any
        // eccentricity, not just near-circular ovals. a_local is a RAW PIXEL
        // offset from the oval's center (not length-normalised like the line/
        // circle shaders' UVs), since the gradient math needs real rx/ry in
        // pixel units to be well-defined.
        const val OVAL_VERT = """
            attribute vec2 a_pos;
            attribute vec2 a_local;
            varying   vec2 v_local;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_local = a_local; }
        """

        const val OVAL_FRAG = """
            precision mediump float;
            uniform vec4  u_color;
            uniform float u_rx;        // half-width, pixels
            uniform float u_ry;        // half-height, pixels
            uniform float u_aaHalfPx;  // desired AA half-band width, pixels (~1.0)
            varying vec2  v_local;
            void main() {
                float ux = v_local.x / u_rx;
                float uy = v_local.y / u_ry;
                float f  = ux * ux + uy * uy - 1.0;
                float gx = 2.0 * v_local.x / (u_rx * u_rx);
                float gy = 2.0 * v_local.y / (u_ry * u_ry);
                float gradLen = sqrt(gx * gx + gy * gy);
                float dist  = f / max(gradLen, 0.0001);
                float alpha = 1.0 - smoothstep(-u_aaHalfPx, u_aaHalfPx, dist);
                gl_FragColor = vec4(u_color.rgb, u_color.a * alpha);
            }
        """

        fun allocFloatBuffer(floats: Int): FloatBuffer =
            ByteBuffer.allocateDirect(floats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

        // Flat/interpolated-color fill, Phase 4 (background/scene — V2_DECISIONS.md).
        // Deliberately NOT an SDF like the three shaders above: those exist to hide
        // a shape's edge inside a ~1px AA transition because the shape's OWN edge is
        // the visible boundary a person looks at (a bone's silhouette, a joint,
        // mouth/eye). Background bands, gradients, mountains, and buildings are the
        // opposite case — large fills where a hard raster edge is not a visible
        // defect (a mountain ridge doesn't need antialiasing softness to look right
        // the way a joint circle does) — so a plain per-vertex color, linearly
        // interpolated by the GPU, is correct and cheaper. Per-vertex (not a single
        // uniform) color is what makes this one shader cover both a flat fill (same
        // color at every vertex) and the background gradient (different top/bottom
        // vertex colors) for free.
        const val SOLID_VERT = """
            attribute vec2 a_pos;
            attribute vec4 a_color;
            varying   vec4 v_color;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_color = a_color; }
        """

        const val SOLID_FRAG = """
            precision mediump float;
            varying vec4 v_color;
            void main() { gl_FragColor = v_color; }
        """

        // Separable Gaussian blur, overlay shape glow (V2_DECISIONS.md). Samples
        // [u_tex] with a fixed 9-tap normalised kernel along ONE axis at a time
        // (u_texelStep is (step,0) for the horizontal pass, (0,step) for the
        // vertical pass — see drawGlowShape) — running this shader twice, once
        // per axis, IS a full 2D Gaussian blur: a 2D Gaussian is separable into
        // the product of two 1D Gaussians, which is the whole reason two cheap
        // 1D passes are used instead of one expensive 2D one. Weights are the
        // standard normalised 9-tap set (sums to 1.0), NOT a continuously
        // variable true-sigma kernel — u_texelStep's magnitude is instead scaled
        // on the Kotlin side to approximate the requested glowRadius, same
        // "fixed-shape, scaled approximation" spirit as this file's other
        // documented approximations (see OVAL_FRAG's doc comment for the
        // precedent). CRITICAL for a correct-looking result at partial alpha:
        // [u_tex] must hold PREMULTIPLIED-alpha color — see drawGlowShape's doc
        // comment for exactly why and how that's arranged without needing to
        // touch the SDF shaders that render INTO the source texture.
        const val BLUR_VERT = """
            attribute vec2 a_pos;
            attribute vec2 a_uv;
            varying   vec2 v_uv;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_uv = a_uv; }
        """

        const val BLUR_FRAG = """
            precision mediump float;
            uniform sampler2D u_tex;
            uniform vec2 u_texelStep;
            varying vec2 v_uv;
            void main() {
                vec4 sum = vec4(0.0);
                sum += texture2D(u_tex, v_uv - 4.0 * u_texelStep) * 0.0162162162;
                sum += texture2D(u_tex, v_uv - 3.0 * u_texelStep) * 0.0540540541;
                sum += texture2D(u_tex, v_uv - 2.0 * u_texelStep) * 0.1216216216;
                sum += texture2D(u_tex, v_uv - 1.0 * u_texelStep) * 0.1945945946;
                sum += texture2D(u_tex, v_uv)                     * 0.2270270270;
                sum += texture2D(u_tex, v_uv + 1.0 * u_texelStep) * 0.1945945946;
                sum += texture2D(u_tex, v_uv + 2.0 * u_texelStep) * 0.1216216216;
                sum += texture2D(u_tex, v_uv + 3.0 * u_texelStep) * 0.0540540541;
                sum += texture2D(u_tex, v_uv + 4.0 * u_texelStep) * 0.0162162162;
                gl_FragColor = sum;
            }
        """

        // Textured quad, text phase (V2_DECISIONS.md) — samples an already-
        // rasterized RGBA texture (caption/text-overlay/reference-overlay
        // pixels, produced by Android's real Canvas/StaticLayout/TextPaint,
        // NOT reimplemented in GLSL) and draws it as-is. u_alpha is an
        // ADDITIONAL opacity multiplier on top of whatever alpha the
        // rasterized pixels already carry (captions always pass 1.0 here —
        // drawCaption has no opacity control — but overlay text layers do).
        // The rasterized bitmap is Android's default premultiplied alpha
        // (RGB already scaled by A), so this multiplies the WHOLE vec4 by
        // u_alpha uniformly, preserving that invariant, and the draw call
        // that uses this program switches the GL blend func to
        // (GL_ONE, GL_ONE_MINUS_SRC_ALPHA) for the same reason
        // drawGlowShape's own premultiplied pass does — see that function's
        // doc comment for the fuller reasoning, not repeated here.
        const val TEX_VERT = """
            attribute vec2 a_pos;
            attribute vec2 a_uv;
            varying   vec2 v_uv;
            void main() { gl_Position = vec4(a_pos, 0.0, 1.0); v_uv = a_uv; }
        """

        const val TEX_FRAG = """
            precision mediump float;
            uniform sampler2D u_tex;
            uniform float u_alpha;
            varying vec2 v_uv;
            void main() { gl_FragColor = texture2D(u_tex, v_uv) * u_alpha; }
        """

        // L4.7: the same quad with a colour matrix. The texture is premultiplied, so the offset is scaled by its
        // alpha and the result kept under it: the arithmetic of Canvas's ColorMatrix.
        const val TEX_ADJUST_FRAG = """
            precision mediump float;
            uniform sampler2D u_tex;
            uniform float u_alpha;
            uniform mat3 u_colour;
            uniform vec3 u_offset;
            varying vec2 v_uv;
            void main() {
                vec4 t = texture2D(u_tex, v_uv);
                gl_FragColor = vec4(clamp(u_colour * t.rgb + u_offset * t.a, 0.0, t.a), t.a) * u_alpha;
            }
        """
    }

    // ── EGL init / release ────────────────────────────────────────────────────

    /**
     * Performs all EGL setup on [dispatcher]. Throws on any failure, with a
     * message identifying which step failed — see the naming comment right
     * before the six `buildProgram` calls below for why shader/program
     * failures specifically say which of the six.
     *
     * What a caller does with a failure here is decided by
     * [ExportBackendPlan.onGlesFailure] (WP1.3): `AUTO` falls back to
     * Canvas with a visible message; a forced `GLES` reports the error and
     * offers "Retry with Canvas".
     */
    suspend fun init() = withContext(dispatcher) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }

        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs    = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(
            EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0
        ) { "eglChooseConfig found no matching config" }

        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0]!!, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

        for ((i, target) in outputSurfaces.withIndex()) {
            val s = EGL14.eglCreateWindowSurface(
                eglDisplay, configs[0]!!, target, intArrayOf(EGL14.EGL_NONE), 0
            )
            check(s != EGL14.EGL_NO_SURFACE) {
                "eglCreateWindowSurface failed (target $i), eglGetError=0x${Integer.toHexString(EGL14.eglGetError())}"
            }
            eglSurfaces += s
        }

        makeCurrentTarget(0)

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        // Named per program (error-hardening pass — V2_DECISIONS.md): a
        // link/compile failure's error message now says WHICH of these six
        // failed, not just "Program link failed: <GLSL log>" with no
        // indication of which shader source that log even belongs to —
        // six near-identical failure messages were indistinguishable
        // before this.
        lineCapProgram = buildProgram(LINE_VERT, LINE_FRAG, "lineCapProgram")
        circleProgram  = buildProgram(CIRCLE_VERT, CIRCLE_FRAG, "circleProgram")
        ovalProgram    = buildProgram(OVAL_VERT, OVAL_FRAG, "ovalProgram")
        solidProgram   = buildProgram(SOLID_VERT, SOLID_FRAG, "solidProgram")
        blurProgram    = buildProgram(BLUR_VERT, BLUR_FRAG, "blurProgram")
        texProgram     = buildProgram(TEX_VERT, TEX_FRAG, "texProgram")

        // Error-hardening pass (V2_DECISIONS.md) — this diagnostic's whole
        // purpose is catching device-specific GLES issues, so the
        // GPU/driver identity is worth having on record even for a
        // SUCCESSFUL init, not just logged reactively after something
        // already went wrong. Cheap (three string reads), done once.
        Log.i(TAG, "GLES init OK — renderer=${GLES20.glGetString(GLES20.GL_RENDERER)}, " +
            "vendor=${GLES20.glGetString(GLES20.GL_VENDOR)}, version=${GLES20.glGetString(GLES20.GL_VERSION)}")

        ownerThread = Thread.currentThread()   // this block runs on dispatcher — see ownerThread's doc comment
        initialized = true
    }

    /**
     * Compiles+links one program, or throws with [name] in the message on
     * either a compile or link failure — see the naming comment right
     * before [init]'s six `buildProgram` calls for why that matters now
     * that there are six near-identical shader pairs.
     * Cleans up its OWN partially-created GL objects on failure
     * ([compileShader]'s shader object; this function's own [prog] if
     * linking fails after both shaders compiled) — [release]'s eventual
     * `eglDestroyContext`/`eglTerminate` would free these anyway as part of
     * tearing down the whole context, so this isn't fixing a real leak so
     * much as not leaving orphaned objects sitting around for however long
     * a caller takes to notice [init] failed and tear the context down.
     */
    private fun buildProgram(vertSrc: String, fragSrc: String, name: String): Int {
        val vert = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc, "$name (vertex)")
        val frag = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc, "$name (fragment)")
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vert); GLES20.glAttachShader(prog, frag)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteShader(vert); GLES20.glDeleteShader(frag); GLES20.glDeleteProgram(prog)
            error("Program link failed [$name]: $log")
        }
        GLES20.glDeleteShader(vert); GLES20.glDeleteShader(frag)
        return prog
    }

    private fun compileShader(type: Int, src: String, name: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src.trimIndent())
        GLES20.glCompileShader(sh)
        val status = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(sh)
            GLES20.glDeleteShader(sh)
            error("Shader compile failed [$name]: $log")
        }
        return sh
    }

    /** Tears down EGL state on [dispatcher], then shuts the thread down. Safe even if [init] failed partway. */
    suspend fun release() {
        withContext(dispatcher) {
            if (lineCapProgram != 0) { GLES20.glDeleteProgram(lineCapProgram); lineCapProgram = 0 }
            if (circleProgram  != 0) { GLES20.glDeleteProgram(circleProgram);  circleProgram  = 0 }
            if (ovalProgram    != 0) { GLES20.glDeleteProgram(ovalProgram);    ovalProgram    = 0 }
            if (solidProgram   != 0) { GLES20.glDeleteProgram(solidProgram);   solidProgram   = 0 }
            if (blurProgram    != 0) { GLES20.glDeleteProgram(blurProgram);    blurProgram    = 0 }
            if (texProgram     != 0) { GLES20.glDeleteProgram(texProgram);     texProgram     = 0 }
            if (texAdjustProgram != 0) { GLES20.glDeleteProgram(texAdjustProgram); texAdjustProgram = 0 }
            if (captionTextureCache.isNotEmpty()) {
                GLES20.glDeleteTextures(captionTextureCache.size, captionTextureCache.values.map { it.texId }.toIntArray(), 0)
                captionTextureCache.clear()
            }
            if (overlayTextTextureCache.isNotEmpty()) {
                GLES20.glDeleteTextures(overlayTextTextureCache.size, overlayTextTextureCache.values.map { it.texId }.toIntArray(), 0)
                overlayTextTextureCache.clear()
            }
            if (refImageTexId != 0) { GLES20.glDeleteTextures(1, intArrayOf(refImageTexId), 0); refImageTexId = 0; refImageBitmapRef = null }
            if (mediaTextures.isNotEmpty()) {
                GLES20.glDeleteTextures(mediaTextures.size, mediaTextures.values.toIntArray(), 0)
                mediaTextures.clear()
                mediaGenerations.clear()
                mediaTextureBytes = 0L
            }
            if (refTextTextureCache.isNotEmpty()) {
                GLES20.glDeleteTextures(refTextTextureCache.size, refTextTextureCache.values.map { it.texId }.toIntArray(), 0)
                refTextTextureCache.clear()
            }
            for (f in glowFbosBySize.values) deleteGlowFbos(f)
            glowFbosBySize.clear()
            for (f in unionFboBySize.values) deleteUnionFbo(f)
            unionFboBySize.clear()
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                for (surface in eglSurfaces) {
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, surface)
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglSurfaces.clear()
            currentTarget = -1
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            initialized = false
            ownerThread = null
        }
        executor.shutdown()
    }

    // ── Phase 1 diagnostic (kept for the smoke-test button) ────────────────────
    /** Clears to [color] (RGB floats 0..1) and swaps. Superseded by [drawFigureFrame] for real content. */
    suspend fun drawColorFrame(color: FloatArray, presentationTimeNs: Long) = withContext(dispatcher) {
        check(initialized) { "drawColorFrame called before init()" }
        makeCurrentTarget(0)
        GLES20.glClearColor(color[0], color[1], color[2], 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurfaces[0], presentationTimeNs)
        check(EGL14.eglSwapBuffers(eglDisplay, eglSurfaces[0])) {
            "eglSwapBuffers failed, eglGetError=0x${Integer.toHexString(EGL14.eglGetError())}"
        }
    }

    /** Makes target [targetIndex]'s window surface current (a no-op when it already is). Render thread only. */
    private fun makeCurrentTarget(targetIndex: Int) {
        if (targetIndex == currentTarget) return
        val surface = eglSurfaces[targetIndex]
        check(EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            "eglMakeCurrent failed (target $targetIndex), eglGetError=0x${Integer.toHexString(EGL14.eglGetError())}"
        }
        currentTarget = targetIndex
    }

    // ── Frame rendering (figure + background/scene/atmosphere) ─────────────────

    /**
     * Renders one [GlesFigureFrame] and presents it at [presentationTimeNs]
     * (nanoseconds). Must be called on [dispatcher] (i.e. inside
     * `withContext(dispatcher)`) — deliberately NOT a suspend fun itself, so a
     * caller driving many frames can do so inside one `withContext(dispatcher)`
     * block rather than paying a coroutine dispatch per frame.
     *
     * Replays [GlesFigureFrame.drawCommands] IN ORDER — that order encodes the
     * Canvas path's actual z-order (head drawn before later limbs can occlude
     * it), not just "all bones then all joints then head". See that class's
     * doc comment.
     *
     * The [ownerThread] check below exists because a first draft's ONE call
     * site (`VideoExporter.exportGlesSmokeTest`) got this wrong: it called
     * this directly from a `Dispatchers.Default` coroutine, not from inside
     * `withContext(dispatcher)`. Every void-returning GL call in this
     * function silently no-oped on the wrong thread; only `eglSwapBuffers`
     * has a checked return value, so that's the only place it visibly threw
     * — as a bare "eglSwapBuffers failed" with no indication the real
     * problem was upstream of the swap entirely. This check turns that same
     * mistake, if it recurs, into an immediate, specific error instead.
     */
    fun drawFigureFrame(frame: GlesFigureFrame, presentationTimeNs: Long, targetIndex: Int = 0) {
        check(initialized) { "drawFigureFrame called before init()" }
        check(Thread.currentThread() === ownerThread) {
            "drawFigureFrame called from ${Thread.currentThread().name}, but the EGL context " +
                "is current on ${ownerThread?.name} — wrap the caller in withContext(dispatcher)"
        }
        check(targetIndex in 0 until targetCount) { "drawFigureFrame: no target $targetIndex (this renderer has $targetCount)" }
        makeCurrentTarget(targetIndex)

        val w = frame.canvasW.toFloat()
        val h = frame.canvasH.toFloat()
        GLES20.glViewport(0, 0, frame.canvasW, frame.canvasH)

        val bg = argbToGlColor(frame.bgColor)
        GLES20.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Background bands / gradient — plain solid is already fully handled
        // by the glClear above (a hardware clear of the whole render target,
        // unaffected by any camera concept, so it needs no change here even
        // now that camera exists), so this only draws SOMETHING EXTRA on top
        // for the two other cases, mirroring RigRenderer.draw's own
        // priority order (sky/ground bands > gradient > solid) exactly.
        //
        // Camera phase (V2_DECISIONS.md): oversized (3x canvas, centred) AND
        // camera-transformed, same as RigRenderer.draw's own
        // `-canvasW..2*canvasW` safety rect — this is the one piece of
        // background geometry GlesFigureFrame doesn't pre-resolve; see its
        // cameraZoom/offsetX/offsetY doc comment for why.
        val camera = RigRenderer.CameraTransform(frame.cameraZoom, frame.cameraOffsetX, frame.cameraOffsetY)
        val bgL = camera.tx(-w);      val bgR = camera.tx(2f * w)
        val bgT = camera.ty(-h);      val bgB = camera.ty(2f * h)
        if (frame.overrideBackgroundStyle == "gradient") {
            val top0 = camera.ty(0f)
            val bot0 = camera.ty(h)
            drawSolidRect(bgL, bgT, bgR, top0, frame.bgColor, w, h)
            drawSolidGradientRect(bgL, top0, bgR, bot0, frame.bgColor, frame.backgroundGradientColor, w, h)
            drawSolidRect(bgL, bot0, bgR, bgB, frame.backgroundGradientColor, w, h)
        } else if (frame.skyColor != null || frame.groundColor != null) {
            val sky    = frame.skyColor ?: frame.bgColor
            val ground = frame.groundColor ?: frame.bgColor
            val hz     = camera.ty(frame.canvasH * frame.horizonYFraction)
            drawSolidRect(bgL, bgT, bgR, hz, sky, w, h)
            drawSolidRect(bgL, hz, bgR, bgB, ground, w, h)
        } else if (frame.backgroundStyle == "gradient") {
            // drawSolidGradientRect interpolates linearly across WHATEVER
            // bounds it's given — stretching it straight across the
            // oversized bgT..bgB span would wash the actual gradient out
            // to near-flat within the visible frame (only a sliver of that
            // huge span is ever on-screen). Canvas avoids this because its
            // LinearGradient is defined over the fixed 0..canvasH range
            // with Shader.TileMode.CLAMP extending the endpoint colors flat
            // beyond it — replicated here with an explicit 3-rect
            // decomposition: solid/gradient/solid, split at the
            // camera-transformed original top (y=0) and bottom (y=canvasH).
            val top0 = camera.ty(0f)
            val bot0 = camera.ty(h)
            drawSolidRect(bgL, bgT, bgR, top0, frame.bgColor, w, h)
            drawSolidGradientRect(bgL, top0, bgR, bot0, frame.bgColor, frame.backgroundGradientColor, w, h)
            drawSolidRect(bgL, bot0, bgR, bgB, frame.backgroundGradientColor, w, h)
        }

        // Scene shapes + stars — world-space, before the figure. See
        // GlesFigureFrame.SceneDrawCommand's doc comment for why this is a
        // separate list from drawCommands rather than folded into it.
        for (cmd in frame.sceneCommands) {
            when (cmd) {
                is GlesFigureFrame.SceneDrawCommand.Triangles -> {
                    val colors = IntArray(cmd.points.size / 2) { cmd.color }
                    drawSolidTriangles(cmd.points, colors, w, h)
                    if (POLYGON_ANTIALIAS) drawPolygonFringe(PolygonFringe.forTriangles(cmd.points, colors), w, h)
                }
                is GlesFigureFrame.SceneDrawCommand.Rect -> {
                    drawSolidRect(cmd.l, cmd.t, cmd.r, cmd.b, cmd.color, w, h)
                }
                is GlesFigureFrame.SceneDrawCommand.Circle -> {
                    val c = argbToGlColor(cmd.color)
                    drawCircle(cmd.cx, cmd.cy, cmd.radius, w, h, c[0], c[1], c[2], c[3])
                }
            }
        }

        if (frame.showGroundLine) {
            // Camera-transformed Y, oversized X span (bgL/bgR from above) —
            // same reasoning as RigRenderer.draw's own
            // `canvas.drawLine(-canvasW, groundY, canvasW*2, groundY, ...)`.
            val groundY = camera.ty(frame.canvasH * frame.groundLineYFraction)
            val c = argbToGlColor(frame.groundLineColor)
            drawRoundCappedLine(bgL, groundY, bgR, groundY, 1f, w, h, c[0], c[1], c[2], c[3])
        }

        // Reference overlay (text phase, sub-phase 3 — V2_DECISIONS.md),
        // behind case — matches RigRenderer.draw's own call site exactly:
        // always drawn BEFORE the behindOverlays loop, not interleaved
        // within it (see GlesFigureFrame.ReferenceOverlayDraw doc comment).
        frame.referenceOverlayDraw?.let { ref ->
            if (!ref.inFrontOfFigure) drawReferenceOverlayDraw(ref, frame.canvasW, frame.canvasH, w, h)
        }

        // Behind-the-figure overlays — see GlesFigureFrame.OverlayDraw doc
        // comment for why this is one ordered loop over a mixed
        // shape/text list, not two separate ones. Shape glow (if any)
        // drawn first via the offscreen blur passes, THEN the crisp shape
        // on top of it — matching RigRenderer.drawGmsShape's own
        // glow-then-crisp order exactly.
        for (overlay in frame.behindOverlays) {
            drawOverlayItem(overlay, frame.canvasW, frame.canvasH, w, h)
        }

        if (frame.figureAlpha > 0.001f) {
            for (cmd in frame.drawCommands) {
                when (cmd) {
                    is GlesFigureFrame.DrawCommand.BoneLine -> {
                        val c = argbToGlColor(cmd.color)
                        drawRoundCappedLine(
                            cmd.sx, cmd.sy, cmd.ex, cmd.ey, cmd.halfWidth, w, h,
                            c[0], c[1], c[2], c[3] * frame.figureAlpha
                        )
                    }
                    is GlesFigureFrame.DrawCommand.Joint -> {
                        val c = argbToGlColor(cmd.color)
                        drawCircle(cmd.cx, cmd.cy, cmd.radius, w, h, c[0], c[1], c[2], c[3] * frame.figureAlpha)
                    }
                    is GlesFigureFrame.DrawCommand.Head -> {
                        val c = argbToGlColor(cmd.color)
                        drawCircle(cmd.cx, cmd.cy, cmd.radius, w, h, c[0], c[1], c[2], c[3] * frame.figureAlpha)
                    }
                    is GlesFigureFrame.DrawCommand.Oval -> {
                        val c = argbToGlColor(cmd.color)
                        drawOval(
                            cmd.cx, cmd.cy, cmd.halfWidth, cmd.halfHeight, w, h,
                            c[0], c[1], c[2], c[3] * frame.figureAlpha, cmd.rotationDeg
                        )
                    }
                    is GlesFigureFrame.DrawCommand.Eyebrow -> {
                        // Geometrically identical to BoneLine — see that
                        // DrawCommand's doc comment for why it's still a
                        // distinct type. Reuses drawRoundCappedLine rather
                        // than a separate primitive.
                        val c = argbToGlColor(cmd.color)
                        drawRoundCappedLine(
                            cmd.sx, cmd.sy, cmd.ex, cmd.ey, cmd.halfWidth, w, h,
                            c[0], c[1], c[2], c[3] * frame.figureAlpha
                        )
                    }
                }
            }
        }

        // Reference overlay, front case — same reasoning as the behind
        // case above, mirroring RigRenderer.draw's second call site.
        frame.referenceOverlayDraw?.let { ref ->
            if (ref.inFrontOfFigure) drawReferenceOverlayDraw(ref, frame.canvasW, frame.canvasH, w, h)
        }

        // Front-of-figure overlays — same ordered dispatch as behindOverlays.
        for (overlay in frame.frontOverlays) {
            drawOverlayItem(overlay, frame.canvasW, frame.canvasH, w, h)
        }

        // Atmosphere (fog/rain/snow) — screen-space, drawn AFTER the figure
        // (still before the swap below), matching RigRenderer.drawAtmosphere's
        // own "after canvas.restore()" placement. Stars are NOT here — they're
        // world-space and already emitted into sceneCommands above, matching
        // Canvas's own before-figure placement for stars specifically.
        for (cmd in frame.atmosphereCommands) {
            when (cmd) {
                is GlesFigureFrame.AtmosphereDrawCommand.FullscreenTint -> {
                    drawSolidRect(0f, 0f, w, h, cmd.color, w, h)
                }
                is GlesFigureFrame.AtmosphereDrawCommand.Line -> {
                    val c = argbToGlColor(cmd.color)
                    drawRoundCappedLine(cmd.x1, cmd.y1, cmd.x2, cmd.y2, cmd.halfWidth, w, h, c[0], c[1], c[2], c[3])
                }
                is GlesFigureFrame.AtmosphereDrawCommand.Circle -> {
                    val c = argbToGlColor(cmd.color)
                    drawCircle(cmd.cx, cmd.cy, cmd.radius, w, h, c[0], c[1], c[2], c[3])
                }
            }
        }

        // Screen-space overlays (V2 Step 3 — screenSpace: true) — drawn after
        // atmosphere, before captions, unaffected by camera zoom/pan/shake.
        for (overlay in frame.screenOverlays) {
            drawOverlayItem(overlay, frame.canvasW, frame.canvasH, w, h)
        }

        // Caption — text phase (V2_DECISIONS.md). Screen-space, drawn LAST
        // (after atmosphere), matching RigRenderer.drawCaption's own
        // "after canvas.restore()" placement — burned-in subtitles the
        // camera can't pan away from, on top of everything else.
        val caption = frame.captionText
        if (!caption.isNullOrBlank()) {
            val tex = ensureCaptionTexture(caption, frame)
            drawTexturedQuad(
                tex.texId,
                tex.boxL, tex.boxT,   tex.boxR, tex.boxT,
                tex.boxR, tex.boxB,   tex.boxL, tex.boxB,
                1f, w, h
            )
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurfaces[targetIndex], presentationTimeNs)
        check(EGL14.eglSwapBuffers(eglDisplay, eglSurfaces[targetIndex])) {
            "eglSwapBuffers failed (target $targetIndex), eglGetError=0x${Integer.toHexString(EGL14.eglGetError())}"
        }
    }

    // ── Drawing primitives ────────────────────────────────────────────────────

    /**
     * Draws one round-capped line segment from ([sx],[sy]) to ([ex],[ey]) in
     * canvas pixel space.
     *
     * TECHNIQUE: a quad extended by [halfW] past each endpoint (covering the
     * round caps), with an SDF in the fragment shader. Both the "u" (along-axis)
     * and "v" (lateral) UV coordinates are normalised by the SAME factor
     * (segment length) — that's what makes `sqrt(du*du+dv*dv)` in the shader a
     * valid Euclidean distance measure comparable against `u_halfW`
     * (`halfW/len`): a point's true pixel distance from the segment equals its
     * UV-space distance times `len`, so comparing the UV-space distance against
     * `halfW/len` is exactly equivalent to comparing the true pixel distance
     * against `halfW`. Mixing a differently-normalised u and v would silently
     * break this.
     *
     * AA band: [1/len, clamped] so the transition is always ~1 SCREEN pixel
     * wide regardless of the segment's own length, rather than a fixed
     * fraction of it (see class doc comment for why that matters — a torso
     * and a small joint gap would otherwise get very different-looking edges).
     */
    private fun drawRoundCappedLine(
        sx: Float, sy: Float, ex: Float, ey: Float,
        halfW: Float,
        canvasW: Float, canvasH: Float,
        red: Float, green: Float, blue: Float, alpha: Float
    ) {
        val dx = ex - sx; val dy = ey - sy
        val len = kotlin.math.sqrt(dx * dx + dy * dy)
        if (len < 0.5f || halfW < 0.1f) return   // degenerate — skip rather than NaN/zero-divide

        val ux = dx / len; val uy = dy / len
        val nx = -uy;      val ny =  ux
        val halfWN = halfW / len
        // Clamp so the AA band can never exceed 90% of the shape's own half-width —
        // otherwise a very short/thin segment's centre could end up inside its own
        // transition band and render partially transparent instead of solid.
        val aaWidthN = (1f / len).coerceAtMost(halfWN * 0.9f)

        val q0x = sx - ux * halfW - nx * halfW; val q0y = sy - uy * halfW - ny * halfW
        val q1x = ex + ux * halfW - nx * halfW; val q1y = ey + uy * halfW - ny * halfW
        val q2x = sx - ux * halfW + nx * halfW; val q2y = sy - uy * halfW + ny * halfW
        val q3x = ex + ux * halfW + nx * halfW; val q3y = ey + uy * halfW + ny * halfW

        val data = floatArrayOf(
            toClipX(q0x, canvasW), toClipY(q0y, canvasH), -halfWN,     -halfWN,
            toClipX(q1x, canvasW), toClipY(q1y, canvasH),  1f+halfWN,  -halfWN,
            toClipX(q2x, canvasW), toClipY(q2y, canvasH), -halfWN,      halfWN,
            toClipX(q1x, canvasW), toClipY(q1y, canvasH),  1f+halfWN,  -halfWN,
            toClipX(q3x, canvasW), toClipY(q3y, canvasH),  1f+halfWN,   halfWN,
            toClipX(q2x, canvasW), toClipY(q2y, canvasH), -halfWN,      halfWN
        )

        GLES20.glUseProgram(lineCapProgram)
        val aPos   = GLES20.glGetAttribLocation(lineCapProgram, "a_pos")
        val aUv    = GLES20.glGetAttribLocation(lineCapProgram, "a_uv")
        val uColor = GLES20.glGetUniformLocation(lineCapProgram, "u_color")
        val uHalfW = GLES20.glGetUniformLocation(lineCapProgram, "u_halfW")
        val uAaW   = GLES20.glGetUniformLocation(lineCapProgram, "u_aaWidth")
        GLES20.glUniform4f(uColor, red, green, blue, alpha)
        GLES20.glUniform1f(uHalfW, halfWN)
        GLES20.glUniform1f(uAaW, aaWidthN)

        drawQuad(data, aPos, aUv)
    }

    /**
     * Draws a filled circle via a quad + circle SDF. [pad] extends the quad
     * beyond the true radius [r] so the AA falloff has room to render without
     * being clipped by the quad's own edge — the UV coordinates are scaled by
     * `pad/r` (not left at the quad's own ±1 extent) specifically so
     * `length(uv) == 1.0` still means "exactly at radius r" regardless of how
     * much padding was added. See class doc comment for the bug this fixes.
     */
    private fun drawCircle(
        cx: Float, cy: Float, r: Float,
        canvasW: Float, canvasH: Float,
        red: Float, green: Float, blue: Float, alpha: Float
    ) {
        if (r < 0.5f) return

        val aaWidthN = (1f / r).coerceAtMost(0.5f)
        val uvExtent = 1f + aaWidthN * 2f   // quad reaches slightly past the AA band, in radius-normalised units
        val pad = r * uvExtent

        GLES20.glUseProgram(circleProgram)
        val aPos   = GLES20.glGetAttribLocation(circleProgram, "a_pos")
        val aUv    = GLES20.glGetAttribLocation(circleProgram, "a_uv")
        val uColor = GLES20.glGetUniformLocation(circleProgram, "u_color")
        val uAaW   = GLES20.glGetUniformLocation(circleProgram, "u_aaWidth")
        GLES20.glUniform4f(uColor, red, green, blue, alpha)
        GLES20.glUniform1f(uAaW, aaWidthN)

        val l = cx - pad; val r2 = cx + pad
        val t = cy - pad; val b2 = cy + pad

        val data = floatArrayOf(
            toClipX(l,  canvasW), toClipY(t,  canvasH), -uvExtent, -uvExtent,
            toClipX(r2, canvasW), toClipY(t,  canvasH),  uvExtent, -uvExtent,
            toClipX(l,  canvasW), toClipY(b2, canvasH), -uvExtent,  uvExtent,
            toClipX(r2, canvasW), toClipY(t,  canvasH),  uvExtent, -uvExtent,
            toClipX(r2, canvasW), toClipY(b2, canvasH),  uvExtent,  uvExtent,
            toClipX(l,  canvasW), toClipY(b2, canvasH), -uvExtent,  uvExtent
        )

        drawQuad(data, aPos, aUv)
    }

    /**
     * Draws a filled oval via a quad + gradient-corrected ellipse SDF — see
     * [OVAL_FRAG]'s doc comment for why this needs its own per-fragment
     * gradient correction rather than [drawCircle]'s single-uniform-scalar
     * approach: an ellipse's AA band width isn't constant around its
     * perimeter under a naive UV-scale technique once [rx] and [ry] differ
     * meaningfully, and the mouth/eye shapes this is built for do differ
     * meaningfully (a closed mouth and a blinking eye are both ~8:1+
     * eccentric). [marginPx] is a small constant, not proportional to
     * [rx]/[ry] like [drawCircle]'s `pad` — this shader computes true pixel
     * distance directly, so it doesn't need shape-size-proportional quad
     * slack the way the UV-normalised circle shader does.
     */
    private fun drawOval(
        cx: Float, cy: Float, rx: Float, ry: Float,
        canvasW: Float, canvasH: Float,
        red: Float, green: Float, blue: Float, alpha: Float,
        rotationDeg: Float = 0f
    ) {
        if (rx < 0.5f || ry < 0.5f) return

        val aaHalfPx = 1f
        val marginPx = aaHalfPx * 3f   // quad slack for the AA band to render into, unclipped
        val padX = rx + marginPx
        val padY = ry + marginPx

        GLES20.glUseProgram(ovalProgram)
        val aPos    = GLES20.glGetAttribLocation(ovalProgram, "a_pos")
        val aLocal  = GLES20.glGetAttribLocation(ovalProgram, "a_local")
        val uColor  = GLES20.glGetUniformLocation(ovalProgram, "u_color")
        val uRx     = GLES20.glGetUniformLocation(ovalProgram, "u_rx")
        val uRy     = GLES20.glGetUniformLocation(ovalProgram, "u_ry")
        val uAaHalf = GLES20.glGetUniformLocation(ovalProgram, "u_aaHalfPx")
        GLES20.glUniform4f(uColor, red, green, blue, alpha)
        GLES20.glUniform1f(uRx, rx)
        GLES20.glUniform1f(uRy, ry)
        GLES20.glUniform1f(uAaHalf, aaHalfPx)

        // a_local (the SDF test's input, in OVAL_FRAG) stays in the oval's
        // own unrotated local frame — (-padX,-padY)..(padX,padY) — same as
        // always, so the ellipse test itself needs no changes. Only the
        // actual SCREEN position of each corner is rotated around (cx,cy),
        // same sense as android.graphics.Canvas.rotate (positive degrees =
        // clockwise in this Y-down pixel space) so this matches the Canvas
        // path exactly for the same rotationDeg. rotationDeg == 0 (every
        // caller except mouth/eyes) reduces to cos=1,sin=0 — the original
        // axis-aligned quad, unchanged.
        val rad = Math.toRadians(rotationDeg.toDouble())
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        fun rotatedX(localX: Float, localY: Float) = cx + localX * cos - localY * sin
        fun rotatedY(localX: Float, localY: Float) = cy + localX * sin + localY * cos

        val data = floatArrayOf(
            toClipX(rotatedX(-padX, -padY), canvasW), toClipY(rotatedY(-padX, -padY), canvasH), -padX, -padY,
            toClipX(rotatedX( padX, -padY), canvasW), toClipY(rotatedY( padX, -padY), canvasH),  padX, -padY,
            toClipX(rotatedX(-padX,  padY), canvasW), toClipY(rotatedY(-padX,  padY), canvasH), -padX,  padY,
            toClipX(rotatedX( padX, -padY), canvasW), toClipY(rotatedY( padX, -padY), canvasH),  padX, -padY,
            toClipX(rotatedX( padX,  padY), canvasW), toClipY(rotatedY( padX,  padY), canvasH),  padX,  padY,
            toClipX(rotatedX(-padX,  padY), canvasW), toClipY(rotatedY(-padX,  padY), canvasH), -padX,  padY
        )

        drawQuad(data, aPos, aLocal)
    }

    /**
     * Draws a filled polygon as a GL_TRIANGLE_FAN from [xy]'s first vertex,
     * with an independent per-vertex ARGB color in [colorsArgb] — see
     * [SOLID_FRAG]'s doc comment for why this is a plain interpolated fill
     * rather than an SDF like the three primitives above. [xy] is a flat
     * (x0,y0,x1,y1,...) canvas-pixel array; `colorsArgb.size` must equal
     * `xy.size / 2`. Reused for both a flat fill (same color repeated — see
     * [drawSolidRect]) and a gradient (different colors — see
     * [drawSolidGradientRect]) rather than having two shaders for what is,
     * to the GPU, the same draw call with different vertex data.
     */
    private fun drawSolidFan(xy: FloatArray, colorsArgb: IntArray, canvasW: Float, canvasH: Float) {
        val n = xy.size / 2
        if (n < 3) return

        GLES20.glUseProgram(solidProgram)
        val aPos   = GLES20.glGetAttribLocation(solidProgram, "a_pos")
        val aColor = GLES20.glGetAttribLocation(solidProgram, "a_color")

        val stride = 6   // x, y, r, g, b, a per vertex
        val buf = getVertexBuffer(n * stride)
        for (i in 0 until n) {
            val c = argbToGlColor(colorsArgb[i])
            buf.put(toClipX(xy[i * 2], canvasW))
            buf.put(toClipY(xy[i * 2 + 1], canvasH))
            buf.put(c[0]); buf.put(c[1]); buf.put(c[2]); buf.put(c[3])
        }
        buf.position(0)

        val strideBytes = stride * 4
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, strideBytes, buf)

        val colorBuf = buf.duplicate().also { it.position(2) }
        GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_FLOAT, false, strideBytes, colorBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, n)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aColor)
    }

    /**
     * Draws explicit triangles as GL_TRIANGLES, with an independent per-vertex
     * ARGB color in [colorsArgb]. [xy] is a flat (x0,y0,x1,y1,...) canvas-pixel
     * array whose length is a multiple of 6 (3 vertices per triangle);
     * `colorsArgb.size` must equal `xy.size / 2`.
     */
    private fun drawSolidTriangles(xy: FloatArray, colorsArgb: IntArray, canvasW: Float, canvasH: Float) {
        val n = xy.size / 2
        if (n < 3) return

        GLES20.glUseProgram(solidProgram)
        val aPos   = GLES20.glGetAttribLocation(solidProgram, "a_pos")
        val aColor = GLES20.glGetAttribLocation(solidProgram, "a_color")

        val stride = 6   // x, y, r, g, b, a per vertex
        val buf = getVertexBuffer(n * stride)
        for (i in 0 until n) {
            val c = colorsArgb[i] // unpacked here: an array per vertex would be garbage a drawing makes by the thousand
            buf.put(toClipX(xy[i * 2], canvasW))
            buf.put(toClipY(xy[i * 2 + 1], canvasH))
            buf.put(((c ushr 16) and 0xFF) / 255f); buf.put(((c ushr 8) and 0xFF) / 255f)
            buf.put((c and 0xFF) / 255f); buf.put((c ushr 24) / 255f)
        }
        buf.position(0)

        val strideBytes = stride * 4
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, strideBytes, buf)

        val colorBuf = buf.duplicate().also { it.position(2) }
        GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_FLOAT, false, strideBytes, colorBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, n)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aColor)
    }

    /**
     * R3 (WP1.4): the anti-aliasing strip around a filled polygon, drawn right after the polygon with the same
     * alpha blending. See [PolygonFringe] for what it is and what it deliberately does not do. Rects
     * ([drawSolidRect]) are not given one: their edges are the canvas bands and pixel-aligned boxes.
     */
    private fun drawPolygonFringe(fringe: PolygonFringe.Fringe, canvasW: Float, canvasH: Float) {
        if (!fringe.isEmpty) drawSolidTriangles(fringe.xy, fringe.colorsArgb, canvasW, canvasH)
    }

    /** Flat-filled axis-aligned rect via [drawSolidFan] with the same ARGB color at all 4 corners. */
    private fun drawSolidRect(l: Float, t: Float, r: Float, b: Float, colorArgb: Int, canvasW: Float, canvasH: Float) {
        drawSolidFan(floatArrayOf(l, t, r, t, r, b, l, b), intArrayOf(colorArgb, colorArgb, colorArgb, colorArgb), canvasW, canvasH)
    }

    /** Top-to-bottom linear gradient rect via [drawSolidFan] — [topColorArgb] at the top edge, [bottomColorArgb] at the bottom, GPU-interpolated in between. */
    private fun drawSolidGradientRect(l: Float, t: Float, r: Float, b: Float, topColorArgb: Int, bottomColorArgb: Int, canvasW: Float, canvasH: Float) {
        drawSolidFan(
            floatArrayOf(l, t, r, t, r, b, l, b),
            intArrayOf(topColorArgb, topColorArgb, bottomColorArgb, bottomColorArgb),
            canvasW, canvasH
        )
    }

    /** Shared 6-vertex (2-triangle) interleaved [x,y,u,v] draw, used by all three primitives above. */
    private fun drawQuad(data: FloatArray, aPosLoc: Int, aUvLoc: Int) {
        val buf = getVertexBuffer(data.size)
        buf.put(data).position(0)

        val stride = 4 * 4   // 4 floats * 4 bytes/float
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, stride, buf)

        val uvBuf = buf.duplicate().also { it.position(2) }
        GLES20.glEnableVertexAttribArray(aUvLoc)
        GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, stride, uvBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aUvLoc)
    }

    // ── Text phase (V2_DECISIONS.md) ────────────────────────────────────────

    /**
     * Returns the cached [CaptionTexture] for ([text], [canvasW], [canvasH]),
     * rasterizing and uploading a new one on a cache miss. Math below
     * MIRRORS [RigRenderer.drawCaption] exactly — same `textSize`/`maxWidth`/
     * padding/margin formulas, same [StaticLayout] construction — because
     * this has to produce the same box a viewer would see in preview, not
     * just "some readable caption box". The one structural difference: the
     * bitmap IS the box (0,0 at the box's own top-left), not the full
     * canvas, since rasterizing the whole canvas per caption would be
     * wasteful — [RigRenderer.drawCaption] draws directly onto the real
     * (full-canvas) preview canvas and can afford absolute coordinates;
     * this can't reuse that function as-is for exactly that reason.
     */
    private fun ensureCaptionTexture(text: String, frame: GlesFigureFrame): CaptionTexture {
        val canvasW = frame.canvasW
        val canvasH = frame.canvasH
        val key = "$canvasW|$canvasH|$text|${frame.captionTextSizeFraction}|${frame.captionMaxWidthFraction}|${frame.captionBottomMarginFraction}|${frame.captionPaddingFraction}|${frame.captionBgColor}|${frame.captionTextColor}|${frame.captionMaxLines}|${frame.captionMaxHeightFraction}"
        captionTextureCache[key]?.let { return it }

        captionBgPaint.color = frame.captionBgColor
        captionTextPaint.color = frame.captionTextColor

        val maxWidth = (canvasW * frame.captionMaxWidthFraction).toInt().coerceAtLeast(1)
        val padding      = canvasH * frame.captionPaddingFraction
        val bottomMargin = canvasH * frame.captionBottomMarginFraction
        val boxBottom = canvasH - bottomMargin
        // R11 (WP1.4) and P0.3: the same CaptionLayouts plan as RigRenderer.drawCaption, so both renderers shrink,
        // truncate, cap the box height and BREAK THE LINES identically (decided once at the reference size).
        val plan = CaptionLayouts.plan(
            text, captionTextPaint, canvasW, canvasH,
            frame.captionTextSizeFraction, frame.captionMaxWidthFraction, frame.captionBottomMarginFraction,
            frame.captionPaddingFraction, frame.captionMaxHeightFraction, frame.captionMaxLines
        )
        val layout = CaptionLayouts.layout(plan, captionTextPaint, canvasH, maxWidth)

        val boxLeft   = (canvasW - maxWidth) / 2f - padding
        val boxRight  = boxLeft + maxWidth + padding * 2f
        val boxTop    = (boxBottom - layout.height - padding * 2f).coerceAtLeast(0f)

        // Pixel-snap quad bounds to integer coordinates so the rasterized texture
        // maps 1:1 to screen pixels without fractional-origin bilinear sampling blur or
        // aspect stretching from integer truncation.
        val qLeft   = kotlin.math.round(boxLeft)
        val qTop    = kotlin.math.round(boxTop)
        val qRight  = kotlin.math.round(boxRight)
        val qBottom = kotlin.math.round(boxBottom)

        val texW = (qRight - qLeft).toInt().coerceAtLeast(1)
        val texH = (qBottom - qTop).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        val bmpCanvas = Canvas(bmp)
        // Same backdrop + text as RigRenderer.drawCaption, re-anchored to (qLeft, qTop).
        // Backdrop coordinates preserve exact subpixel curves relative to the rounded quad:
        bmpCanvas.drawRoundRect(boxLeft - qLeft, boxTop - qTop, boxRight - qLeft, boxBottom - qTop, padding, padding, captionBgPaint)
        bmpCanvas.save()
        // Text is anchored so on-screen layout position exactly matches RigRenderer.drawCaption ((canvasW - maxWidth) / 2f):
        bmpCanvas.translate((canvasW - layout.width) / 2f - qLeft, boxTop + padding - qTop)
        layout.draw(bmpCanvas)
        bmpCanvas.restore()

        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        val texId = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // Uploads the bitmap's actual (premultiplied-alpha) pixel data as-is
        // — see TEX_FRAG's doc comment for why drawTexturedQuad's blend func
        // has to match that.
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()

        val result = CaptionTexture(texId, qLeft, qTop, qRight, qBottom)
        if (captionTextureCache.size >= 200) {
            // Evict oldest by insertion order — same cap discipline as
            // RigRenderer.cachedShrunkTextSize, though a real script's
            // distinct caption strings are typically far fewer than this.
            val oldestKey = captionTextureCache.keys.first()
            captionTextureCache.remove(oldestKey)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }
        }
        captionTextureCache[key] = result
        return result
    }

    /**
     * Draws an already-uploaded texture as an axis-aligned quad at
     * [l]/[t]/[r]/[b] (canvas-pixel bounds, same convention as
     * [drawSolidRect] etc.), via the shared [drawQuad] helper. [alpha] is
     * an ADDITIONAL multiplier on top of the texture's own per-pixel alpha
     * — see [TEX_FRAG]'s doc comment.
     *
     * Takes 4 explicit corners ([x0]/[y0] through [x3]/[y3], in TOP-LEFT,
     * TOP-RIGHT, BOTTOM-RIGHT, BOTTOM-LEFT order — matching UV (0,0)/(1,0)/
     * (1,1)/(0,1)) rather than an axis-aligned box, because `type ==
     * "text"` overlay layers (text phase, V2_DECISIONS.md) can be rotated
     * ([RigRenderer.localToWorld]'s `rotationDeg`) — a rotated rectangle
     * isn't expressible as l/t/r/b. Captions never need rotation (always
     * screen-space, axis-aligned), so their call site just passes the 4
     * corners of their own l/t/r/b box directly.
     *
     * UV mapping: an Android [Bitmap]'s row 0 is the TOP of the image, and
     * [GLUtils.texImage2D] uploads rows in that same order, so texel row 0
     * lands at texture-space v=0 — meaning the TOP corners map to v=0 and
     * the BOTTOM corners map to v=1, with NO vertical flip needed. This is
     * a genuinely easy thing to get backwards (a classic Android-GL
     * mistake) and is the one piece of this function most worth checking
     * first on-device — does caption/overlay text render right-side-up,
     * not upside-down or mirrored — rather than assumed correct from
     * reasoning alone.
     */
    private fun drawTexturedQuad(
        texId: Int,
        x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float,
        alpha: Float, canvasW: Float, canvasH: Float,
        // Reference-overlay IMAGE crop (text phase, sub-phase 3 —
        // V2_DECISIONS.md) is the only caller that overrides these — maps
        // ReferenceOverlay.cropLeft/Top/Right/Bottom directly onto UV
        // instead of cropping a sub-bitmap, so the source image only ever
        // needs uploading once regardless of crop. Defaults give the
        // original full-texture mapping every other caller (captions,
        // overlay text) relies on.
        u0: Float = 0f, v0: Float = 0f, u1: Float = 1f, v1: Float = 0f,
        u2: Float = 1f, v2: Float = 1f, u3: Float = 0f, v3: Float = 1f,
        adjust: com.example.engine.media.ColorAdjust? = null
    ) {
        val program = if (adjust == null) texProgram else {
            if (texAdjustProgram == 0) texAdjustProgram = buildProgram(TEX_VERT, TEX_ADJUST_FRAG, "texAdjustProgram")
            texAdjustProgram
        }
        GLES20.glUseProgram(program)
        val aPos   = GLES20.glGetAttribLocation(program, "a_pos")
        val aUv    = GLES20.glGetAttribLocation(program, "a_uv")
        val uTex   = GLES20.glGetUniformLocation(program, "u_tex")
        val uAlpha = GLES20.glGetUniformLocation(program, "u_alpha")
        if (adjust != null) {
            val r = adjust.rows()
            // GLSL reads a matrix column by column
            val columns = floatArrayOf(r[0], r[4], r[8], r[1], r[5], r[9], r[2], r[6], r[10])
            GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(program, "u_colour"), 1, false, columns, 0)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "u_offset"), r[3], r[7], r[11])
        }

        val cx0 = toClipX(x0, canvasW); val cy0 = toClipY(y0, canvasH)
        val cx1 = toClipX(x1, canvasW); val cy1 = toClipY(y1, canvasH)
        val cx2 = toClipX(x2, canvasW); val cy2 = toClipY(y2, canvasH)
        val cx3 = toClipX(x3, canvasW); val cy3 = toClipY(y3, canvasH)
        // Same winding as drawCircle's own two-triangle split: (0,1,3) then (1,2,3).
        val data = floatArrayOf(
            cx0, cy0, u0, v0,   cx1, cy1, u1, v1,   cx3, cy3, u3, v3,
            cx1, cy1, u1, v1,   cx2, cy2, u2, v2,   cx3, cy3, u3, v3
        )

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uAlpha, alpha)

        // Premultiplied-alpha source — see TEX_FRAG's and ensureCaptionTexture's
        // doc comments, and drawGlowShape's own premultiplied pass for the
        // fuller reasoning behind this specific blend func, not repeated here.
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawQuad(data, aPos, aUv)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    /** Dispatches one [GlesFigureFrame.OverlayDraw] item to shape or text drawing — see that sealed class's doc comment for why [behindOverlays]/[frontOverlays] loops call this instead of two separate loops. */
    private fun drawOverlayItem(item: GlesFigureFrame.OverlayDraw, canvasW: Int, canvasH: Int, w: Float, h: Float) {
        when (item) {
            is GlesFigureFrame.OverlayDraw.Shape -> {
                val overlay = item.draw
                if (overlay.glow) drawGlowShape(overlay, canvasW, canvasH, w, h)
                drawOverlayCommands(overlay.commands, w, h, colorOverride = null)
            }
            is GlesFigureFrame.OverlayDraw.Text -> drawOverlayTextDraw(item.draw, canvasW, canvasH, w, h)
            is GlesFigureFrame.OverlayDraw.Media -> drawOverlayMediaDraw(item.draw, w, h)
        }
    }

    /** An imported picture as a textured quad: the four corners of its box through the layer's transform (L4.4). */
    private fun drawOverlayMediaDraw(draw: GlesFigureFrame.OverlayMediaDraw, w: Float, h: Float) {
        val r = draw.rect
        fun corner(x: Float, y: Float) = RigRenderer.localToWorld(x, y, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
        val (x0, y0) = corner(-r.halfW, -r.halfH)
        val (x1, y1) = corner(r.halfW, -r.halfH)
        val (x2, y2) = corner(r.halfW, r.halfH)
        val (x3, y3) = corner(-r.halfW, r.halfH)
        drawTexturedQuad(
            ensureMediaTexture(draw.bitmap), x0, y0, x1, y1, x2, y2, x3, y3, draw.alpha, w, h,
            r.u0, r.v0, r.u1, r.v0, r.u1, r.v1, r.u0, r.v1, draw.adjust
        )
    }

    /** Textures of imported pictures, uploaded once per bitmap, least recently used dropped past the budget. */
    private val mediaTextures = LinkedHashMap<Bitmap, Int>(16, 0.75f, true)
    /** A video writes its next frame into the same bitmap (L4.5): the generation says when to upload again. */
    private val mediaGenerations = HashMap<Bitmap, Int>()
    private var mediaTextureBytes = 0L

    private fun ensureMediaTexture(bitmap: Bitmap): Int {
        mediaTextures[bitmap]?.let { texture ->
            if (mediaGenerations[bitmap] != bitmap.generationId) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
                mediaGenerations[bitmap] = bitmap.generationId
            }
            return texture
        }
        val oldest = mediaTextures.entries.iterator()
        while (mediaTextureBytes + bitmap.allocationByteCount > MEDIA_TEXTURE_BYTES && oldest.hasNext()) {
            val e = oldest.next()
            GLES20.glDeleteTextures(1, intArrayOf(e.value), 0)
            mediaTextureBytes -= e.key.allocationByteCount
            mediaGenerations.remove(e.key)
            oldest.remove()
        }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        mediaTextures[bitmap] = ids[0]
        mediaGenerations[bitmap] = bitmap.generationId
        mediaTextureBytes += bitmap.allocationByteCount
        return ids[0]
    }

    /**
     * Rasterizes+draws one [GlesFigureFrame.OverlayTextDraw]. Measurement,
     * shrink-to-fit, gradient, and glow all mirror
     * [RigRenderer.cachedShrunkTextSize]/[RigRenderer.drawGmsText] as
     * closely as this architecture allows — see [ensureOverlayTextTexture]'s
     * doc comment for the one structural difference (bitmap-relative vs.
     * canvas-absolute coordinates, same reasoning as
     * [ensureCaptionTexture]'s).
     */
    private fun drawOverlayTextDraw(draw: GlesFigureFrame.OverlayTextDraw, canvasW: Int, canvasH: Int, w: Float, h: Float) {
        // Kinetic text (WP3.1): a word/char layer is drawn unit by unit; a block layer takes the legacy path below.
        val units = draw.units
        if (units != null) {
            drawOverlayTextUnits(draw, units, canvasW, canvasH, w, h)
            return
        }
        val tex = ensureOverlayTextTexture(draw, canvasW, canvasH)
        // 4 LOCAL corners (already include glow padding) → world, via the
        // exact same RigRenderer.localToWorld shape overlays use — draw's
        // origin/rotation/scale are already camera-transformed (see
        // transformOverlayTextDraw), so this needs nothing further.
        val (x0, y0) = RigRenderer.localToWorld(tex.localL, tex.localT, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
        val (x1, y1) = RigRenderer.localToWorld(tex.localR, tex.localT, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
        val (x2, y2) = RigRenderer.localToWorld(tex.localR, tex.localB, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
        val (x3, y3) = RigRenderer.localToWorld(tex.localL, tex.localB, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
        // alpha already baked into tex's rasterized pixels (colorArgb/glowColorArgb
        // carry opacity in their alpha channel — see OverlayTextDraw's doc comment),
        // so 1f here, same as captions.
        // For unrotated text whose bitmap lands pixel for pixel on the screen (the on-screen scale equals the scale
        // it was rasterized at; always true at scale 1, as before), snap the quad origin to integer screen
        // coordinates to preserve the 1:1 texel-to-pixel mapping without bilinear blur. Rotated quads, and ones
        // whose scale is outside the raster range or whose bitmap fell back to 1x, use exact floats.
        if (draw.rotationDeg == 0f && TextRasterScale.isOneToOne(draw.scale, tex.rasterScale)) {
            val rx0 = kotlin.math.round(x0)
            val ry0 = kotlin.math.round(y0)
            val rx1 = rx0 + tex.pixelW
            val ry2 = ry0 + tex.pixelH
            drawTexturedQuad(tex.texId, rx0, ry0, rx1, ry0, rx1, ry2, rx0, ry2, 1f, w, h)
        } else {
            drawTexturedQuad(tex.texId, x0, y0, x1, y1, x2, y2, x3, y3, 1f, w, h)
        }
    }

    /**
     * Kinetic text (WP3.1): draws every unit of a word/char layer as its own small textured quad. Placement comes from
     * [RigRenderer.buildOverlayUnitLayout], the layout builder the Canvas renderer uses too, so a word sits where
     * the block would put it; each unit's resolved opacity, scale (about its own centre) and offset come from
     * [OverlayResolver]. One bitmap per unit (not a sub-rectangle of one block bitmap) so a neighbour's glow
     * never bleeds into a word that has not entered yet, as Canvas draws each word with its own shadow.
     */
    private fun drawOverlayTextUnits(
        draw: GlesFigureFrame.OverlayTextDraw, units: List<TextUnitState>, canvasW: Int, canvasH: Int, w: Float, h: Float
    ) {
        val key = "${draw.text}|${draw.fontSizeFraction}|${draw.bold}|${draw.align}|$canvasW|$canvasH|${draw.maxWidthPx}|${units.size}"
        var ul = overlayUnitLayoutCache[key]
        if (ul == null) {
            if (overlayUnitLayoutCache.size > 200) overlayUnitLayoutCache.clear()
            ul = RigRenderer.buildOverlayUnitLayout(
                overlayTextPaint, draw.text, draw.fontSizeFraction, draw.bold, draw.align, canvasW, canvasH, draw.maxWidthPx, units
            )
            overlayUnitLayoutCache[key] = ul
        }
        for (i in units.indices) {
            if (i >= ul.boxes.size) break
            val u = units[i]
            val alpha = (draw.opacity * u.opacity).coerceIn(0f, 1f)
            if (alpha <= 0.001f || u.start < 0 || u.end > draw.text.length || u.end <= u.start) continue
            val box = ul.boxes[i]
            val tex = ensureOverlayUnitTexture(draw, ul, box, u.start, u.end, canvasW, canvasH)
            // The unit's centre in the layer's local space, then its four corners scaled about that centre.
            val cx = ul.translateX + box.centerX + u.offsetX * canvasW
            val cy = ul.translateY + box.centerY + u.offsetY * canvasH
            val (x0, y0) = RigRenderer.localToWorld(cx + tex.localL * u.scale, cy + tex.localT * u.scale, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
            val (x1, y1) = RigRenderer.localToWorld(cx + tex.localR * u.scale, cy + tex.localT * u.scale, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
            val (x2, y2) = RigRenderer.localToWorld(cx + tex.localR * u.scale, cy + tex.localB * u.scale, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
            val (x3, y3) = RigRenderer.localToWorld(cx + tex.localL * u.scale, cy + tex.localB * u.scale, draw.originX, draw.originY, draw.rotationDeg, draw.scale)
            // Same pixel snap as block text, for a unit at rest on an unrotated layer.
            if (draw.rotationDeg == 0f && u.scale == 1f && TextRasterScale.isOneToOne(draw.scale, tex.rasterScale)) {
                val rx0 = kotlin.math.round(x0)
                val ry0 = kotlin.math.round(y0)
                val rx1 = rx0 + tex.pixelW
                val ry2 = ry0 + tex.pixelH
                drawTexturedQuad(tex.texId, rx0, ry0, rx1, ry0, rx1, ry2, rx0, ry2, alpha, w, h)
            } else {
                drawTexturedQuad(tex.texId, x0, y0, x1, y1, x2, y2, x3, y3, alpha, w, h)
            }
        }
    }

    /**
     * Kinetic text (WP3.1): the cached bitmap of ONE unit, rasterized with the same Paint set-up as
     * [ensureOverlayTextTexture] (colours opaque, the opacity is applied at draw time), at the layer's raster scale
     * ([TextRasterScale]). Local bounds are relative to the unit's centre. Shares [overlayTextTextureCache] and its
     * 200-entry limit with block text.
     */
    private fun ensureOverlayUnitTexture(
        draw: GlesFigureFrame.OverlayTextDraw, ul: OverlayUnitLayout, box: OverlayUnitBox,
        start: Int, end: Int, canvasW: Int, canvasH: Int
    ): OverlayTextTexture {
        val requestedRasterScale = TextRasterScale.rasterScale(draw.scale)
        val key = "U|${draw.text}|$start|$end|${draw.fontSizeFraction}|${draw.bold}|${draw.align}|${draw.colorArgb}|" +
            "${draw.gradientColorArgb}|${draw.glow}|${draw.glowColorArgb}|${draw.glowRadiusFraction}|$canvasW|$canvasH|" +
            "${draw.maxWidthPx}|$requestedRasterScale"
        overlayTextTextureCache[key]?.let { return it }

        overlayTextPaint.isFakeBoldText = draw.bold
        overlayTextPaint.textAlign = Paint.Align.LEFT
        overlayTextPaint.textSize = ul.textSize
        overlayTextPaint.shader = draw.gradientColorArgb?.let { grad ->
            LinearGradient(0f, -box.centerY, 0f, ul.layoutHeight - box.centerY, draw.colorArgb, grad, Shader.TileMode.CLAMP)
        }
        overlayTextPaint.color = draw.colorArgb
        val glowRadiusPx = (draw.glowRadiusFraction * canvasH).coerceAtLeast(1f)
        if (draw.glow) {
            overlayTextPaint.setShadowLayer(glowRadiusPx, 0f, 0f, draw.glowColorArgb)
        } else {
            overlayTextPaint.clearShadowLayer()
        }

        // Unit-local bounds around (0,0) = the unit's centre; a little margin so bold edges are not clipped.
        val pad = if (draw.glow) glowRadiusPx * 3f else 0f
        val margin = kotlin.math.max(pad, 2f)
        val texL = kotlin.math.floor(-box.width / 2f - margin)
        val texR = kotlin.math.ceil(box.width / 2f + margin)
        val texT = kotlin.math.floor(box.baselineFromCenter + box.ascent - margin)
        val texB = kotlin.math.ceil(box.baselineFromCenter + box.descent + margin)

        var rasterScale = requestedRasterScale
        var texW = kotlin.math.ceil((texR - texL) * rasterScale).toInt().coerceAtLeast(1)
        var texH = kotlin.math.ceil((texB - texT) * rasterScale).toInt().coerceAtLeast(1)
        if (!TextRasterScale.fits(texW, texH)) {
            rasterScale = 1f
            texW = (texR - texL).toInt().coerceAtLeast(1)
            texH = (texB - texT).toInt().coerceAtLeast(1)
        }
        val bmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        val bmpCanvas = Canvas(bmp)
        bmpCanvas.save()
        bmpCanvas.scale(rasterScale, rasterScale)
        bmpCanvas.translate(-texL, -texT)
        bmpCanvas.drawText(draw.text, start, end, -box.width / 2f, box.baselineFromCenter, overlayTextPaint)
        bmpCanvas.restore()
        overlayTextPaint.shader = null
        overlayTextPaint.clearShadowLayer()

        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        val texId = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()

        val result = OverlayTextTexture(texId, texL, texT, texL + texW / rasterScale, texT + texH / rasterScale, rasterScale, texW, texH)
        if (overlayTextTextureCache.size >= 200) {
            val oldestKey = overlayTextTextureCache.keys.first()
            overlayTextTextureCache.remove(oldestKey)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }
        }
        overlayTextTextureCache[key] = result
        return result
    }

    /**
     * Returns the cached [OverlayTextTexture] for [draw]'s full style
     * (text/size/bold/align/colors/glow), rasterizing and uploading a new
     * one on a cache miss. Mirrors [RigRenderer.cachedShrunkTextSize]'s
     * shrink-to-fit and [RigRenderer.drawGmsText]'s Paint configuration
     * (gradient/glow/bold/align) as closely as this architecture allows.
     * Structural difference from both, same reasoning as
     * [ensureCaptionTexture]'s own doc comment: the bitmap IS the text's
     * own (padded) bounding box, not the full canvas, so drawing happens
     * at bitmap-relative coordinates, re-anchored from the local-space
     * math below.
     *
     * The `maxTextWidth` shrink-to-fit target here (`canvasW * 0.92f`) IS
     * verified against `RigRenderer.cachedShrunkTextSize`'s own `w * 0.92f`
     * — read directly from source, not assumed from the overall approach
     * mirroring it.
     *
     * One flagged, not fully resolved, difference from
     * [RigRenderer.drawGmsText]: that function builds its gradient shader
     * from RAW (no-opacity) colors and applies opacity ONCE afterward via
     * `Paint.alpha` as a uniform multiplier over the whole shader output.
     * This function instead bakes opacity into EACH gradient stop's own
     * alpha individually (`colorArgb`/`gradientColorArgb`, both already
     * opacity-adjusted before reaching here — see [GlesFigureFrame]'s
     * `buildOverlayTextDraw`). These produce IDENTICAL results only if
     * both stop colors share the same starting alpha (near-certain in
     * practice — script colors are consistently authored fully opaque,
     * with `opacity` as the sole per-layer transparency control, same
     * assumption the shape-overlay gradient path already makes) but are
     * not PROVEN identical for an arbitrary semi-transparent gradient
     * color. Not worth blocking this commit over; worth knowing if a
     * gradient text overlay's opacity ever looks subtly off on-device.
     */
    private fun ensureOverlayTextTexture(draw: GlesFigureFrame.OverlayTextDraw, canvasW: Int, canvasH: Int): OverlayTextTexture {
        // R2/R5 (WP1.4, P0.7): rasterize at the exact on-screen scale (the layer's scale times the camera zoom), so
        // zoomed, scaled and rotated text is not a 1x bitmap stretched by the GPU and text at rest lands one texel per
        // pixel. The LAYOUT is still the unscaled one (same wrapping as Canvas, which scales the finished layout); only
        // the drawing is scaled.
        val requestedRasterScale = TextRasterScale.rasterScale(draw.scale)
        val key = "${draw.text}|${draw.fontSizeFraction}|${draw.bold}|${draw.align}|${draw.colorArgb}|" +
            "${draw.gradientColorArgb}|${draw.glow}|${draw.glowColorArgb}|${draw.glowRadiusFraction}|$canvasW|$canvasH|" +
            "${draw.maxWidthPx}|$requestedRasterScale"
        overlayTextTextureCache[key]?.let { return it }

        val res = RigRenderer.buildOverlayTextLayout(
            paint = overlayTextPaint,
            text = draw.text,
            fontSizeFraction = draw.fontSizeFraction,
            bold = draw.bold,
            align = draw.align,
            canvasW = canvasW,
            canvasH = canvasH,
            maxWidthPx = draw.maxWidthPx
        )
        overlayTextPaint.isFakeBoldText = draw.bold
        overlayTextPaint.textAlign = Paint.Align.LEFT
        overlayTextPaint.textSize = res.textSize

        val layoutHeight = res.layout.height.toFloat().coerceAtLeast(1f)
        overlayTextPaint.shader = draw.gradientColorArgb?.let { grad ->
            LinearGradient(0f, 0f, 0f, layoutHeight, draw.colorArgb, grad, Shader.TileMode.CLAMP)
        }
        overlayTextPaint.color = draw.colorArgb

        val glowRadiusPx = (draw.glowRadiusFraction * canvasH).coerceAtLeast(1f)
        if (draw.glow) {
            overlayTextPaint.setShadowLayer(glowRadiusPx, 0f, 0f, draw.glowColorArgb)
        } else {
            overlayTextPaint.clearShadowLayer()
        }

        // Shadow-layer blur can bleed well beyond the glyph's tight bounds —
        // padding the bitmap avoids clipping it at the edge. 3x radius is a
        // deliberately generous margin, not measured against Android's own
        // shadow falloff — worth revisiting if glow looks clipped on-device.
        val pad = if (draw.glow) glowRadiusPx * 3f else 0f
        // Pixel-snap local texture bounds so texW/texH match quad dimensions exactly (no stretch).
        val texL = kotlin.math.floor(res.localL - pad)
        val texR = kotlin.math.ceil(res.localR + pad)
        val texT = kotlin.math.floor(res.localT - pad)
        val texB = kotlin.math.ceil(res.localB + pad)

        // The bitmap covers the same local rectangle at requestedRasterScale pixels per local unit. A bitmap that
        // would be too big for a GL texture falls back to the old 1x bitmap (the quad is then resampled, as before).
        var rasterScale = requestedRasterScale
        var texW = kotlin.math.ceil((texR - texL) * rasterScale).toInt().coerceAtLeast(1)
        var texH = kotlin.math.ceil((texB - texT) * rasterScale).toInt().coerceAtLeast(1)
        if (!TextRasterScale.fits(texW, texH)) {
            rasterScale = 1f
            texW = (texR - texL).toInt().coerceAtLeast(1)
            texH = (texB - texT).toInt().coerceAtLeast(1)
        }
        val bmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        val bmpCanvas = Canvas(bmp)
        // Local (0,0) maps to bitmap-space (-texL, -texT); translating by
        // (layoutTranslateX - texL, layoutTranslateY - texT) places the
        // StaticLayout at the exact same local coordinates as RigRenderer.drawGmsText.
        // The canvas scale (identity at 1x) makes Skia draw the glyphs at the final size.
        bmpCanvas.save()
        bmpCanvas.scale(rasterScale, rasterScale)
        bmpCanvas.translate(res.layoutTranslateX - texL, res.layoutTranslateY - texT)
        res.layout.draw(bmpCanvas)
        bmpCanvas.restore()

        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        val texId = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()

        // Local bounds from the bitmap's own pixel size, so the quad maps it exactly (no stretch); at 1x this is
        // texR and texB as before.
        val result = OverlayTextTexture(
            texId, texL, texT, texL + texW / rasterScale, texT + texH / rasterScale, rasterScale, texW, texH
        )
        if (overlayTextTextureCache.size >= 200) {
            val oldestKey = overlayTextTextureCache.keys.first()
            overlayTextTextureCache.remove(oldestKey)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }
        }
        overlayTextTextureCache[key] = result
        return result
    }

    /**
     * Dispatches one [GlesFigureFrame.ReferenceOverlayDraw] to the IMAGE or
     * TEXT sub-case, mirroring [RigRenderer.drawReferenceOverlay] exactly.
     * Called at the two fixed points in [drawFigureFrame] matching that
     * function's own two call sites — see [GlesFigureFrame.ReferenceOverlayDraw]'s
     * doc comment for why this is a fixed position, not an [OverlayDraw]-style
     * ordered dispatch.
     */
    private fun drawReferenceOverlayDraw(draw: GlesFigureFrame.ReferenceOverlayDraw, canvasW: Int, canvasH: Int, w: Float, h: Float) {
        when (draw.type) {
            ReferenceOverlay.OverlayType.IMAGE -> {
                val bitmap = draw.bitmap ?: return
                val texId = ensureRefImageTexture(bitmap)
                val cropL = draw.cropLeft.coerceIn(0f, 1f)
                val cropT = draw.cropTop.coerceIn(0f, 1f)
                val cropR = draw.cropRight.coerceIn(0f, 1f).coerceAtLeast(cropL + 0.001f)
                val cropB = draw.cropBottom.coerceIn(0f, 1f).coerceAtLeast(cropT + 0.001f)
                // Aspect from actual CROPPED PIXEL dimensions (fraction *
                // bitmap dimension), matching RigRenderer.drawReferenceOverlay's
                // own (cropR_px - cropL_px)/(cropB_px - cropT_px) exactly —
                // NOT the raw fraction difference alone, which would be wrong
                // for any non-square source bitmap.
                val cropPxW = (cropR - cropL) * bitmap.width
                val cropPxH = (cropB - cropT) * bitmap.height
                val aspect = cropPxW / cropPxH.coerceAtLeast(0.001f)
                val dw = if (aspect >= 1f) draw.sizePx else draw.sizePx * aspect
                val dh = if (aspect >= 1f) draw.sizePx / aspect else draw.sizePx
                val l = draw.originX - dw / 2f; val r = draw.originX + dw / 2f
                val t = draw.originY - dh / 2f; val b = draw.originY + dh / 2f
                drawTexturedQuad(
                    texId,
                    l, t,   r, t,   r, b,   l, b,
                    1f, w, h,
                    // UV mapped directly to the crop fractions — the whole
                    // source bitmap is uploaded once (see ensureRefImageTexture),
                    // cropping is purely a UV-range choice, never a re-upload.
                    cropL, cropT,   cropR, cropT,   cropR, cropB,   cropL, cropB
                )
            }
            ReferenceOverlay.OverlayType.TEXT -> {
                val text = draw.text
                if (text.isNullOrBlank()) return
                val tex = ensureRefTextTexture(text, draw.textColorArgb, draw.showBackdrop, draw.sizePx, canvasW, canvasH)
                val l = draw.originX - tex.halfW; val r = draw.originX + tex.halfW
                val t = draw.originY - tex.halfH; val b = draw.originY + tex.halfH
                drawTexturedQuad(tex.texId, l, t, r, t, r, b, l, b, 1f, w, h)
            }
        }
    }

    /**
     * Uploads [bitmap] as a texture, re-using the existing one if it's the
     * SAME [Bitmap] instance as last frame (identity, not content, equality
     * — see [refImageBitmapRef]'s doc comment) rather than re-uploading a
     * static image every single frame of an export.
     */
    private fun ensureRefImageTexture(bitmap: Bitmap): Int {
        if (refImageBitmapRef === bitmap && refImageTexId != 0) return refImageTexId
        if (refImageTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(refImageTexId), 0)

        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        refImageTexId = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, refImageTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        refImageBitmapRef = bitmap
        return refImageTexId
    }

    /**
     * Returns the cached [ReferenceTextTexture] for this exact style, or
     * rasterizes+uploads a new one on a cache miss (single-slot — see
     * [refTextTextureCache]'s doc comment). Mirrors
     * [RigRenderer.drawReferenceOverlay]'s TEXT case: `textSize = sizePx *
     * 0.3f`, `maxWidth = minDim(canvas) * 0.6f`, centered [StaticLayout],
     * optional backdrop rect.
     */
    private fun ensureRefTextTexture(text: String, textColorArgb: Int, showBackdrop: Boolean, sizePx: Float, canvasW: Int, canvasH: Int): ReferenceTextTexture {
        val key = "$text|$textColorArgb|$showBackdrop|$sizePx|$canvasW|$canvasH"
        refTextTextureCache[key]?.let { return it }

        val minDim = minOf(canvasW, canvasH).toFloat()
        refTextPaint.color = textColorArgb
        refTextPaint.textSize = sizePx * 0.3f
        val maxWidth = (minDim * 0.6f).toInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, refTextPaint, maxWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()

        val pad = if (showBackdrop) sizePx * 0.08f else 0f
        val texW = (maxWidth + pad * 2f).toInt().coerceAtLeast(1)
        val texH = (layout.height + pad * 2f).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        val bmpCanvas = Canvas(bmp)
        if (showBackdrop) {
            bmpCanvas.drawRoundRect(0f, 0f, texW.toFloat(), texH.toFloat(), pad, pad, refBgPaint)
        }
        bmpCanvas.save()
        bmpCanvas.translate(pad, pad)
        layout.draw(bmpCanvas)
        bmpCanvas.restore()

        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        val texId = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()

        if (refTextTextureCache.size >= 4) {
            val oldestKey = refTextTextureCache.keys.first()
            refTextTextureCache.remove(oldestKey)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }
        }
        val result = ReferenceTextTexture(texId, texW / 2f, texH / 2f)
        refTextTextureCache[key] = result
        return result
    }

    // ── Overlay shapes + glow ────────────────────────────────────────────────

    /**
     * Draws a resolved overlay shape's already-world-space geometry via the
     * existing primitives — [drawSolidFan] for [GlesFigureFrame.OverlayDrawCommand.Polygon],
     * [drawCircle] for [Circle][GlesFigureFrame.OverlayDrawCommand.Circle],
     * [drawRoundCappedLine] for [Line][GlesFigureFrame.OverlayDrawCommand.Line],
     * [drawOval] for [Oval][GlesFigureFrame.OverlayDrawCommand.Oval].
     * No new shader needed for the crisp draw — only glow needed new
     * infrastructure (FBOs + blur). [colorOverride], when non-null, replaces
     * every command's own baked-in color — used ONLY for the glow pass (see
     * [drawGlowShape]), where every part of the shape must be a single flat
     * glow color regardless of any gradient the CRISP draw would otherwise
     * show (matching [RigRenderer.drawGmsShape]: the glow pass uses
     * `gmsGlowPaint`, a plain solid-color paint, never the gradient shader
     * the crisp pass conditionally sets).
     */
    private fun drawOverlayCommands(commands: List<GlesFigureFrame.OverlayDrawCommand>, canvasW: Float, canvasH: Float, colorOverride: Int?) {
        for (cmd in commands) {
            when (cmd) {
                is GlesFigureFrame.OverlayDrawCommand.Polygon -> {
                    val colors = if (colorOverride != null) IntArray(cmd.colors.size) { colorOverride } else cmd.colors
                    drawSolidFan(cmd.points, colors, canvasW, canvasH)
                    if (POLYGON_ANTIALIAS) drawPolygonFringe(PolygonFringe.forFan(cmd.points, colors), canvasW, canvasH)
                }
                is GlesFigureFrame.OverlayDrawCommand.Circle -> {
                    val c = argbToGlColor(colorOverride ?: cmd.color)
                    drawCircle(cmd.cx, cmd.cy, cmd.radius, canvasW, canvasH, c[0], c[1], c[2], c[3])
                }
                is GlesFigureFrame.OverlayDrawCommand.Line -> {
                    val c = argbToGlColor(colorOverride ?: cmd.color)
                    drawRoundCappedLine(cmd.x1, cmd.y1, cmd.x2, cmd.y2, cmd.halfWidth, canvasW, canvasH, c[0], c[1], c[2], c[3])
                }
                is GlesFigureFrame.OverlayDrawCommand.Oval -> {
                    val c = argbToGlColor(colorOverride ?: cmd.color)
                    drawOval(cmd.cx, cmd.cy, cmd.halfWidth, cmd.halfHeight, canvasW, canvasH, c[0], c[1], c[2], c[3], cmd.rotationDeg)
                }
                is GlesFigureFrame.OverlayDrawCommand.Mesh -> drawMesh(cmd.triangles, canvasW, canvasH, colorOverride)
            }
        }
    }

    /**
     * A drawing's fill or stroke (L4.6). Its pieces overlap. Opaque, that does not show and they are blended straight onto
     * the frame. Translucent, they are first written without blending into a cleared buffer (ramp first, the solid core over
     * it, so an overlap is replaced instead of added), premultiplied, and that buffer is laid over the frame once.
     */
    private fun drawMesh(t: PathDrawing.Triangles, canvasW: Float, canvasH: Float, colorOverride: Int?) {
        val alpha = colorOverride?.ushr(24) ?: t.alpha
        if (alpha <= 0) return
        val union = alpha < 255
        fun colors(source: IntArray, isCore: Boolean): IntArray {
            if (colorOverride == null && !union) return source
            return IntArray(source.size) {
                var c = source[it]
                if (colorOverride != null) {
                    val a = if (isCore) alpha else (c ushr 24) * alpha / t.alpha
                    c = (colorOverride and 0xFFFFFF) or (a shl 24)
                }
                if (union) {
                    val a = c ushr 24
                    c = (a shl 24) or ((((c ushr 16) and 0xFF) * a / 255) shl 16) or
                        ((((c ushr 8) and 0xFF) * a / 255) shl 8) or ((c and 0xFF) * a / 255)
                }
                c
            }
        }
        val ramp = colors(t.rampColors, false)
        val core = colors(t.coreColors, true)
        if (!union) {
            drawSolidTriangles(t.ramp, ramp, canvasW, canvasH)
            drawSolidTriangles(t.core, core, canvasW, canvasH)
            return
        }
        val bound = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, bound, 0)
        val (fbo, texture) = ensureUnionFbo(canvasW.toInt(), canvasH.toInt())
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_BLEND)
        drawSolidTriangles(t.ramp, ramp, canvasW, canvasH)
        drawSolidTriangles(t.core, core, canvasW, canvasH)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bound[0])
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawBlurPass(texture, 0f, 0f) // a step of nothing is a plain copy
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun ensureUnionFbo(w: Int, h: Int): Pair<Int, Int> {
        val key = (w.toLong() shl 32) or (h.toLong() and 0xFFFFFFFFL)
        unionFboBySize[key]?.let { return it }
        if (unionFboBySize.size >= MAX_GLOW_SIZES) {
            unionFboBySize.remove(unionFboBySize.keys.first())?.let { deleteUnionFbo(it) }
        }
        return createFboTexture(w, h).also { unionFboBySize[key] = it }
    }

    private fun deleteUnionFbo(f: Pair<Int, Int>) {
        GLES20.glDeleteFramebuffers(1, intArrayOf(f.first), 0)
        GLES20.glDeleteTextures(1, intArrayOf(f.second), 0)
    }

    /**
     * The glow ping-pong FBO pair for exactly [w]x[h]: allocated on first use and kept, so a dual-aspect export that
     * alternates two sizes never reallocates. At most [MAX_GLOW_SIZES] sizes are kept (the eldest is deleted first).
     */
    private fun ensureGlowFbos(w: Int, h: Int): GlowFbos {
        val key = (w.toLong() shl 32) or (h.toLong() and 0xFFFFFFFFL)
        glowFbosBySize[key]?.let { return it }
        if (glowFbosBySize.size >= MAX_GLOW_SIZES) {
            val oldestKey = glowFbosBySize.keys.first()
            glowFbosBySize.remove(oldestKey)?.let { deleteGlowFbos(it) }
        }
        val (fboA, texA) = createFboTexture(w, h)
        val (fboB, texB) = createFboTexture(w, h)
        val made = GlowFbos(fboA, texA, fboB, texB)
        glowFbosBySize[key] = made
        return made
    }

    private fun deleteGlowFbos(f: GlowFbos) {
        GLES20.glDeleteFramebuffers(2, intArrayOf(f.fboA, f.fboB), 0)
        GLES20.glDeleteTextures(2, intArrayOf(f.texA, f.texB), 0)
    }

    private fun createFboTexture(w: Int, h: Int): Pair<Int, Int> {
        val texArr = IntArray(1)
        GLES20.glGenTextures(1, texArr, 0)
        val tex = texArr[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val fboArr = IntArray(1)
        GLES20.glGenFramebuffers(1, fboArr, 0)
        val fbo = fboArr[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        check(status == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            "Glow FBO incomplete, status=0x${Integer.toHexString(status)}"
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return fbo to tex
    }

    /** One full-[-1,1]-clip-space-quad blur pass, sampling [srcTex] — see [BLUR_FRAG]'s doc comment. UV is derived from clip position directly (u,v = (clipX+1)/2, (clipY+1)/2) so this is a correct round-trip regardless of GL's internal texture-storage orientation convention — see [drawGlowShape]'s doc comment for why that self-consistency, not matching any external convention, is what actually matters here. */
    private fun drawBlurPass(srcTex: Int, texelStepU: Float, texelStepV: Float) {
        GLES20.glUseProgram(blurProgram)
        val aPos = GLES20.glGetAttribLocation(blurProgram, "a_pos")
        val aUv  = GLES20.glGetAttribLocation(blurProgram, "a_uv")
        val uTex = GLES20.glGetUniformLocation(blurProgram, "u_tex")
        val uStep = GLES20.glGetUniformLocation(blurProgram, "u_texelStep")

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform2f(uStep, texelStepU, texelStepV)

        val data = floatArrayOf(
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
            -1f, -1f, 0f, 0f,
             1f,  1f, 1f, 1f,
             1f, -1f, 1f, 0f,
            -1f, -1f, 0f, 0f
        )
        drawQuad(data, aPos, aUv)
    }

    /**
     * Two-pass Gaussian blur for one overlay shape's glow — see [BLUR_FRAG]'s
     * doc comment for the separable-blur reasoning and the fixed-tap
     * approximation. Three passes:
     * 1. Draw [overlay]'s geometry, recolored to the layer's glow color,
     *    into [glowFboA], CLEARED TO TRANSPARENT first. Using the ordinary
     *    (GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA) blend function while
     *    blending onto a transparent-cleared target is what naturally
     *    produces PREMULTIPLIED-alpha color in the stored texture — that's
     *    a mathematical fact of that blend equation applied to a zero
     *    destination (`dst' = src.rgb*src.a + dst.rgb*(1-src.a)`, and at
     *    `dst=(0,0,0,0)` that's just `src.rgb*src.a`), not a separate
     *    premultiply step bolted on. This matters because blurring STRAIGHT
     *    (non-premultiplied) alpha produces visible dark fringing at soft
     *    edges — averaging a fully-transparent texel's largely-meaningless
     *    RGB with an opaque neighbour's RGB pulls the result toward black
     *    wherever alpha ramps down, which is exactly what a blurred glow's
     *    edge does everywhere. Premultiplied data doesn't have this
     *    problem: RGB is already zero wherever alpha is zero, so blending/
     *    blurring it linearly is well-behaved.
     * 2. Horizontal blur, [glowFboA] → [glowFboB], blending OFF (a pure
     *    texture convolution, not a composite — direct overwrite).
     * 3. Vertical blur, [glowFboB] → whichever framebuffer is CURRENTLY
     *    bound (the real target — background/scene already drawn into it),
     *    blending ON but with the blend function switched to premultiplied
     *    (GL_ONE, GL_ONE_MINUS_SRC_ALPHA) for this ONE draw call, then
     *    restored to the standard (GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
     *    used everywhere else in this class. Using the standard blend
     *    function here would double-apply the alpha darkening already
     *    baked into the premultiplied source, since it would multiply
     *    already-premultiplied RGB by alpha a second time.
     * The crisp (non-blurred) shape is drawn separately, on top, by the
     * caller — see [drawFigureFrame]'s overlay loop.
     */
    private fun drawGlowShape(overlay: GlesFigureFrame.OverlayShapeDraw, canvasW: Int, canvasH: Int, w: Float, h: Float) {
        val fbos = ensureGlowFbos(canvasW, canvasH)
        val stepPx = (overlay.glowRadiusPx / 4f).coerceAtLeast(0.1f)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos.fboA)
        GLES20.glViewport(0, 0, canvasW, canvasH)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        drawOverlayCommands(overlay.commands, w, h, colorOverride = overlay.glowColor)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos.fboB)
        GLES20.glViewport(0, 0, canvasW, canvasH)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_BLEND)
        drawBlurPass(fbos.texA, stepPx / canvasW, 0f)
        GLES20.glEnable(GLES20.GL_BLEND)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, canvasW, canvasH)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawBlurPass(fbos.texB, 0f, stepPx / canvasH)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Canvas pixel X → GL clip X ([-1,+1], same direction). */
    private fun toClipX(px: Float, canvasW: Float) = (px / canvasW) * 2f - 1f

    /** Canvas pixel Y → GL clip Y ([-1,+1], FLIPPED — Canvas is Y-down, GL is Y-up). */
    private fun toClipY(py: Float, canvasH: Float) = 1f - (py / canvasH) * 2f

    /** Unpacks an ARGB packed int into [R,G,B,A] GL floats 0..1. */
    private fun argbToGlColor(argb: Int): FloatArray {
        val a = ((argb shr 24) and 0xFF) / 255f
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr  8) and 0xFF) / 255f
        val b = ( argb         and 0xFF) / 255f
        return floatArrayOf(r, g, b, a)
    }

    /**
     * Returns [vertexBuf], growing it first if [floats] exceeds its current
     * capacity. Safe to reuse synchronously across sequential draw calls —
     * client-array `glDrawArrays` (no bound `GL_ARRAY_BUFFER`, which is the
     * case throughout this class) is specified to read the data synchronously
     * within the call, so overwriting this buffer for the next shape after a
     * draw call returns cannot corrupt the previous one.
     */
    private fun getVertexBuffer(floats: Int): FloatBuffer {
        if (vertexBuf.capacity() < floats) vertexBuf = allocFloatBuffer(floats * 2)
        vertexBuf.clear()
        return vertexBuf
    }
}

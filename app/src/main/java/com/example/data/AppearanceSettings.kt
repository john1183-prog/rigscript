package com.example.data

import kotlinx.serialization.Serializable

/**
 * Controls how the stick figure looks. Stored per-project so each video can
 * have its own colour scheme, stroke weight, and character scale.
 *
 * Colors are stored as ARGB Long (0xAARRGGBB) for easy JSON round-tripping.
 */
@Serializable
data class AppearanceSettings(
    // ── Figure colours ────────────────────────────────────────────────────────
    /** Main bone / limb colour. Default: pure blue. */
    val boneColor: Long = 0xFF0000FFL,
    /** Head fill colour. */
    val headColor: Long = 0xFF0000FFL,
    /** Joint dot colour. */
    val jointColor: Long = 0xFF0000FFL,

    // ── Stroke & size ─────────────────────────────────────────────────────────
    /** Bone stroke width as a fraction of min(canvasW, canvasH). */
    val boneStrokeNormalized: Float = 0.06f,
    /** Joint circle radius as a fraction of min(canvasW, canvasH). */
    val jointRadiusNormalized: Float = 0.010f,
    /** Whether to draw joint dots at all. */
    val showJoints: Boolean = false,
    /** Whether to draw joint dots in exported video. */
    val showJointsOnExport: Boolean = false,

    // ── Canvas / scene ────────────────────────────────────────────────────────
    /** Background colour for preview canvas. Also the gradient's top stop when backgroundStyle == "gradient". */
    val previewBgColor: Long = 0xFF1A1A2EL,
    /** Background colour in exported video. 0x00000000 = transparent (WebM only). */
    val exportBgColor: Long = 0xFF1A1A2EL,
    /** Overlay grid for spatial reference. */
    val showGrid: Boolean = false,
    val gridColor: Long = 0x22FFFFFFL,
    /** "solid" | "gradient" — gradient blends from the bg color (top) to backgroundGradientColor (bottom). */
    val backgroundStyle: String = "solid",
    /** Gradient bottom stop. Only used when backgroundStyle == "gradient". */
    val backgroundGradientColor: Long = 0xFF0A0A14L,
    /** Optional horizontal ground line for scene composition — gives exports a sense of "place" instead of a floating figure. */
    val showGroundLine: Boolean = false,
    val groundLineColor: Long = 0x33FFFFFFL,
    /** Ground line Y position as a fraction of canvas height. */
    val groundLineYFraction: Float = 0.82f,

    // ── Mouth (audio-reactive) ────────────────────────────────────────────────
    /** Whether to draw the amplitude/shape-driven mouth on the head circle. */
    val showMouth: Boolean = true,
    /** Mouth fill colour. Dark so it reads as an open/closed shape. */
    val mouthColor: Long = 0xFF0D0D14L,

    // ── Eyes / eyebrows (V2) ──────────────────────────────────────────────────
    /** Whether to draw eyes on the head circle. Eyes blink automatically and react to ScriptEvent.expression. */
    val showEyes: Boolean = true,
    val eyeColor: Long = 0xFF0D0D14L,
    /** Eyebrows are synthetic lines, only drawn for WORRIED/ANGRY expressions — see Expression.kt. */
    val eyebrowColor: Long = 0xFF0D0D14L,

    // ── Transform ─────────────────────────────────────────────────────────────
    /** Overall character scale multiplier (1.0 = default). */
    val characterScale: Float = 1.0f,
    /** Head circle radius multiplier, independent of [characterScale] — lets a stylised bigger/smaller head ratio without rescaling the whole body. 1.0 = default (headNormalizedRadius as authored on the bone). */
    val headScaleMultiplier: Float = 1.5f,
    /**
     * How far the head sits above the torso tip, as a multiplier on the
     * head bone's own authored length — DISTINCT from [headScaleMultiplier],
     * which controls head SIZE, not POSITION. Both the head and the arms
     * share the same parent point (the torso tip); the head bone's raw
     * authored length (0.05) plus [headScaleMultiplier]'s enlarged radius
     * (0.048 * 1.5 by default) meant the bottom of the head circle sat
     * almost exactly at the shoulder line, visually covering the mouth —
     * a real reported issue. 1.0 = the bone's raw authored length (the old,
     * too-tight default); the default here is deliberately higher.
     */
    val neckLengthMultiplier: Float = 1.6f,
    /** WP5.2: draw a hand (filled circle in the bone colour) at each wrist. Off by default; never changes an existing look. */
    val showHands: Boolean = false,
    /** WP5.2: draw a foot (a short line toward the toe) at each ankle. Off by default. */
    val showFeet: Boolean = false,
    /** WP5.2: hand radius as a fraction of the figure scale dimension (the bone stroke is 0.06 wide, so 0.045 reads as a hand). */
    val handRadiusNormalized: Float = 0.045f,
    /** WP5.2: foot length (ankle to toe) as a fraction of the figure scale dimension. */
    val footLengthNormalized: Float = 0.07f,
    /** Root anchor as fraction of canvas width (0..1). */
    val rootAnchorX: Float = 0.50f,
    /** Root anchor as fraction of canvas height (0..1). */
    val rootAnchorY: Float = 0.52f,

    // ── Eyes — position & shape (V2) ─────────────────────────────────────────
    /** How far apart the two eyes sit, as a fraction of the head radius. Was a fixed 0.34, which read as too close together for a bigger/thicker head style. */
    val eyeSpacingNormalized: Float = 0.34f,
    /**
     * How far the eyes sit from the head's center toward the neck, as a
     * fraction of the head radius (same head-tip/neck-axis technique the
     * mouth also uses). History: 0.12 -> 0.08 (per direct feedback eyes
     * read too low) -> -0.03 (this pass, per direct feedback the eyes,
     * not the mouth, needed to move — see FaceGeometry.mouth's
     * own doc comment for the mouth-position decision this pairs with).
     * NEGATIVE is intentional, not a typo: it places the eye anchor
     * slightly on the head-TIP side of the head's own center point,
     * rather than toward the neck. Sized to a specific target, not
     * guessed: cleared the empirically-observed mouth height from a real
     * narration clip (~18.5px half-height at that moment's amplitude) by
     * ~3.6px, and the theoretical worst case — WIDE mouth shape at full
     * 100% amplitude, the largest the mouth can ever get — by ~0.2px
     * (effectively zero overlap even at that rare extreme, vs. -11 to
     * -15px of actual overlap at the previous 0.08). New projects only —
     * existing projects keep whatever value they already have saved.
     */
    val eyeVerticalOffsetNormalized: Float = -0.03f,
    /** Eye height-to-width ratio at full openness (blinking still flattens toward a thin line regardless of this setting). 1.0 = perfectly round. The reference look this was built toward has genuinely oval eyes, but exactly how oval is a matter of taste — hence adjustable rather than hardcoded. */
    val eyeAspectRatio: Float = 1.2f,

    // ── Captions (V2) ─────────────────────────────────────────────────────────
    /** Text size for captions as a fraction of canvas height. */
    val captionTextSizeFraction: Float = 0.045f,
    /** Maximum width of the caption text block as a fraction of canvas width. */
    val captionMaxWidthFraction: Float = 0.88f,
    /** Distance from the bottom of the canvas to the bottom of the caption box as a fraction of canvas height. */
    val captionBottomMarginFraction: Float = 0.06f,
    /** Inner padding around caption text inside the backdrop box as a fraction of canvas height. */
    val captionPaddingFraction: Float = 0.02f,
    /** Background colour for the caption backdrop box (ARGB Long). Default: semi-opaque black (0x99000000L). */
    val captionBgColor: Long = 0x99000000L,
    /** Text colour for captions (ARGB Long). Default: white (0xFFFFFFFFL). */
    val captionTextColor: Long = 0xFFFFFFFFL,
    /** Maximum number of rendered caption lines. 0 = unlimited. */
    val captionMaxLines: Int = 0,
    /**
     * Tallest the whole caption box (text plus padding) may be, as a fraction of canvas height (WP1.4 / R11).
     * A longer caption first shrinks, then loses lines (the last one is ellipsized), so it cannot cover most of the
     * screen. 1 or more removes the cap. Default 0.5; normal one-to-three-line captions are far below it.
     */
    val captionMaxHeightFraction: Float = 0.5f,

    // ── Acting (V2 campaign, WP2.1) ───────────────────────────────────────────
    /**
     * How strongly the engine applies acting Craft (per-joint timing, expression blending, gaze, mouth smoothing, mood
     * idles): "OFF" | "SUBTLE" | "NORMAL" | "BOLD". Default "NORMAL" (John, 2026-10-09). Stored as a string so a project saved
     * by any build decodes; an unknown value is read as NORMAL (see ActingIntensity.parse). "OFF" gives the legacy motion
     * bit for bit. Direction (the script's own `act` and `emote` fields, WP2.5) is not affected by this setting.
     */
    val actingIntensity: String = "NORMAL",

    /** NATURAL (redrawn poses, grounded feet, head over the upper arms) or CLASSIC (as before). See engine.FigureStyle. */
    val figureStyle: String = "NATURAL",

    /** Feet on a figure that walks or turns (a walk's own "feet" overrides it). Standing figures without walks follow [showFeet]. */
    val walkFeet: Boolean = true
)

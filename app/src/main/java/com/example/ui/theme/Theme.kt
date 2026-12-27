package com.example.ui.theme

import android.app.Activity
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.example.data.ThemeSettings
import com.example.engine.doc.ThemeSpec

// ── Typography ────────────────────────────────────────────────────────────────

val RigScriptTypography = Typography(
    headlineMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold,   fontSize = 22.sp),
    titleLarge     = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
    titleMedium    = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 16.sp),
    bodyMedium     = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 14.sp),
    bodySmall      = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 12.sp),
    labelSmall     = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 11.sp)
)

// ── Theme composable ──────────────────────────────────────────────────────────

private fun scheme(p: ThemeSpec.Palette): ColorScheme {
    val plain = if (p.dark) darkColorScheme() else lightColorScheme()
    val own = plain.copy(
        primary          = Color(p.primary),
        onPrimary        = Color(p.onPrimary),
        secondary        = Color(p.secondary),
        background       = Color(p.background),
        surface          = Color(p.surface),
        surfaceVariant   = Color(p.surfaceVariant),
        onBackground     = Color(p.onBackground),
        onSurface        = Color(p.onSurface),
        outline          = Color(p.outline),
        error            = Color(p.error)
    )
    val c = p.container ?: return own
    return own.copy(
        primaryContainer     = Color(c),
        onPrimaryContainer   = Color(p.onBackground),
        secondaryContainer   = Color(c),
        onSecondaryContainer = Color(p.onBackground)
    )
}

/** The app's look, from the document's `app.theme` (V3, J3). */
@Composable
fun RigScriptTheme(theme: ThemeSettings = ThemeSettings(), content: @Composable () -> Unit) {
    val palette = remember(theme) { ThemeSpec.resolve(theme) }
    val colors = remember(palette) { scheme(palette) }

    // the system bars' icons must stand out against the app's own background, not the phone's theme
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !palette.dark
        bars.isAppearanceLightNavigationBars = !palette.dark
    }

    // at normal spacing the system's own density object is passed on, which keeps its font scaling as it is
    val system = LocalDensity.current
    val density = remember(system, palette.scale) {
        if (palette.scale == 1f) system else Density(system.density * palette.scale, system.fontScale)
    }

    MaterialTheme(colorScheme = colors, typography = RigScriptTypography) {
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }
}

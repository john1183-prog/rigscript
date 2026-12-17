package com.example.data

import kotlinx.serialization.Serializable

/**
 * App-wide settings that belong to no project (V3, J3). They are the document's `app` section, so the AI and the in-app controls can
 * change the look of the app itself the same way they change a project. Like [AmplitudeSettings] they are stored with the other
 * app-wide settings (shared preferences), not inside a project.
 *
 * Every default is today's look: an app that never touches these fields looks exactly as before. Nothing reads them yet; the screens
 * start following them in Phase L2.
 */
@Serializable
data class AppSettings(
    val theme: ThemeSettings = ThemeSettings()
)

/** How the app's own screens look. An unknown text value reads as its default (closed vocabulary, I4). */
@Serializable
data class ThemeSettings(
    /** The accent colour as an ARGB Long. Default: the cool blue the app has always used. */
    val accent: Long = 0xFF4D9FFFL,
    /** "dark" or "light". Default "dark" (the only scheme the app has had). */
    val mode: String = "dark",
    /** Spacing of the app's own screens: "compact", "normal" or "roomy". Default "normal" is today's spacing. */
    val density: String = "normal"
)

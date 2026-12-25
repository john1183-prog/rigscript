package com.example.data

import kotlinx.serialization.Serializable

/**
 * One picture or sound the user imported into this project (L4.4). The app writes these; the script places them by [id]
 * with an overlay layer of `type: "media"`. The file is a copy inside the project's own folder, so the original is never
 * touched. In the document the whole list is read-only for text and AI edits.
 */
@Serializable
data class MediaItem(
    val id: String = "",
    /** "image" or "audio". */
    val kind: String = MediaItem.IMAGE,
    /** The name of the file it came from. */
    val name: String = "",
    val filePath: String = "",
    /** Pixels, after the camera's rotation flag is applied; 0 for a sound. */
    val width: Int = 0,
    val height: Int = 0,
    /** Seconds; 0 for a picture. */
    val durationSec: Float = 0f
) {
    companion object {
        const val IMAGE = "image"
        const val AUDIO = "audio"
    }
}

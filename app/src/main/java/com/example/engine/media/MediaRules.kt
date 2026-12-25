package com.example.engine.media

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.Finding
import com.example.engine.Severity

/** What the validator says about `media` layers (L4.4). Pure; [fileMissing] is the only look at the disk. */
object MediaRules {
    private const val LISTED = 8

    fun findings(
        layers: List<OverlayLayer>, library: List<MediaItem>,
        fileMissing: (String) -> Boolean = { it.isNotEmpty() && !java.io.File(it).isFile }
    ): List<Finding> {
        val placed = layers.filter { it.type == "media" }
        if (placed.isEmpty()) return emptyList()
        val byId = library.associateBy { it.id }
        val out = ArrayList<Finding>()
        fun warn(message: String, hint: String) { out += Finding("media", Severity.WARNING, message, hint) }
        fun names(bad: List<OverlayLayer>) =
            bad.take(LISTED).joinToString { it.id.ifBlank { "@${it.startSec}s" } } +
                if (bad.size > LISTED) " and ${bad.size - LISTED} more" else ""

        val unknown = placed.filter { byId[it.media] == null }
        if (unknown.isNotEmpty()) {
            val have = library.joinToString { it.id }.ifEmpty { "none yet: import a picture or a sound in the Media tab" }
            warn("Media layer(s) whose media id is not in this project: ${names(unknown)}",
                "Set media to one of the imported ids ($have), or remove the layer.")
        }
        val gone = placed.mapNotNull { byId[it.media] }.distinct().filter { fileMissing(it.filePath) }
        if (gone.isNotEmpty()) warn("Imported media file(s) missing from this device: ${gone.take(LISTED).joinToString { it.id }}",
            "Import the file again in the Media tab.")
        val badFit = placed.filter { byId[it.media]?.kind == MediaItem.IMAGE && it.fit !in MediaGeometry.FITS }
        if (badFit.isNotEmpty()) warn("Unknown media fit, treated as contain: ${names(badFit)}",
            "Use one of these for fit: ${MediaGeometry.FITS.joinToString()}.")
        val past = placed.filter {
            val item = byId[it.media]
            item != null && item.kind == MediaItem.AUDIO && item.durationSec > 0f && it.trimSec >= item.durationSec
        }
        if (past.isNotEmpty()) warn("Media layer(s) whose trimSec is at or past the end of the sound, so nothing plays: ${names(past)}",
            "Make trimSec smaller than the sound's length.")
        return out
    }
}

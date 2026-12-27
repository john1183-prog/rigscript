package com.example.engine.media

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.Finding
import com.example.engine.Severity

/** What the validator says about `media` layers (L4.4). Pure; [fileMissing] is the only look at the disk. */
object MediaRules {
    private const val LISTED = 8

    /** Video decoders kept open at once (a performance guard: more videos still show, but export crawls). */
    const val MAX_VIDEOS_AT_ONCE = 4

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
            val have = library.joinToString { it.id }.ifEmpty { "none yet: import a picture, a sound or a video in the Media tab" }
            warn("Media layer(s) whose media id is not in this project: ${names(unknown)}",
                "Set media to one of the imported ids ($have), or remove the layer.")
        }
        val gone = placed.mapNotNull { byId[it.media] }.distinct().filter { fileMissing(it.filePath) }
        if (gone.isNotEmpty()) warn("Imported media file(s) missing from this device: ${gone.take(LISTED).joinToString { it.id }}",
            "Import the file again in the Media tab.")
        val badFit = placed.filter { byId[it.media]?.kind.let { k -> k == MediaItem.IMAGE || k == MediaItem.VIDEO } &&
            it.fit !in MediaGeometry.FITS }
        if (badFit.isNotEmpty()) warn("Unknown media fit, treated as contain: ${names(badFit)}",
            "Use one of these for fit: ${MediaGeometry.FITS.joinToString()}.")
        val past = placed.filter {
            val item = byId[it.media]
            item != null && item.kind != MediaItem.IMAGE && item.durationSec > 0f && it.trimSec >= item.durationSec
        }
        if (past.isNotEmpty()) warn(
            "Media layer(s) whose trimSec is at or past the end of the file, so nothing plays (a video holds its last frame): ${names(past)}",
            "Make trimSec smaller than the file's length.")
        val odd = placed.filter { !(it.speed >= SoundShaping.MIN_SPEED && it.speed <= SoundShaping.MAX_SPEED) }
        if (odd.isNotEmpty()) warn("Media speed outside 0.25 to 4, limited to it: ${names(odd)}", "Use a speed from 0.25 to 4.")
        val backwards = placed.filter { it.reverse && byId[it.media]?.kind == MediaItem.VIDEO }
        if (backwards.isNotEmpty()) warn("reverse does not work on video, ignored: ${names(backwards)}",
            "Remove reverse; it is for imported sounds.")
        val unknownDrive = placed.filter { it.drives !in SoundDrive.CHOICES }
        if (unknownDrive.isNotEmpty()) warn("Unknown media drives value, the sound moves nothing: ${names(unknownDrive)}",
            "Use one of these for drives: ${SoundDrive.CHOICES.joinToString()}.")
        val silent = placed.filter {
            val item = byId[it.media]
            item != null && it.drives != SoundDrive.NONE && it.drives in SoundDrive.CHOICES &&
                !(item.kind == MediaItem.AUDIO || (item.kind == MediaItem.VIDEO && item.hasSound))
        }
        if (silent.isNotEmpty()) warn("drives needs a sound; pictures and silent videos move nothing: ${names(silent)}",
            "Remove drives, or put it on an imported sound or a video with sound.")
        val crowd = videosAtOnce(placed.filter { byId[it.media]?.kind == MediaItem.VIDEO })
        if (crowd > MAX_VIDEOS_AT_ONCE) warn("$crowd videos play at the same time, which makes preview and export very slow",
            "Keep at most $MAX_VIDEOS_AT_ONCE videos on screen at once.")
        return out
    }

    /** The most different video streams (file, start, trim) on screen at one moment. */
    fun videosAtOnce(videos: List<OverlayLayer>): Int {
        val streams = videos.filter { it.endSec > it.startSec }.distinctBy { listOf(it.media, it.startSec, it.trimSec, it.endSec, it.speed) }
        // ends sort before starts at the same moment: one clip following another is not two at once
        val edges = streams.flatMap { listOf(it.startSec to 1, it.endSec to -1) }.sortedWith(compareBy({ it.first }, { it.second }))
        var now = 0
        var most = 0
        for ((_, step) in edges) { now += step; if (now > most) most = now }
        return most
    }
}

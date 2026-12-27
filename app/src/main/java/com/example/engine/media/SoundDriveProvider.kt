package com.example.engine.media

import android.util.Log
import com.example.data.ProjectDef
import com.example.engine.AudioMixer
import com.example.engine.AudioReactions
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Decodes and analyses the imported sounds of a project that drive something (L4.7b, [SoundDrive]); the last result is kept
 * while the placements and files stay the same, so an export after the preview does not analyse twice. A project with no
 * driving sound costs nothing. A file that cannot be decoded drives nothing (the export's own mix warns about it).
 */
object SoundDriveProvider {
    private const val TAG = "SoundDrive"

    private var lastKey: Any? = null
    private var last: SoundDrive.Result? = null

    /** The sounds of [project] that would be analysed: cheap, and equal while nothing that matters changed. */
    fun wanted(project: ProjectDef): List<MediaSound> {
        val layers = project.script.overlayLayers
        if (layers.none { it.type == "media" && it.drives != SoundDrive.NONE }) return emptyList()
        return SoundDrive.wanted(MediaCues.plan(layers, project.media), AudioReactions.sourcesUsed(project.script))
    }

    /** Blocks while analysing (it switches itself off the main thread). Never throws except for a cancellation. */
    suspend fun ensureOrNull(project: ProjectDef): SoundDrive.Result? = withContext(Dispatchers.Default) {
        try {
            val sounds = wanted(project)
            if (sounds.isEmpty()) return@withContext null
            val used = AudioReactions.sourcesUsed(project.script)
            val key = listOf(sounds, used, sounds.map { s -> File(s.path).let { it.length() to it.lastModified() } })
            synchronized(this@SoundDriveProvider) { if (key == lastKey) return@withContext last }
            val active = { isActive }
            val decoded = HashMap<String, ShortArray?>()
            var unreadable = false
            val result = SoundDrive.analyze(sounds, AudioMixer.MIX_SAMPLE_RATE, used) { path ->
                if (path !in decoded) decoded[path] = try {
                    AudioMixer.decodeForMix(path, active)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "cannot decode $path: ${e.message}")
                    unreadable = true
                    null
                }
                decoded[path]
            }
            // a failed decode may work next time, so it is not remembered
            if (!unreadable) synchronized(this@SoundDriveProvider) { lastKey = key; last = result }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "analysis failed: ${e.message}")
            null
        }
    }
}

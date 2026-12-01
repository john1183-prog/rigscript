package com.example.engine

import android.content.Context
import android.util.Log
import com.example.data.ProjectDef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Finds or builds the [AudioReactSource] of a project (WP3.7). Lazy: nothing is analysed unless a layer has a usable `audioReact`
 * entry ([AudioReactions.sourcesUsed]); then the narration (and, for `source: "music"`, the background music) is read from its cache
 * file, or decoded and analysed once and cached ([BandStore]), and kept in memory for the process. The exporters call [ensure] and so
 * WAIT for the analysis; the preview calls it from a coroutine and shows no reaction until it returns. A missing audio file, a decoder
 * failure or a corrupt cache gives no source for that audio (its layers do not react) and never an exception. Android code: CI
 * compiles it, nothing on the JVM runs it (NOT DEVICE-TESTED).
 */
object BandProvider {
    private const val TAG = "BandProvider"
    private val memory = HashMap<String, BandTrack>()

    /** The source for [project], or null when no layer reacts or no audio could be analysed. Blocks while analysing: call it off the main thread (it switches itself to Default). */
    suspend fun ensure(context: Context, project: ProjectDef): AudioReactSource? = withContext(Dispatchers.Default) {
        val used = AudioReactions.sourcesUsed(project.script.overlayLayers)
        if (used.isEmpty()) return@withContext null
        val active = { isActive }
        val narration = if (AudioReactSource.NARRATION in used)
            track(project.audioFilePath, BandStore.narrationFile(context, project.id), active) else null
        val music = if (AudioReactSource.MUSIC in used)
            track(project.backgroundMusic.musicFilePath, BandStore.musicFile(context, project.id), active) else null
        if (narration == null && music == null) null else BandSources(narration, music, project.backgroundMusic.loop)
    }

    /** Like [ensure] but never throws (a cancellation still propagates): any other failure reads as "no source". */
    suspend fun ensureOrNull(context: Context, project: ProjectDef): AudioReactSource? =
        try {
            ensure(context, project)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Band analysis failed: ${e.message}")
            null
        }

    private fun track(audioPath: String?, cache: File, stillActive: () -> Boolean): BandTrack? {
        if (audioPath.isNullOrBlank()) return null
        val src = File(audioPath)
        if (!src.exists()) return null
        val stamp = BandFormat.stampOf(audioPath, src.length(), src.lastModified())
        val key = cache.absolutePath
        synchronized(memory) { memory[key]?.takeIf { it.data.stamp == stamp }?.let { return it } }
        val data = BandStore.read(cache, stamp) ?: run {
            val fresh = try {
                BandDecoder.analyze(audioPath, stamp, stillActive)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Could not analyse $audioPath: ${e.message}")
                null
            }
            if (fresh != null) BandStore.write(cache, fresh)
            fresh
        } ?: return null
        val built = BandTrack(data)
        synchronized(memory) { memory[key] = built }
        return built
    }
}

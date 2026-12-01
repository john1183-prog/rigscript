package com.example.engine

import android.content.Context
import java.io.File

/**
 * On-disk cache of the analysed audio bands (WP3.7), next to the envelope files under `filesDir/envelopes/`: one file for the
 * project's narration and one for its background music (see [BandFormat]). A file belongs to an audio file by its stamp (path, size
 * and modification time), so a re-imported narration or a replaced music file is told from a current cache and analysed again. A
 * missing, unreadable or stale file reads as null, never as an error; writing is best effort (a failed write only costs a new analysis).
 */
object BandStore {
    private fun dir(context: Context): File = File(context.filesDir, "envelopes").also { it.mkdirs() }

    fun narrationFile(context: Context, projectId: String): File = File(dir(context), "${projectId}_bands.bin")

    fun musicFile(context: Context, projectId: String): File = File(dir(context), "${projectId}_musicbands.bin")

    /** The stored bands of [file] when it exists, decodes and carries [stamp]; null otherwise. */
    fun read(file: File, stamp: Long): BandData? {
        if (!file.exists()) return null
        val data = BandFormat.decode(runCatching { file.readBytes() }.getOrNull()) ?: return null
        return if (data.stamp == stamp) data else null
    }

    /** Writes through a temporary file so a crash never leaves half a file behind (a half file would fail [BandFormat.decode] anyway). */
    fun write(file: File, data: BandData) {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(BandFormat.encode(data))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** Removes both band files of a project (when the project or its audio goes away). */
    fun deleteFor(context: Context, projectId: String) {
        runCatching { narrationFile(context, projectId).delete() }
        runCatching { musicFile(context, projectId).delete() }
    }
}

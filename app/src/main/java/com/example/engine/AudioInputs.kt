package com.example.engine

import android.content.Context
import com.example.data.ProjectDef
import com.example.engine.media.SoundDriveProvider

/** What the exporters and the review sheet hear: the narration's stored envelope, the band analysis, and driving sounds on top. */
class AudioInputs(val envelope: FloatArray, val mouthShapes: IntArray, val bands: AudioReactSource?) {
    companion object {
        /** Waits for any analysis still to be done; a missing or unreadable source is silent. */
        @Suppress("DEPRECATION")
        suspend fun load(context: Context, project: ProjectDef): AudioInputs {
            // the binary envelope files first; the inline lists are for projects saved before they existed
            val narration = EnvelopeStore.readAmplitudeWithFallback(project.amplitudeEnvelopePath, project.amplitudeEnvelope)
            val shapes = EnvelopeStore.readMouthShapesWithFallback(project.mouthShapeEnvelopePath, project.mouthShapeEnvelope)
            val bands = BandProvider.ensureOrNull(context, project)
            val drive = SoundDriveProvider.ensureOrNull(project)
                ?: return AudioInputs(narration, shapes, bands)
            val (envelope, mouth) = drive.merge(narration, shapes)
            return AudioInputs(envelope, mouth, drive.wrap(bands))
        }
    }
}

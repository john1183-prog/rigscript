package com.example.db

import androidx.room.withTransaction
import com.example.data.AppJson
import com.example.data.PoseDef
import com.example.data.ProjectDef
import com.example.engine.ChunkedText
import com.example.engine.StickFigureRig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class AppRepository(private val db: AppDatabase) {

    // E1: Use shared AppJson.storage instead of a private Json instance.
    private val json get() = AppJson.storage

    // ── Projects ──────────────────────────────────────────────────────────────

    /**
     * E4: Lightweight summary flow for the home screen — reads only the
     * pre-extracted name/date columns, never the full projectJson blob.
     */
    fun observeProjectSummaries(): Flow<List<ProjectSummary>> =
        db.projectDao().observeAllSummaries()

    /**
     * The whole project. Its JSON is read in slices (see [ChunkedText]) inside one transaction, so a save running at the same
     * time cannot mix two versions, and it is decoded off the caller's thread (a big one takes seconds).
     */
    suspend fun getProject(id: String): ProjectDef? {
        val text = db.withTransaction {
            val length = db.projectDao().jsonLength(id) ?: return@withTransaction null
            ChunkedText.read(length) { start, count -> db.projectDao().jsonSlice(id, start, count) }
        } ?: return null
        return withContext(Dispatchers.Default) { runCatching { json.decodeFromString<ProjectDef>(text) }.getOrNull() }
    }

    /** Saves [project] and returns the modification stamp it was saved with (the undo history kept beside it carries the same stamp). */
    suspend fun saveProject(project: ProjectDef): Long {
        val updated = project.copy(lastModifiedMs = System.currentTimeMillis())
        db.projectDao().upsert(
            ProjectEntity(
                id             = updated.id,
                projectName    = updated.projectName,
                lastModifiedMs = updated.lastModifiedMs,
                projectJson    = json.encodeToString(updated)
            )
        )
        return updated.lastModifiedMs
    }

    suspend fun deleteProject(id: String) = db.projectDao().deleteById(id)

    // ── Poses ─────────────────────────────────────────────────────────────────

    fun observePoses(): Flow<List<PoseDef>> =
        db.poseDao().observeAll().map { list ->
            list.mapNotNull { entity ->
                runCatching { json.decodeFromString<PoseDef>(entity.poseJson) }.getOrNull()
            }
        }

    suspend fun getPose(id: String): PoseDef? {
        return db.poseDao().getById(id)
            ?.let { runCatching { json.decodeFromString<PoseDef>(it.poseJson) }.getOrNull() }
            ?: StickFigureRig.BUILT_IN_POSE_INDEX[id]
    }

    suspend fun savePose(pose: PoseDef) {
        db.poseDao().upsert(
            PoseEntity(
                id        = pose.id,
                name      = pose.name,
                category  = pose.category,
                isBuiltIn = pose.isBuiltIn,
                poseJson  = json.encodeToString(pose)
            )
        )
    }

    suspend fun deleteCustomPose(id: String) = db.poseDao().deleteCustom(id)

    // ── Appearance presets ───────────────────────────────────────────────────

    fun observeAppearancePresets(): Flow<List<com.example.data.AppearancePreset>> =
        db.appearancePresetDao().observeAll().map { list ->
            list.mapNotNull { entity ->
                runCatching {
                    com.example.data.AppearancePreset(
                        id = entity.id, name = entity.name, createdAtMs = entity.createdAtMs,
                        appearance = json.decodeFromString(entity.appearanceJson)
                    )
                }.getOrNull()
            }
        }

    suspend fun saveAppearancePreset(preset: com.example.data.AppearancePreset) {
        db.appearancePresetDao().upsert(
            AppearancePresetEntity(
                id             = preset.id,
                name           = preset.name,
                createdAtMs    = preset.createdAtMs,
                appearanceJson = json.encodeToString(preset.appearance)
            )
        )
    }

    suspend fun deleteAppearancePreset(id: String) = db.appearancePresetDao().deleteById(id)
}

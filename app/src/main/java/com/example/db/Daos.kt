package com.example.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Lightweight project card data for the home screen.
 * Reads ONLY the pre-extracted columns — never touches [ProjectEntity.projectJson].
 * For a project with a 7.5-min audio file, this avoids decoding ~200KB of JSON
 * (amplitude envelope + script) just to display the project name and date.
 */
data class ProjectSummary(
    val id: String,
    val projectName: String,
    val lastModifiedMs: Long
)

@Dao
interface ProjectDao {

    /** E4: Home screen — reads only the pre-extracted name/date columns, zero JSON parsing. */
    @Query("SELECT id, projectName, lastModifiedMs FROM projects ORDER BY lastModifiedMs DESC")
    fun observeAllSummaries(): Flow<List<ProjectSummary>>

    /** The length of a project's JSON in characters; null when there is no such project. */
    @Query("SELECT length(projectJson) FROM projects WHERE id = :id")
    suspend fun jsonLength(id: String): Int?

    /** A slice of a project's JSON (L3.3): a whole big row does not fit Android's cursor window. [start] is 1-based. */
    @Query("SELECT substr(projectJson, :start, :count) FROM projects WHERE id = :id")
    suspend fun jsonSlice(id: String, start: Int, count: Int): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM projects")
    suspend fun count(): Int
}

@Dao
interface PoseDao {

    @Query("SELECT * FROM poses ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<PoseEntity>>

    @Query("SELECT * FROM poses WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PoseEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)   // IGNORE so built-ins aren't overwritten
    suspend fun insertIfAbsent(entity: PoseEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PoseEntity)

    @Query("DELETE FROM poses WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustom(id: String)

    @Query("SELECT COUNT(*) FROM poses WHERE isBuiltIn = 1")
    suspend fun builtInCount(): Int
}

@Dao
interface AppearancePresetDao {

    @Query("SELECT * FROM appearance_presets ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<AppearancePresetEntity>>

    @Query("SELECT * FROM appearance_presets WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AppearancePresetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AppearancePresetEntity)

    @Query("DELETE FROM appearance_presets WHERE id = :id")
    suspend fun deleteById(id: String)
}

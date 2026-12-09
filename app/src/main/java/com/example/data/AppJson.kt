package com.example.data

import kotlinx.serialization.json.Json

/**
 * Shared [Json] instances. Previously each of AppDatabase, AppRepository, and
 * MainViewModel created their own identical Json{} objects — three separate
 * caches and three sets of class-descriptor lookups for the same config.
 */
object AppJson {
    /** Compact — used for all database reads/writes. */
    val storage = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** Pretty-printed — used only for the script text editor display. */
    val pretty  = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    /**
     * Pretty-printed WITHOUT the fields that equal their default: the editor text of a big script (see EditorLimits).
     * Decoding it with [storage] gives the same script, because every field it leaves out is filled with its default.
     */
    val lean    = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }
}

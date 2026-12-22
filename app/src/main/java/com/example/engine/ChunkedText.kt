package com.example.engine

/**
 * Reads a long text in slices (V3 L3.3). Android hands a database row to the app through a cursor window of about 2 MB, so a
 * project whose JSON is larger than that saves and then cannot be read back in one query. The slices are asked for like SQLite
 * `substr`: [slice] takes a 1-based start and a count, both in characters (code points), so a pair of UTF-16 surrogates is
 * never split.
 */
object ChunkedText {
    /** Characters per slice: at most 4 bytes each in UTF-8, so a slice stays under the window whatever the text holds. */
    const val CHUNK = 400_000

    /** The whole text of [length] characters, or null when a slice is missing (the row went away). Inline, so [slice] may suspend. */
    inline fun read(length: Int, chunk: Int = CHUNK, slice: (start: Int, count: Int) -> String?): String? {
        if (length <= chunk) return slice(1, chunk)
        val out = StringBuilder(length)
        var start = 1
        while (start <= length) {
            out.append(slice(start, chunk) ?: return null)
            start += chunk
        }
        return out.toString()
    }
}

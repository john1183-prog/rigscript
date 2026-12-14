package com.example.engine

/** "Did you mean ...": the closest known name to a mistyped one (P0.5). Pure. */
object NearestName {

    /** Edits (insert, delete, replace) between [a] and [b], ignoring case. */
    fun distance(a: String, b: String): Int {
        val x = a.lowercase()
        val y = b.lowercase()
        if (x == y) return 0
        var prev = IntArray(y.length + 1) { it }
        var cur = IntArray(y.length + 1)
        for (i in 1..x.length) {
            cur[0] = i
            for (j in 1..y.length) {
                val cost = if (x[i - 1] == y[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[y.length]
    }

    /**
     * The candidate nearest to [name], or null when none is close: within max(2, half the length of [name]) edits. Ties
     * go to the smaller distance, then to the name that sorts first, so the answer is the same every time.
     */
    fun closest(name: String, candidates: Collection<String>): String? {
        if (name.isEmpty()) return null
        val limit = maxOf(2, name.length / 2)
        return candidates
            .map { it to distance(name, it) }
            .filter { it.second <= limit }
            .minWithOrNull(compareBy<Pair<String, Int>>({ it.second }, { it.first }))
            ?.first
    }
}

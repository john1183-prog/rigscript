package com.example.engine

/**
 * Pairs of time windows that overlap, found by a sweep over the start times instead of by comparing every pair (V3, L2.0). The two
 * pairwise rules of the validator (the older overlay clash rule and the text box rule) used to be nested loops: 50 million pair
 * checks for 10,000 layers, about a second in CI, whether or not anything overlapped. The sweep costs O(n log n + k) for k pairs
 * that overlap in time.
 *
 * Two windows overlap when `start[a] < end[b] && start[b] < end[a]`, exactly the test the nested loops used; a window with
 * `end <= start` can still overlap a window that contains its start, as before. Pure Kotlin, no Android.
 */
object TimePairs {

    /**
     * How many pairs one validator rule lists. A guard, not a creative limit: a script with thousands of clashing pairs is told how
     * many more there are in one line, instead of one warning (and one string) per pair.
     */
    const val MAX_LISTED = 200

    /** The first pairs found (index [first] smaller than index [second], in the order of the nested loops) and how many pairs passed in all. */
    class Found(val first: IntArray, val second: IntArray, val total: Long) {
        val size: Int get() = first.size
    }

    /**
     * The pairs `i < j` whose windows overlap and for which [keep] says true, as the nested loops `for (i) for (j in i + 1 until n)`
     * would visit them: [i] ascending, then [j] ascending. At most [limit] are returned; [Found.total] counts all of them.
     * [keep] is called with `i < j`, may be called twice for a pair, and must give the same answer each time.
     */
    fun find(start: FloatArray, end: FloatArray, limit: Int, keep: (Int, Int) -> Boolean): Found {
        require(start.size == end.size) { "start and end must have the same size" }
        require(limit >= 1) { "limit must be at least 1" }
        val n = start.size
        if (n < 2) return Found(IntArray(0), IntArray(0), 0L)
        val order = (0 until n).sortedWith(compareBy<Int>({ start[it] }, { it })).toIntArray()

        // pass 1: count every pair that passes, per smaller index, and keep the first few thousand to sort
        val bufMax = maxOf(limit * 8, 4096)
        val perFirst = IntArray(n)
        var buf = LongArray(16)
        var size = 0
        var total = 0L
        sweep(order, start, end) { x, y ->
            val i = if (x < y) x else y
            val j = if (x < y) y else x
            if (keep(i, j)) {
                total++
                perFirst[i]++
                if (size < bufMax) {
                    if (size == buf.size) buf = buf.copyOf(minOf(buf.size * 2, bufMax))
                    buf[size++] = pack(i, j)
                }
            }
        }
        if (total <= bufMax) return firstOf(buf, size, limit, total)

        // pass 2 (a huge number of pairs): only the pairs of the first indexes that can fill the limit are collected, then sorted
        var cut = 0
        var acc = 0L
        while (cut < n && acc < limit) { acc += perFirst[cut]; cut++ }
        val kept = LongArray(acc.toInt())
        var k = 0
        sweep(order, start, end) { x, y ->
            val i = if (x < y) x else y
            val j = if (x < y) y else x
            if (i < cut && keep(i, j)) kept[k++] = pack(i, j)
        }
        return firstOf(kept, k, limit, total)
    }

    private fun pack(i: Int, j: Int): Long = (i.toLong() shl 32) or j.toLong()

    private fun firstOf(pairs: LongArray, size: Int, limit: Int, total: Long): Found {
        val sorted = pairs.copyOf(size)
        sorted.sort()
        val m = minOf(size, limit)
        return Found(IntArray(m) { (sorted[it] ushr 32).toInt() }, IntArray(m) { (sorted[it] and 0xFFFFFFFFL).toInt() }, total)
    }

    /**
     * Calls [emit] once for every overlapping pair, in no particular order. The windows are visited by start time; the ones still open
     * at that time are the only candidates, and a window that ended at or before the current start overlaps nothing that starts now
     * or later, so it leaves the open list for good.
     */
    private inline fun sweep(order: IntArray, start: FloatArray, end: FloatArray, emit: (Int, Int) -> Unit) {
        var open = IntArray(16)
        var count = 0
        for (x in order) {
            val sx = start[x]
            val ex = end[x]
            var w = 0
            for (r in 0 until count) {
                val a = open[r]
                if (end[a] <= sx) continue
                open[w++] = a
                if (start[a] < ex) emit(a, x)
            }
            count = w
            if (count == open.size) open = open.copyOf(count * 2)
            open[count++] = x
        }
    }
}

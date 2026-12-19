package com.example.engine.doc

/**
 * Gives the changes of one control gesture one coalesce key (V3, C3: a slider drag is one undo step). A control reports every
 * tick of a drag as a change, with no sign of where the gesture starts or ends; so a change belongs to the running gesture of its
 * [key] base when the last change of that base was less than [quietMs] ago, and starts a new gesture otherwise.
 */
class GestureClock(private val quietMs: Long = 700L) {
    private val last = HashMap<String, Long>()
    private val count = HashMap<String, Long>()

    @Synchronized
    fun key(base: String, nowMs: Long): String {
        val previous = last[base]
        if (previous == null || nowMs - previous > quietMs || nowMs < previous) count[base] = (count[base] ?: 0L) + 1L
        last[base] = nowMs
        return base + "#" + count[base]
    }
}

package com.example

import com.example.engine.doc.J
import java.util.Random

/** Shared helpers for the document tests (V3 L1): seeded random trees that exercise escapes, unicode and number forms. */
object DocTestSupport {
    private val KEYS = listOf("a", "b", "x y", "\u00e9", "k\"q", "pose", "timeSec", "0", "")
    private val STRS = listOf("", "a", "hello world", "x\"y", "tab\there", "line\nbreak", "\u00e9\u2603", "\u0001ctl", "back\\slash", "@turn+1.5")
    private val NUMS = listOf("0", "-1", "1.5", "1e3", "2.0E-5", "4294967295", "0.06", "-0.0")

    /** A random tree no deeper than [depth] containers; the same seed always gives the same tree. */
    fun randomTree(rnd: Random, depth: Int = 4): J {
        val kind = rnd.nextInt(if (depth <= 0) 4 else 7)
        return when (kind) {
            0 -> J.Str(STRS[rnd.nextInt(STRS.size)])
            1 -> J.Num(NUMS[rnd.nextInt(NUMS.size)])
            2 -> J.Bool.of(rnd.nextBoolean())
            3 -> J.Null
            4, 5 -> {
                val m = LinkedHashMap<String, J>()
                repeat(rnd.nextInt(5)) { m[KEYS[rnd.nextInt(KEYS.size)]] = randomTree(rnd, depth - 1) }
                J.Obj(m)
            }
            else -> J.Arr(List(rnd.nextInt(5)) { randomTree(rnd, depth - 1) })
        }
    }
}

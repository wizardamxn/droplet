package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds out how often the screen really refreshes, from the time between pictures. Some phones say 60 while they show 90,
 * and then everything would move too fast.
 */
class Rhythm {

    /** What the phone says. */
    @Volatile var told = 60f

    /** Every rate that the screen can have. */
    @Volatile var rates: List<Float> = emptyList()

    private val gaps = LongArray(SIZE)
    private val sorted = LongArray(SIZE)
    private var count = 0
    @Volatile private var found = 0f

    /** The time between two pictures in a row, in nanoseconds. */
    fun add(gap: Long) {
        gaps[count++ % SIZE] = gap
        if (count % 8 != 0 || count < SIZE) return
        gaps.copyInto(sorted)
        sorted.sort()
        found = match(sorted[SIZE / 2] / 1e9f)
    }

    /** The rate that a usual gap fits, either exactly or as a whole number of refreshes. 0 if none does. */
    private fun match(gap: Float): Float {
        fun fits(rate: Float): Boolean {
            val refreshes = gap * rate
            val whole = refreshes.roundToInt().coerceAtLeast(1)
            return abs(refreshes / whole - 1f) < 0.08f
        }
        if (fits(told)) return told
        return rates.sorted().firstOrNull { fits(it) } ?: 0f
    }

    val hz: Float get() = if (found > 0f) found else told

    private companion object {
        const val SIZE = 24
    }
}

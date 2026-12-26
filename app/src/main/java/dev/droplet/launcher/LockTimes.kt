package dev.droplet.launcher

/**
 * Measures whether the lock page is ready in time, because that can only be seen on a real phone.
 * It knows nothing about Android, so it can be tested alone. [clock] is in milliseconds.
 */
class LockTimes(private val clock: () -> Long) {
    private var darkAt = 0L
    private var madeAt = 0L
    private var litAt = 0L

    /** The page was asked for and has not been seen yet. */
    @Volatile var waiting = false
        private set
    private val rounds = ArrayList<String>()

    /** The screen went dark. */
    @Synchronized fun dark() {
        darkAt = clock()
        madeAt = 0L
        litAt = 0L
        waiting = true
    }

    /** The page has everything on it, even if nobody can see it yet. */
    @Synchronized fun made() {
        if (madeAt == 0L) madeAt = clock()
    }

    @Synchronized fun lit() {
        litAt = clock()
    }

    /** The page was drawn while the screen was on. */
    @Synchronized fun seen() {
        if (!waiting || litAt == 0L || madeAt == 0L) return
        waiting = false
        rounds.add("${madeAt - darkAt}/${maxOf(clock() - litAt, 0L)}")
        if (rounds.size > 5) rounds.removeAt(0)
    }

    /** For each of the last times: how long it took to make after the screen went dark, and to be seen after it went on. */
    @Synchronized fun report(): String = if (rounds.isEmpty()) "" else "Lock page, made/seen in ms: " + rounds.joinToString(", ")
}

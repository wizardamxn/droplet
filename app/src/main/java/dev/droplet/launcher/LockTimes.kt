package dev.droplet.launcher

/**
 * Measures whether the lock page is ready in time, because that can only be seen on a real phone.
 * It knows nothing about Android, so it can be tested alone. [clock] is in milliseconds.
 */
class LockTimes(private val clock: () -> Long) {
    private var darkAt = 0L
    private var madeAt = 0L
    private var litAt = 0L
    private var openedAt = 0L
    private var calls = 0

    /** The page was asked for and has not been seen yet. */
    @Volatile var waiting = false
        private set
    private val rounds = ArrayList<String>()

    /** The screen went dark. */
    @Synchronized fun dark() {
        darkAt = clock()
        madeAt = 0L
        litAt = 0L
        openedAt = 0L
        calls = 0
        waiting = true
    }

    /** Android was asked to bring the page to the front. */
    @Synchronized fun called() {
        calls++
    }

    /** Android has begun to show the page. That can also happen before it says that the screen is on. */
    @Synchronized fun opened() {
        if (waiting && openedAt == 0L) openedAt = clock()
    }

    /** The page went away, or is only looked at, so there is nothing to measure. */
    @Synchronized fun stop() {
        waiting = false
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
        rounds.add("${madeAt - darkAt}/${maxOf(openedAt - litAt, 0L)}/${maxOf(clock() - litAt, 0L)}" + if (calls > 1) " after $calls" else "")
        if (rounds.size > 5) rounds.removeAt(0)
    }

    /** For each of the last times: when it was made after the screen went dark, and opened and seen after it went on. */
    @Synchronized fun report(): String = if (rounds.isEmpty()) "" else "Lock page, made/opened/seen in ms: " + rounds.joinToString(", ")
}

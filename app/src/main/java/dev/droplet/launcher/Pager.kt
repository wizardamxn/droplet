package dev.droplet.launcher

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Which home page is on screen, and how far a swipe has moved it. It knows nothing about Android, so it can be tested
 * alone. The finger is on one thread and the drawing on another, so every step is locked. Lengths are in dp.
 */
class Pager {

    /** Pages there are. */
    var count = 1
        @Synchronized get
        @Synchronized set(value) {
            field = value.coerceAtLeast(1)
            // A page that is just being left may be gone already.
            val leaving = moving && !held && travel.goal < field
            if (page >= field && !leaving) jump(field - 1)
        }

    var width = 1f

    /** The page on screen, or the one it was on when the swipe began. */
    @Volatile var page = 0
        private set

    /** Where the screen is, counted in pages. 0.5 is halfway between the first two. */
    @Volatile var at = 0f
        private set

    /** The height of the finger. The page bends around it. */
    @Volatile var fingerY = 0f
        private set

    @Volatile var held = false
        private set

    /** True from the first touch of a swipe until the page has come to rest. */
    @Volatile var moving = false
        private set

    private val travel = Spring(250f, 0.92f)
    private val lag = Spring(260f, 0.58f)
    private var base = 0f

    /** Where it was going when the finger caught it. */
    private var from = 0
    private var before = 0f

    /** The page it is on its way to. */
    val aim: Int @Synchronized get() = if (moving && !held) travel.goal.roundToInt() else page

    /** How far the ends of the page stay behind the finger. */
    val bend: Float get() = lag.value

    @Synchronized fun grab(y: Float) {
        from = if (moving) travel.goal.roundToInt() else page
        held = true
        moving = true
        base = at
        before = at
        fingerY = y
    }

    /** The finger moved [dx] since [grab]. */
    @Synchronized fun drag(dx: Float, y: Float) {
        if (!held) return
        val want = base - dx / width
        val last = (count - 1).toFloat()
        // Past the first and last page it follows only a little.
        at = when {
            want < 0f -> want * EDGE
            want > last -> last + (want - last) * EDGE
            else -> want
        }
        fingerY = y
    }

    /** [speed] is in dp per millisecond, positive to the right. */
    @Synchronized fun letGo(speed: Float) {
        if (!held) return
        held = false
        val goal = when {
            speed < -FLICK -> if (at > from - 0.5f) from + 1 else from
            speed > FLICK -> if (at < from + 0.5f) from - 1 else from
            else -> at.roundToInt()
        }
        go(goal.coerceIn(from - 1, from + 1), -speed.coerceIn(-5f, 5f) * 1000f / width)
    }

    /** Moves to another page by itself. */
    @Synchronized fun go(to: Int, speed: Float = 0f) {
        held = false
        moving = true
        before = at
        travel.value = at
        travel.speed = speed
        travel.goal = to.coerceIn(0, count - 1).toFloat()
    }

    @Synchronized fun jump(to: Int) {
        page = to.coerceIn(0, count - 1)
        at = page.toFloat()
        travel.jump(at)
        lag.jump(0f)
        held = false
        moving = false
    }

    /** Moves on. Returns true while another frame is needed. */
    @Synchronized fun advance(ms: Float): Boolean {
        if (!moving) return false
        var busy = held
        if (!held) {
            busy = travel.advance(ms, 0.001f)
            at = travel.value
        }
        val pace = if (ms > 0f) (at - before) * width / ms else 0f
        before = at
        lag.goal = (pace * 11f).coerceIn(-30f, 30f)
        if (lag.advance(ms, 0.35f)) busy = true
        if (!busy) {
            page = travel.goal.roundToInt().coerceIn(0, count - 1)
            at = page.toFloat()
            lag.jump(0f)
            moving = false
        }
        return busy
    }

    /** The page to the left of where the screen is, and how far it has gone past it. */
    val left: Int get() = floor(at).toInt()

    companion object {
        const val FLICK = 0.32f
        const val EDGE = 0.28f
        const val MOST = 6
    }
}

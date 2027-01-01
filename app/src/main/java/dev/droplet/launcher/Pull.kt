package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/** A value on a spring. Times are in milliseconds. */
class Spring(private val stiff: Float, damping: Float) {
    private val brake = 2f * sqrt(stiff) * damping
    var value = 0f
    var speed = 0f
    var goal = 0f

    /** Moves on. Returns true while it is still moving by more than [close]. */
    fun advance(ms: Float, close: Float): Boolean {
        var left = min(ms, 64f) / 1000f
        while (left > 0f) {
            val dt = min(left, 0.006f)
            speed += (stiff * (goal - value) - brake * speed) * dt
            value += speed * dt
            left -= dt
        }
        if (abs(goal - value) < close && abs(speed) < close * 14f) {
            jump(goal)
            return false
        }
        return true
    }

    fun jump(to: Float) {
        goal = to
        value = to
        speed = 0f
    }
}

/**
 * A page that is pulled over the home screen, with an edge like liquid. It follows the finger, and springs open or
 * closed when the finger lets go. It knows nothing about Android, so it can be tested alone. Lengths are in dp.
 */
class Pull {

    /** How far the page travels: the height or width of the screen. */
    var size = 1f

    /** How far it is out, from 0 to [size]. */
    var out = 0f
        private set

    /** Where the finger is along the edge, from 0 to 1. The edge bulges there. */
    var across = 0.5f
        private set

    var held = false
        private set

    /** Open, or on its way there. */
    var opening = false
        private set

    private val travel = Spring(230f, 0.86f)
    private val wobble = Spring(300f, 0.30f)
    private var base = 0f
    private var before = 0f
    private var pace = 0f

    /** How far the page still is from the finger after it was picked up. It catches up within a few frames. */
    private var slack = 0f
    private var fresh = false
    private var want = 0f

    val share: Float get() = (out / size).coerceIn(0f, 1f)

    /** How far the edge bulges out, or in when negative. */
    val bulge: Float get() = wobble.value

    fun grab() {
        held = true
        base = out
        before = out
        want = out
        slack = 0f
        fresh = true
        pace = 0f
    }

    /** The finger has moved [by] towards open since [grab]. */
    fun drag(by: Float, across: Float) {
        want = base + by
        if (fresh) slack = want - out
        fresh = false
        out = (want - slack).coerceIn(0f, size)
        this.across = across.coerceIn(0f, 1f)
    }

    /** [speed] is in dp per millisecond, positive towards open. */
    fun letGo(speed: Float) {
        val open = when {
            speed > FLICK -> true
            speed < -FLICK -> false
            // Whichever way it was going, a fair part of the way is enough.
            else -> want > size * if (opening) 0.72f else 0.28f
        }
        send(open, speed.coerceIn(-6f, 6f) * 1000f)
    }

    fun send(open: Boolean, speed: Float = travel.speed) {
        held = false
        opening = open
        travel.value = out
        travel.speed = speed
        travel.goal = if (open) size else 0f
    }

    fun jump(open: Boolean) {
        held = false
        opening = open
        out = if (open) size else 0f
        travel.jump(out)
        wobble.jump(0f)
        pace = 0f
    }

    /** Moves everything on. Returns true while another frame is needed. */
    fun advance(ms: Float): Boolean {
        var moving = held
        if (held) {
            slack *= exp(-ms / 45f)
            out = (want - slack).coerceIn(0f, size)
        } else {
            moving = travel.advance(ms, 0.4f)
            out = travel.value.coerceIn(0f, size)
            // Past the end nothing can be seen, so do not wait for the spring to come back.
            if (if (opening) travel.value >= size else travel.value <= 0f) {
                travel.jump(travel.goal)
                out = travel.goal
                moving = false
            }
        }
        if (!moving) {
            wobble.jump(0f)
            pace = 0f
            before = out
            return false
        }
        if (ms > 0f) pace += ((out - before) / ms - pace) * 0.35f
        before = out
        val tension = if (held) 22f * (1f - share) * min(out / 40f, 1f) else 0f
        wobble.goal = (tension + pace * 17f).coerceIn(-34f, 44f)
        wobble.advance(ms, 0.05f)
        return true
    }

    /**
     * The edge as a line of points, each as (along, out): along the edge from 0 to [length], and how far out it is there.
     * Points come as a start and then two curves of three points each.
     */
    fun edge(length: Float, into: FloatArray) {
        val middle = across * length
        val half = 150f
        val b = out + bulge
        var i = 0
        fun add(a: Float, o: Float) { into[i++] = a; into[i++] = o }
        add(middle - half, out)
        add(middle - half * 0.46f, out)
        add(middle - half * 0.42f, b)
        add(middle, b)
        add(middle + half * 0.42f, b)
        add(middle + half * 0.46f, out)
        add(middle + half, out)
    }

    companion object {
        const val EDGE = 14
        const val FLICK = 0.45f
    }
}

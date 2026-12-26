package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.hypot

/** Where a page comes from. */
enum class Side { TOP, BOTTOM, LEFT, POINT }

/**
 * Tells taps, holds, pulls and moved icons apart on the home screen.
 * It works on positions in dp and times in milliseconds only, so it can be tested alone.
 */
class HomeTouch(private val host: Host) {

    interface Host {
        /** A finger landed. True if it is on an icon. */
        fun press(x: Float, y: Float): Boolean

        /** The icon under the finger, if any, is let go without anything happening to it. */
        fun release()

        fun tap(x: Float, y: Float, onIcon: Boolean)

        /** The finger rested. Show a menu; the icon stays held in case it is moved next. */
        fun hold(x: Float, y: Float, onIcon: Boolean)

        /** The held icon moves. The first call also puts the menu away. */
        fun carry(x: Float, y: Float, first: Boolean)
        fun drop()

        /** A page starts to follow the finger. False if there is no page on that side. */
        fun pull(side: Side): Boolean
        fun pulling(by: Float, across: Float)
        fun pulled(speed: Float)

        /** The home pages start to follow the finger. False if there is no page on that side. */
        fun turn(next: Boolean): Boolean
        fun turning(by: Float, y: Float)
        fun turned(speed: Float)
    }

    private enum class Mode { NONE, WAIT, HELD, CARRY, PULL, TURN }

    private var mode = Mode.NONE
    private var side = Side.TOP
    private var onIcon = false
    private var downX = 0f
    private var downY = 0f
    private var fromX = 0f
    private var fromY = 0f
    private var lead = 0f
    private var ratio = 1f
    private var last = 0f
    private var lastTime = 0L
    private var speed = 0f

    var width = 1f
    var height = 1f

    /** True while the finger may still turn into a hold. */
    val waiting: Boolean get() = mode == Mode.WAIT

    fun down(x: Float, y: Float) {
        downX = x
        downY = y
        onIcon = host.press(x, y)
        mode = Mode.WAIT
    }

    /** The finger has rested long enough. */
    fun rested() {
        if (mode != Mode.WAIT) return
        mode = Mode.HELD
        host.hold(downX, downY, onIcon)
    }

    fun move(x: Float, y: Float, time: Long) {
        when (mode) {
            Mode.WAIT -> if (hypot(x - downX, y - downY) > SLOP) start(x, y, time)
            Mode.HELD -> if (onIcon && hypot(x - downX, y - downY) > SLOP * 1.4f) {
                mode = Mode.CARRY
                host.carry(x, y, true)
            }
            Mode.CARRY -> host.carry(x, y, false)
            Mode.PULL -> {
                val now = along(x, y)
                val dt = time - lastTime
                if (dt > 0) speed = speed * 0.35f + (now - last) / dt * 0.65f
                last = now
                lastTime = time
                host.pulling(lead + now * ratio, across(x, y))
            }
            Mode.TURN -> {
                val now = x - fromX
                val dt = time - lastTime
                if (dt > 0) speed = speed * 0.35f + (now - last) / dt * 0.65f
                last = now
                lastTime = time
                host.turning(now, y)
            }
            Mode.NONE -> {}
        }
    }

    private fun start(x: Float, y: Float, time: Long) {
        val dx = x - downX
        val dy = y - downY
        host.release()
        side = when {
            abs(dy) >= abs(dx) -> if (dy > 0f) Side.TOP else Side.BOTTOM
            dx > 0f -> Side.LEFT
            else -> Side.POINT
        }
        if ((side == Side.LEFT || side == Side.POINT) && host.turn(side == Side.POINT)) {
            mode = Mode.TURN
            fromX = x
            last = 0f
            lastTime = time
            speed = 0f
            host.turning(0f, y)
            return
        }
        if (side == Side.POINT || !host.pull(side)) {
            mode = Mode.NONE
            return
        }
        mode = Mode.PULL
        fromX = x
        fromY = y
        last = 0f
        lastTime = time
        speed = 0f
        // Close to its own edge the page sits right under the finger. Further in, it catches up a little faster.
        val gap = when (side) {
            Side.TOP -> y
            Side.BOTTOM -> height - y
            else -> x
        }
        val near = gap < 110f
        lead = if (near) gap else 0f
        ratio = if (near) 1f else 1.35f
        host.pulling(lead, across(x, y))
    }

    private fun along(x: Float, y: Float) = when (side) {
        Side.TOP -> y - fromY
        Side.BOTTOM -> fromY - y
        else -> x - fromX
    }

    private fun across(x: Float, y: Float) = if (side == Side.LEFT) y / height else x / width

    fun up(x: Float, y: Float, time: Long) {
        val was = mode
        mode = Mode.NONE
        when (was) {
            Mode.WAIT -> {
                host.release()
                host.tap(downX, downY, onIcon)
            }
            Mode.HELD -> host.release()
            Mode.CARRY -> host.drop()
            Mode.PULL -> host.pulled(if (time - lastTime > 70) 0f else speed * ratio)
            Mode.TURN -> host.turned(if (time - lastTime > 70) 0f else speed)
            Mode.NONE -> {}
        }
    }

    fun cancel() {
        val was = mode
        mode = Mode.NONE
        when (was) {
            Mode.WAIT, Mode.HELD, Mode.CARRY -> host.release()
            // Something else took the finger, so go by how far the page is.
            Mode.PULL -> host.pulled(0f)
            Mode.TURN -> host.turned(0f)
            Mode.NONE -> {}
        }
    }

    companion object {
        const val SLOP = 10f
        const val HOLD = 380L
    }
}

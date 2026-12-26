package dev.droplet.launcher

import android.graphics.Canvas
import kotlin.math.abs
import kotlin.math.exp

/** One part of a page, such as a card or a row of icons. Its own top left corner is 0,0. */
abstract class Block {
    var top = 0f
    var tall = 0f

    /** How far a swipe has pushed it sideways. */
    var slide = 0f

    /** Where it was last drawn on the page. */
    var seenX = 0f
    var seenY = 0f

    abstract fun height(width: Float): Float
    abstract fun draw(c: Canvas, width: Float)

    open fun tap(x: Float, y: Float): Boolean = false

    /** A finger rests on this point, so whatever is there can light up until [untouch]. */
    open fun touch(x: Float, y: Float) {}
    open fun untouch() {}

    /** Moves whatever moves by itself. Returns true while another frame is needed. */
    open fun advance(ms: Float): Boolean = false

    /** Its height is changing, so the blocks below have to move too. */
    open val growing: Boolean get() = false

    open fun hold(x: Float, y: Float): Boolean = false

    /** Return true to follow the finger from here on, like a slider does. */
    open fun grab(x: Float, y: Float): Boolean = false
    open fun drag(x: Float, y: Float) {}
    open fun letGo() {}

    /** Can be thrown away sideways. */
    open val canSwipe: Boolean get() = false
    open fun swiped() {}
}

/**
 * A scrolling column of blocks with its own touch handling. It needs only a canvas and finger positions,
 * so it can be tested without a phone. All lengths are in dp and times in milliseconds.
 */
class Page(private val side: Float, private val gap: Float, private val refresh: () -> Unit) {

    var blocks: List<Block> = emptyList()
        private set
    var width = 0f
        private set
    var height = 0f
        private set
    var scroll = 0f
        private set

    /** A swipe up at the end of the page, or from the very bottom, closes it. For pages that open from the top. */
    var closesUpwards = false

    /** A swipe down at the start of the page closes it. For pages that open from the bottom. */
    var closesDownwards = false

    /** A tap that hits nothing. */
    var onMiss: () -> Unit = {}

    private enum class Mode { NONE, WAIT, SCROLL, SWIPE, GRAB }

    private var content = 0f
    private var mode = Mode.NONE
    private var finger: Block? = null
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var startScroll = 0f
    private var speed = 0f
    private var swiping: Block? = null

    /** True while a finger or a thrown block is in charge, so the blocks should not be replaced. */
    val busy: Boolean get() = mode != Mode.NONE || swiping != null

    private val furthest: Float get() = maxOf(content - height, 0f)

    fun resize(w: Float, h: Float) {
        if (w == width && h == height) return
        width = w
        height = h
        arrange()
    }

    fun show(list: List<Block>, fromTop: Boolean = false) {
        blocks = list
        finger = null
        swiping = null
        if (mode != Mode.SCROLL) mode = Mode.NONE
        if (fromTop) {
            scroll = 0f
            speed = 0f
        }
        arrange()
    }

    /** Call when a block's height may have changed. */
    fun arrange() {
        var y = gap
        for (b in blocks) {
            b.top = y
            b.tall = b.height(width - side * 2)
            y += b.tall + if (b.tall > 0f) gap else 0f
        }
        content = y
        scroll = scroll.coerceIn(0f, furthest)
        refresh()
    }

    fun draw(c: Canvas) {
        for (b in blocks) {
            if (b.tall <= 0f || b.top + b.tall < scroll - 40f || b.top > scroll + height + 40f) continue
            b.seenX = side + b.slide
            b.seenY = b.top - scroll
            c.save()
            c.translate(b.seenX, b.seenY)
            Where.inside(b.seenX, b.seenY) { b.draw(c, width - side * 2) }
            c.restore()
        }
    }

    // ---- touch ----

    fun down(x: Float, y: Float, time: Long) {
        speed = 0f
        startX = x
        startY = y
        lastY = y
        lastTime = time
        startScroll = scroll
        mode = Mode.WAIT
        val at = y + scroll
        finger = blocks.firstOrNull { at >= it.top && at < it.top + it.tall && it.slide == 0f }
        finger?.let {
            if (it.grab(x - side, at - it.top)) {
                mode = Mode.GRAB
                it.drag(x - side, at - it.top)
            } else {
                it.touch(x - side, at - it.top)
            }
            refresh()
        }
    }

    fun move(x: Float, y: Float, time: Long) {
        val dx = x - startX
        val dy = y - startY
        val b = finger
        if (mode == Mode.WAIT && maxOf(abs(dx), abs(dy)) > 10f) {
            b?.untouch()
            mode = if (b != null && b.canSwipe && abs(dx) > abs(dy)) Mode.SWIPE else Mode.SCROLL
        }
        when (mode) {
            Mode.GRAB -> b?.let { it.drag(x - side, y + scroll - it.top); refresh() }
            Mode.SWIPE -> b?.let { it.slide = dx; refresh() }
            Mode.SCROLL -> {
                scroll = (startScroll - dy).coerceIn(0f, furthest)
                val dt = time - lastTime
                if (dt > 0) speed = speed * 0.4f + (lastY - y) / dt * 0.6f
                refresh()
            }
            else -> {}
        }
        lastY = y
        lastTime = time
    }

    /** True if a swipe that starts like this moves the whole page away instead of scrolling it. Ask before [move]. */
    fun leaves(dx: Float, dy: Float): Boolean {
        if (mode != Mode.WAIT || abs(dy) <= abs(dx)) return false
        return if (dy < 0f) closesUpwards && (scroll >= furthest - 1f || startY > height - 76f)
        else closesDownwards && scroll <= 0f
    }

    fun up(x: Float, y: Float, time: Long) {
        val b = finger
        val was = mode
        mode = Mode.NONE
        finger = null
        b?.untouch()
        when (was) {
            Mode.WAIT -> if (b == null || !b.tap(x - side, y + scroll - b.top)) onMiss()
            Mode.GRAB -> b?.letGo()
            Mode.SWIPE -> b?.let {
                swiping = it
                thrown = abs(it.slide) > 96f
            }
            Mode.SCROLL -> if (time - lastTime > 60 || furthest == 0f) speed = 0f
            Mode.NONE -> {}
        }
        refresh()
    }

    fun cancel() {
        finger?.untouch()
        if (mode == Mode.GRAB) finger?.letGo()
        finger?.takeIf { mode == Mode.SWIPE }?.let {
            swiping = it
            thrown = false
        }
        mode = Mode.NONE
        finger = null
        speed = 0f
        refresh()
    }

    /** The finger has rested for a while. True if something used it. */
    fun hold(): Boolean {
        val b = finger ?: return false
        if (mode != Mode.WAIT) return false
        if (!b.hold(startX - side, startY + scroll - b.top)) return false
        b.untouch()
        mode = Mode.NONE
        finger = null
        refresh()
        return true
    }

    // ---- motion after the finger is gone ----

    private var thrown = false

    /** Moves whatever is still moving. Returns true while another frame is needed. */
    fun advance(ms: Float): Boolean {
        var busy = false
        var moved = false
        for (b in blocks) {
            if (b.growing) moved = true
            if (b.advance(ms)) busy = true
        }
        if (moved) arrange()
        if (speed != 0f && mode == Mode.NONE) {
            val before = scroll
            scroll = (scroll + speed * ms).coerceIn(0f, furthest)
            speed *= exp(-ms / 325f)
            if (abs(speed) < 0.02f || scroll == before) speed = 0f else busy = true
        }
        swiping?.let { b ->
            if (thrown) {
                b.slide += (if (b.slide < 0f) -1 else 1) * 2.6f * ms
                if (abs(b.slide) > width) {
                    swiping = null
                    b.swiped()
                } else {
                    busy = true
                }
            } else {
                b.slide *= exp(-ms / 60f)
                if (abs(b.slide) < 0.5f) {
                    b.slide = 0f
                    swiping = null
                } else {
                    busy = true
                }
            }
        }
        return busy
    }
}

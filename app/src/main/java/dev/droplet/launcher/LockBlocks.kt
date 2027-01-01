package dev.droplet.launcher

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.hypot

private val CENTER = Paint.Align.CENTER
private val WHITE = floatArrayOf(1f, 1f, 1f)

/** The day and the time in large glass numbers, for the top of the lock page. */
class ClockBlock(private val art: GlassArt) : Block() {
    private var size = 0f
    private var time = ""
    private var day = ""
    private var note = ""

    /** [note] is one more line below, such as how full the battery is. */
    fun update(time: String, day: String, note: String) {
        if (time.length != this.time.length) size = 0f
        this.time = time
        this.day = day
        this.note = note
    }

    override fun height(width: Float): Float {
        // Before the page has its size there is no width to fit into, and a size from then would stay.
        if (size == 0f && time.isNotEmpty() && width > 24f) size = fitting(art, time, width)
        return TOP + size * 0.80f + 44f
    }

    override fun draw(c: Canvas, width: Float) {
        art.text(c, day, width / 2f, 30f, 19f, 600, width, CENTER, shadow = true)
        art.writing(c, time, width / 2f, TOP + size * 0.80f, size, WEIGHT)
        if (note.isNotEmpty()) art.text(c, note, width / 2f, TOP + size * 0.80f + 32f, 14f, 500, width, CENTER, shadow = true)
    }

    companion object {
        private const val WEIGHT = 700
        private const val TOP = 50f

        /** Digits are not all as wide as each other, so this takes the widest, and the size stays the same. */
        private fun fitting(art: GlassArt, time: String, width: Float): Float {
            val widest = art.width(time.map { if (it.isDigit()) '0' else it }.joinToString(""), 100f, WEIGHT)
            return minOf(100f * (width - 24f) / widest, 128f)
        }

        /** Works out all digits ahead of time, for short and for long times. Slow. [width] is that of the block. */
        fun prepare(art: GlassArt, width: Float) {
            for (time in listOf("0:00", "00:00")) art.prepare("0123456789:", fitting(art, time, width), WEIGHT)
        }
    }
}

/** The torch on the left, the camera on the right, and how to unlock in between. */
class LockFootBlock(
    private val art: GlassArt, private val hasTorch: Boolean, private val hint: String, private val press: (id: String) -> Unit
) : Block() {
    private var wide = 0f
    private var lit = ""
    private val level = Spring(260f, 1f)
    private val jelly = mapOf("torch" to Spring(420f, 0.22f), "camera" to Spring(420f, 0.22f))
    private var torch = false

    fun update(torch: Boolean) {
        if (torch == this.torch) return
        this.torch = torch
        level.goal = if (torch) 1f else 0f
        jelly.getValue("torch").speed += 5.2f
    }

    override fun height(width: Float): Float {
        wide = width
        return 84f
    }

    override fun advance(ms: Float): Boolean {
        var busy = level.advance(ms, 0.004f)
        for ((id, s) in jelly) {
            s.goal = if (id == lit) 0.45f else 0f
            if (s.advance(ms, 0.004f)) busy = true
        }
        return busy
    }

    override fun draw(c: Canvas, width: Float) {
        if (hasTorch) drop(c, "torch", SIDE, level.value.coerceIn(0f, 1f), 1)
        drop(c, "camera", width - SIDE, 0f, 2)
        art.text(c, hint, width / 2f, 56f, 13.5f, 500, width - 180f, CENTER, shadow = true)
    }

    private fun drop(c: Canvas, id: String, x: Float, full: Float, outline: Int) {
        val wobble = jelly.getValue(id).value
        val on = art.theme.panel.onColor
        c.save()
        c.scale(1f + 0.17f * wobble, 1f - 0.12f * wobble, x, 42f)
        if (full < 1f) art.droplet(c, x, 42f, RADIUS, outline, WHITE, 0.14f)
        if (full > 0f) {
            val rgb = if (on == null) WHITE else floatArrayOf((on shr 16 and 255) / 255f, (on shr 8 and 255) / 255f, (on and 255) / 255f)
            art.droplet(c, x, 42f, RADIUS, outline, rgb, 0.90f, full)
        }
        art.glyph(c, id, x, 42f, 27f, if (on == null) GlassArt.mix(art.textColor, art.inkColor, full) else art.textColor)
        c.restore()
    }

    private fun at(x: Float, y: Float) = when {
        hasTorch && hypot(x - SIDE, y - 42f) < 46f -> "torch"
        hypot(x - (wide - SIDE), y - 42f) < 46f -> "camera"
        else -> ""
    }

    override fun touch(x: Float, y: Float) { lit = at(x, y) }
    override fun untouch() { lit = "" }

    override fun tap(x: Float, y: Float): Boolean {
        val id = at(x, y)
        if (id.isEmpty()) return false
        press(id)
        return true
    }

    private companion object {
        const val SIDE = 40f
        const val RADIUS = 31f
    }
}

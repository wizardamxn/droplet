package dev.droplet.launcher

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.hypot

/** One round switch. It fills and wobbles like a drop when it changes, so it has to stay the same object. */
class SwitchDrop(var control: Control) {
    private val level = Spring(260f, 1f).also { it.jump(if (control.on) 1f else 0f) }
    private val jelly = Spring(420f, 0.22f)

    fun update(now: Control) {
        if (now.on != control.on || now.glyph != control.glyph) {
            level.goal = if (now.on) 1f else 0f
            jelly.speed += 5.2f
        }
        control = now
    }

    fun advance(ms: Float, lit: Boolean): Boolean {
        jelly.goal = if (lit) 0.45f else 0f
        val a = level.advance(ms, 0.004f)
        val b = jelly.advance(ms, 0.004f)
        return a || b
    }

    /** [seen] is how much of it has come out, from 0 to 1. */
    fun draw(c: Canvas, art: GlassArt, x: Float, y: Float, radius: Float, outline: Int, seen: Float = 1f) {
        val on = art.theme.panel.onColor
        val full = level.value.coerceIn(0f, 1f)
        val wobble = jelly.value
        val size = 0.55f + 0.45f * seen
        c.save()
        c.scale(size * (1f + 0.17f * wobble), size * (1f - 0.12f * wobble), x, y)
        if (full < 1f) art.droplet(c, x, y, radius, outline, WHITE, 0.14f, seen)
        if (full > 0f) art.droplet(c, x, y, radius, outline, if (on != null) rgb(on) else WHITE, 0.90f, full * seen)
        val ink = if (on == null) GlassArt.mix(art.textColor, art.inkColor, full) else art.textColor
        art.glyph(c, control.glyph, x, y, radius * 0.88f, GlassArt.alpha(ink, seen))
        c.restore()
    }

    private fun rgb(color: Int) =
        floatArrayOf((color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f)

    private companion object {
        val WHITE = floatArrayOf(1f, 1f, 1f)
    }
}

/** Something from 0 to 1 that is shown as a liquid standing in a tile, such as brightness or volume. */
class Level(val glyph: String, private var value: Float, private val change: (Float) -> Unit) {
    private val shown = Spring(240f, 1f).also { it.jump(value) }
    private val sway = Spring(210f, 0.20f)
    private var held = false
    private var fingerAt = 0f
    private var valueAt = 0f

    val height: Float get() = shown.value
    val lean: Float get() = sway.value.coerceIn(-12f, 12f)

    fun grab(y: Float) {
        held = true
        fingerAt = y
        valueAt = value
    }

    /** It moves as far as the finger does, so touching it alone changes nothing. */
    fun drag(y: Float, tall: Float) {
        val before = value
        value = (valueAt + (fingerAt - y) / tall).coerceIn(0f, 1f)
        if (value == before) return
        sway.speed = (sway.speed + (value - before) * tall * 9f).coerceIn(-420f, 420f)
        change(value)
    }

    fun letGo() {
        held = false
    }

    /** The value changed somewhere else, for example with the volume keys. */
    fun update(now: Float) {
        if (held) return
        value = now
        shown.goal = now
    }

    fun advance(ms: Float): Boolean {
        if (held) shown.jump(value)
        val a = shown.advance(ms, 0.001f)
        val b = sway.advance(ms, 0.04f)
        return a || b
    }
}

/**
 * The top of the panel: square tiles of the same size and with the same corners, two in a row. Four switches, the music,
 * the levels for brightness and volume, and four more switches. Keep one and [update] it, so its liquids can move.
 */
class DeckBlock(
    private val art: GlassArt,
    private val levels: List<Level>,
    private val hasMusic: Boolean,
    private val press: (Control) -> Unit,
    private val more: (Control) -> Unit,
    private val play: (Song, String) -> Unit
) : Block() {

    private enum class Kind { SWITCHES, MUSIC, LEVELS }

    private class Tile(val kind: Kind, val first: Int, val left: Float, val top: Float, val right: Float)

    private var drops: List<SwitchDrop> = emptyList()
    private var song: Song? = null
    private var tiles: List<Tile> = emptyList()
    private var side = 1f
    private var lit = -1
    private var held: Level? = null

    fun update(controls: List<Control>, song: Song?) {
        val now = controls.take(FIRST)
        if (now.map { it.id } == drops.map { it.control.id }) now.forEachIndexed { i, k -> drops[i].update(k) }
        else drops = now.map { SwitchDrop(it) }
        this.song = song
    }

    override fun height(width: Float): Float {
        side = (width - GAP) / 2f
        val order = ArrayList<Pair<Kind, Int>>()
        if (drops.isNotEmpty()) order.add(Kind.SWITCHES to 0)
        if (hasMusic) order.add(Kind.MUSIC to 0)
        if (levels.isNotEmpty()) order.add(Kind.LEVELS to 0)
        if (drops.size > 4) order.add(Kind.SWITCHES to 4)
        tiles = order.mapIndexed { i, (kind, first) ->
            val left = if (i % 2 == 0) 0f else side + GAP
            // One that is left over gets the whole row.
            val right = if (i % 2 == 0 && i == order.lastIndex) width else left + side
            Tile(kind, first, left, i / 2 * (side + GAP), right)
        }
        val rows = (tiles.size + 1) / 2
        return if (rows == 0) 0f else rows * (side + GAP) - GAP
    }

    override fun advance(ms: Float): Boolean {
        var busy = false
        for ((i, d) in drops.withIndex()) if (d.advance(ms, i == lit)) busy = true
        for (l in levels) if (l.advance(ms)) busy = true
        return busy
    }

    override fun draw(c: Canvas, width: Float) {
        for ((i, t) in tiles.withIndex()) when (t.kind) {
            Kind.SWITCHES -> {
                art.card(c, t.left, t.top, t.right, t.top + side, i)
                for (k in t.first until minOf(t.first + 4, drops.size)) {
                    val (x, y) = middle(t, k - t.first)
                    drops[k].draw(c, art, x, y, radius, k * 2 + 1)
                }
            }
            Kind.MUSIC -> drawMusic(c, t, i)
            Kind.LEVELS -> for ((k, l) in levels.withIndex()) {
                val (from, to) = column(t, k)
                art.column(c, from, t.top, to, t.top + side, l.height, l.glyph, l.lean, i)
            }
        }
    }

    private fun drawMusic(c: Canvas, t: Tile, kind: Int) {
        art.card(c, t.left, t.top, t.right, t.top + side, kind)
        val s = song
        val x = t.left + 18f
        val room = t.right - t.left - 36f
        val cover = side * 0.17f
        art.droplet(c, x + cover, t.top + 16f + cover, cover, 2, COVER, if (s == null) 0.14f else 0.5f)
        if (s?.picture != null) art.pictureInDroplet(c, s.picture, x + cover, t.top + 16f + cover, cover, 2)
        else art.glyph(c, "music", x + cover, t.top + 16f + cover, cover * 0.9f)
        if (s == null) {
            art.text(c, "Nothing playing", x, t.top + side - 22f, 14f, 500, room, color = GlassArt.alpha(art.textColor, 0.75f))
            return
        }
        art.text(c, s.title, x, t.top + side * 0.57f, 15f, 600, room)
        art.text(c, s.artist, x, t.top + side * 0.57f + 18f, 13f, 400, room, color = GlassArt.alpha(art.textColor, 0.78f))
        val y = t.top + side - 27f
        val w = t.right - t.left
        art.glyph(c, "prev", t.left + w * 0.20f, y, 22f)
        art.glyph(c, if (s.playing) "pause" else "play", t.left + w * 0.50f, y, 28f, thick = 2.3f)
        art.glyph(c, "next", t.left + w * 0.80f, y, 22f)
    }

    private val radius: Float get() = minOf(side * 0.18f, 32f)

    /** Two by two in a square tile, and next to each other in a wide one. */
    private fun middle(t: Tile, i: Int): Pair<Float, Float> {
        val w = t.right - t.left
        if (w > side * 1.5f) return t.left + w * (i + 0.5f) / 4f to t.top + side / 2f
        return t.left + side * (if (i % 2 == 0) 0.28f else 0.72f) to t.top + side * (if (i < 2) 0.28f else 0.72f)
    }

    private fun column(t: Tile, i: Int): Pair<Float, Float> {
        val w = (t.right - t.left - GAP * (levels.size - 1)) / levels.size
        val from = t.left + i * (w + GAP)
        return from to from + w
    }

    // ---- touch ----

    private fun tileAt(x: Float, y: Float) = tiles.firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.top + side }

    private fun dropAt(x: Float, y: Float): Int {
        val t = tileAt(x, y)?.takeIf { it.kind == Kind.SWITCHES } ?: return -1
        return (t.first until minOf(t.first + 4, drops.size)).firstOrNull {
            val (mx, my) = middle(t, it - t.first)
            hypot(x - mx, y - my) < side * 0.25f
        } ?: -1
    }

    override fun touch(x: Float, y: Float) { lit = dropAt(x, y) }
    override fun untouch() { lit = -1 }

    override fun grab(x: Float, y: Float): Boolean {
        val t = tileAt(x, y)?.takeIf { it.kind == Kind.LEVELS } ?: return false
        val i = levels.indices.firstOrNull { x < column(t, it).second + GAP / 2f } ?: return false
        held = levels[i].also { it.grab(y) }
        return true
    }

    override fun drag(x: Float, y: Float) { held?.drag(y, side) }

    override fun letGo() {
        held?.letGo()
        held = null
    }

    override fun tap(x: Float, y: Float): Boolean {
        val t = tileAt(x, y) ?: return false
        if (t.kind == Kind.MUSIC) {
            val s = song ?: return true
            val part = (x - t.left) / (t.right - t.left)
            play(s, if (y < t.top + side - 52f) "open" else if (part < 0.35f) "prev" else if (part < 0.65f) "toggle" else "next")
            return true
        }
        dropAt(x, y).takeIf { it >= 0 }?.let { press(drops[it].control) }
        // Between the switches nothing happens. It is not a tap next to the panel either.
        return true
    }

    override fun hold(x: Float, y: Float): Boolean {
        more(drops.getOrNull(dropAt(x, y))?.control ?: return false)
        return true
    }

    companion object {
        /** How many switches have a place here. */
        const val FIRST = 8
        private const val GAP = 12f
        private val COVER = floatArrayOf(0.44f, 0.20f, 0.62f)
    }
}

/** A heading above cards, with something to do for all of them. */
class SectionBlock(private val art: GlassArt, private val title: String, private val button: String?, private val act: () -> Unit) : Block() {
    private var wide = 0f
    private val room: Float get() = if (button == null) 0f else art.width(button, 13f, 600) + 30f

    override fun height(width: Float): Float {
        wide = width
        return 36f
    }

    override fun draw(c: Canvas, width: Float) {
        art.text(c, title, 6f, 25f, 19f, 600, width - room - 20f)
        if (button == null) return
        art.pill(c, width - room, 3f, width, 33f, GlassArt.white(0.16f))
        art.text(c, button, width - room / 2f, 22.6f, 13f, 600, align = Paint.Align.CENTER)
    }

    override fun tap(x: Float, y: Float): Boolean {
        if (button == null || x < wide - room - 8f) return false
        act()
        return true
    }
}

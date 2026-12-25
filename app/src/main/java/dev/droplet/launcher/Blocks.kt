package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.hypot

private val CENTER = Paint.Align.CENTER
private val RIGHT = Paint.Align.RIGHT
private val WHITE = floatArrayOf(1f, 1f, 1f)

/** Page title with a round close button. */
class HeaderBlock(private val art: GlassArt, private val title: String, private val close: () -> Unit) : Block() {
    private var wide = 0f

    override fun height(width: Float): Float {
        wide = width
        return 52f
    }

    override fun draw(c: Canvas, width: Float) {
        art.text(c, title, 6f, 36f, 28f, 400, width - 70f)
        art.droplet(c, width - 26f, 26f, 23f, 1, WHITE, 0.16f)
        art.glyph(c, "close", width - 26f, 26f, 20f, thick = 2.2f)
    }

    override fun tap(x: Float, y: Float): Boolean {
        if (hypot(x - (wide - 26f), y - 26f) > 34f) return false
        close()
        return true
    }
}

/** One switch in the panel. */
class Control(val id: String, val glyph: String, val label: String, val on: Boolean)

/** Round switches. They fill and wobble like drops when they change, so keep one block and [update] it. */
class ControlsBlock(
    private val art: GlassArt,
    private val press: (Control) -> Unit,
    private val more: (Control) -> Unit
) : Block() {
    private var controls: List<Control> = emptyList()
    private var level: List<Spring> = emptyList()
    private var jelly: List<Spring> = emptyList()
    private var cell = 0f
    private var lit = -1

    fun update(now: List<Control>) {
        val same = now.map { it.id } == controls.map { it.id }
        if (!same) {
            level = now.map { k -> Spring(260f, 1f).also { it.jump(if (k.on) 1f else 0f) } }
            jelly = now.map { Spring(420f, 0.22f) }
        } else {
            for (i in now.indices) {
                if (now[i].on == controls[i].on && now[i].glyph == controls[i].glyph) continue
                level[i].goal = if (now[i].on) 1f else 0f
                jelly[i].speed += 5.2f
            }
        }
        controls = now
    }

    override fun height(width: Float): Float {
        cell = width / 4f
        return (controls.size + 3) / 4 * ROW - 6f
    }

    override fun advance(ms: Float): Boolean {
        var busy = false
        for (i in controls.indices) {
            jelly[i].goal = if (i == lit) 0.45f else 0f
            if (level[i].advance(ms, 0.004f)) busy = true
            if (jelly[i].advance(ms, 0.004f)) busy = true
        }
        return busy
    }

    override fun draw(c: Canvas, width: Float) {
        val on = art.theme.panel.onColor
        for ((i, k) in controls.withIndex()) {
            val x = cell * (i % 4 + 0.5f)
            val y = i / 4 * ROW + 34f
            val full = level[i].value.coerceIn(0f, 1f)
            val wobble = jelly[i].value
            c.save()
            c.scale(1f + 0.17f * wobble, 1f - 0.12f * wobble, x, y)
            if (full < 1f) art.droplet(c, x, y, 32f, i * 2 + 1, WHITE, 0.14f)
            if (full > 0f) {
                if (on != null) art.droplet(c, x, y, 32f, i * 2 + 1, rgb(on), 0.86f, full)
                else art.droplet(c, x, y, 32f, i * 2 + 1, WHITE, 0.90f, full)
            }
            art.glyph(c, k.glyph, x, y, 28f, if (on == null) GlassArt.mix(art.textColor, art.inkColor, full) else art.textColor)
            c.restore()
            art.text(c, k.label, x, y + 51f, 12f, 500, cell - 4f, CENTER)
        }
    }

    override fun touch(x: Float, y: Float) { lit = controls.indexOf(at(x, y) ?: return) }
    override fun untouch() { lit = -1 }

    override fun tap(x: Float, y: Float): Boolean {
        press(at(x, y) ?: return false)
        return true
    }

    override fun hold(x: Float, y: Float): Boolean {
        more(at(x, y) ?: return false)
        return true
    }

    private fun at(x: Float, y: Float): Control? {
        if (cell == 0f || x < 0f || x >= cell * 4 || y < 0f) return null
        return controls.getOrNull((y / ROW).toInt() * 4 + (x / cell).toInt())
    }

    private fun rgb(color: Int) =
        floatArrayOf((color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f)

    private companion object {
        const val ROW = 98f
    }
}

/** A slider for brightness or volume. */
class SliderBlock(
    private val art: GlassArt,
    private val glyph: String,
    private var value: Float,
    private val change: (Float) -> Unit
) : Block() {
    private var wide = 1f
    var held = false
        private set

    override fun height(width: Float): Float {
        wide = width
        return 50f
    }

    override fun draw(c: Canvas, width: Float) = art.slider(c, 0f, 0f, width, 50f, value, glyph)

    override fun grab(x: Float, y: Float): Boolean {
        held = true
        return true
    }

    override fun drag(x: Float, y: Float) {
        value = (x / wide).coerceIn(0f, 1f)
        change(value)
    }

    override fun letGo() {
        held = false
    }

    /** The value changed somewhere else, for example with the volume keys. */
    fun update(now: Float) {
        if (!held) value = now
    }
}

/** What is playing now. */
class Song(val title: String, val artist: String, val picture: Bitmap?, val playing: Boolean, val packageName: String)

class MusicBlock(
    private val art: GlassArt,
    private val song: Song,
    private val press: (action: String) -> Unit
) : Block() {
    private var wide = 0f

    override fun height(width: Float): Float {
        wide = width
        return 88f
    }

    override fun draw(c: Canvas, width: Float) {
        art.card(c, 0f, 0f, width, 88f, 1)
        val plum = floatArrayOf(0.44f, 0.20f, 0.62f)
        art.droplet(c, 46f, 44f, 29f, 2, plum, 0.8f)
        if (song.picture != null) art.pictureInDroplet(c, song.picture, 46f, 44f, 28.5f, 2) else art.glyph(c, "music", 46f, 44f, 26f)
        val room = width - 88f - 142f
        art.text(c, song.title, 88f, 40f, 15f, 600, room)
        art.text(c, song.artist, 88f, 60f, 13f, 400, room)
        art.glyph(c, "prev", width - 118f, 44f, 22f)
        art.glyph(c, if (song.playing) "pause" else "play", width - 74f, 44f, 27f, thick = 2.3f)
        art.glyph(c, "next", width - 30f, 44f, 22f)
    }

    override fun tap(x: Float, y: Float): Boolean {
        press(
            when {
                x > wide - 52f -> "next"
                x > wide - 96f -> "toggle"
                x > wide - 140f -> "prev"
                else -> "open"
            }
        )
        return true
    }
}

/** A notification, reduced to what the panel shows. */
class Note(
    val key: String,
    val packageName: String,
    val app: String,
    val title: String,
    val text: String,
    val time: Long,
    val icon: Bitmap?,
    val canDismiss: Boolean,
    val actions: List<NoteAction>
)

class NoteAction(val index: Int, val title: String, val asksForText: Boolean)

interface NoteHost {
    fun open(note: Note)
    fun dismiss(notes: List<Note>)
    fun act(note: Note, action: NoteAction)
}

/** All notifications of one app in one card. */
class NotesBlock(
    private val art: GlassArt,
    private val notes: List<Note>,
    private val kind: Int,
    private val now: Long,
    private val expanded: Boolean,
    private val host: NoteHost,
    private val toggle: () -> Unit
) : Block() {

    private class Row(val note: Note, val lines: List<String>, val top: Float, val actionsTop: Float, val bottom: Float)

    private var rows: List<Row> = emptyList()
    private var wide = 0f
    private val rgb = floatArrayOf(0.75f, 0.84f, 0.88f)

    /** There is something to unfold: more notifications, buttons, or text that does not fit. */
    private var hasMore = notes.size > 1 || notes[0].actions.isNotEmpty()

    override fun height(width: Float): Float {
        wide = width
        if (!hasMore) hasMore = art.lines(notes[0].text, 13f, 400, width - LEFT - 20f, 9).size > 2
        var y = 14f
        rows = (if (expanded) notes.take(8) else notes.take(1)).map { note ->
            val lines = art.lines(note.text, 13f, 400, width - LEFT - 20f, if (expanded) 8 else 2)
            val top = y
            y += 22f + lines.size * 19f
            val actionsTop = y + 4f
            if (expanded && note.actions.isNotEmpty()) y += 48f
            Row(note, lines, top, actionsTop, y).also { y += 14f }
        }
        return maxOf(y, 72f)
    }

    override fun draw(c: Canvas, width: Float) {
        art.card(c, 0f, 0f, width, tall, kind)
        val first = notes[0]
        art.droplet(c, 38f, 36f, 23f, kind, rgb, 0.62f)
        if (first.icon != null) art.picture(c, first.icon, 38f, 36f, 26f) else art.glyph(c, "bell", 38f, 36f, 22f)
        for ((i, row) in rows.withIndex()) {
            val n = row.note
            val time = ago(now - n.time)
            val right = width - if (i == 0 && hasMore) 46f else 18f
            val timeWidth = art.width(time, 12f, 400)
            art.text(c, n.title.ifEmpty { n.app }, LEFT, row.top + 15f, 15f, 600, right - LEFT - timeWidth - 12f)
            art.text(c, time, right, row.top + 15f, 12f, 400, align = RIGHT)
            for ((k, line) in row.lines.withIndex()) art.text(c, line, LEFT, row.top + 35f + k * 19f, 13f, 400, width - LEFT - 18f)
            if (expanded) for ((action, from, to) in places(n)) {
                art.pill(c, from, row.actionsTop + 4f, to, row.actionsTop + 40f, GlassArt.white(0.20f))
                art.text(c, action.title, (from + to) / 2f, row.actionsTop + 26.5f, 13f, 600, to - from - 20f, CENTER)
            }
        }
        if (hasMore) {
            art.glyph(c, if (expanded) "less" else "more", width - 26f, 25f, 20f, thick = 2.2f)
            if (!expanded && notes.size > 1) art.badge(c, notes.size, 57f, 19f)
        }
    }

    /** Where the buttons of a notification are, from left to right. */
    private fun places(n: Note): List<Triple<NoteAction, Float, Float>> {
        val out = ArrayList<Triple<NoteAction, Float, Float>>()
        var x = LEFT
        for (a in n.actions.take(3)) {
            val room = wide - 14f - x
            if (room < 64f) break
            val w = (art.width(a.title, 13f, 600) + 30f).coerceIn(56f, minOf(room, 150f))
            out.add(Triple(a, x, x + w))
            x += w + 8f
        }
        return out
    }

    override fun tap(x: Float, y: Float): Boolean {
        if (hasMore && x > wide - 56f && y < 52f) {
            toggle()
            return true
        }
        val row = rows.lastOrNull { y >= it.top - 8f } ?: rows[0]
        if (expanded && row.note.actions.isNotEmpty() && y >= row.actionsTop) {
            places(row.note).firstOrNull { x >= it.second - 4f && x <= it.third + 4f }?.let {
                host.act(row.note, it.first)
                return true
            }
        }
        host.open(row.note)
        return true
    }

    override val canSwipe: Boolean get() = notes.any { it.canDismiss }
    override fun swiped() = host.dismiss(notes.filter { it.canDismiss })

    companion object {
        private const val LEFT = 76f

        fun ago(ms: Long): String {
            val minutes = ms / 60_000
            return when {
                minutes < 1 -> "now"
                minutes < 60 -> "$minutes min"
                minutes < 24 * 60 -> "${minutes / 60} hr"
                else -> "${minutes / (24 * 60)} d"
            }
        }
    }
}

/** A few words on glass, with up to two buttons. */
class MessageBlock(
    private val art: GlassArt,
    private val title: String,
    private val text: String,
    private val buttons: List<Pair<String, () -> Unit>>
) : Block() {
    private var lines: List<String> = emptyList()
    private var spots: List<Pair<Float, Float>> = emptyList()
    private var buttonTop = 0f

    override fun height(width: Float): Float {
        lines = art.lines(text, 14f, 400, width - 44f, 12)
        buttonTop = 44f + lines.size * 21f + 8f
        var x = 20f
        spots = buttons.map { (name, _) ->
            val w = art.width(name, 14f, 600) + 36f
            (x to x + w).also { x += w + 10f }
        }
        return buttonTop + if (buttons.isEmpty()) 6f else 62f
    }

    override fun draw(c: Canvas, width: Float) {
        art.card(c, 0f, 0f, width, tall, 2)
        art.text(c, title, 22f, 32f, 16f, 600, width - 44f)
        for ((i, line) in lines.withIndex()) art.text(c, line, 22f, 58f + i * 21f, 14f, 400, width - 40f)
        for ((i, spot) in spots.withIndex()) {
            val main = i == 0
            art.pill(c, spot.first, buttonTop, spot.second, buttonTop + 44f, GlassArt.white(if (main) 0.92f else 0.18f))
            art.text(
                c, buttons[i].first, (spot.first + spot.second) / 2f, buttonTop + 27f, 14f, 600,
                align = CENTER, color = if (main) art.inkColor else art.textColor
            )
        }
    }

    override fun tap(x: Float, y: Float): Boolean {
        if (y >= buttonTop - 4f) spots.forEachIndexed { i, s -> if (x >= s.first && x <= s.second) buttons[i].second() }
        return true
    }
}

/** Text buttons next to each other, centred. */
class ButtonsBlock(private val art: GlassArt, private val buttons: List<Pair<String, () -> Unit>>) : Block() {
    private var spots: List<Pair<Float, Float>> = emptyList()

    override fun height(width: Float): Float {
        val sizes = buttons.map { art.width(it.first, 14f, 600) + 44f }
        var x = (width - sizes.sum() - 10f * (sizes.size - 1)) / 2f
        spots = sizes.map { w -> (x to x + w).also { x += w + 10f } }
        return 46f
    }

    override fun draw(c: Canvas, width: Float) {
        for ((i, s) in spots.withIndex()) {
            art.pill(c, s.first, 0f, s.second, 46f, GlassArt.white(0.20f))
            art.text(c, buttons[i].first, (s.first + s.second) / 2f, 28f, 14f, 600, align = CENTER)
        }
    }

    override fun tap(x: Float, y: Float): Boolean {
        val i = spots.indexOfFirst { x >= it.first && x <= it.second }
        if (i < 0) return false
        buttons[i].second()
        return true
    }
}

/** An app or drawing in a glass droplet with its name below. */
class Tile(val label: String, val icon: () -> Bitmap?, val glyph: String?, val rgb: FloatArray, val badge: Int = 0)

/** One row of up to [columns] tiles. */
class TilesBlock(
    private val art: GlassArt,
    private val tiles: List<Tile>,
    private val columns: Int,
    private val firstOutline: Int,
    private val open: (Int) -> Unit,
    /** The tile that was held, and where its middle is on the page. */
    private val menu: (Int, Float, Float) -> Unit
) : Block() {
    private var cell = 1f
    private var lit = -1

    override fun height(width: Float): Float {
        cell = width / columns
        return 96f
    }

    override fun draw(c: Canvas, width: Float) {
        for ((i, t) in tiles.withIndex()) {
            val x = cell * (i + 0.5f)
            c.save()
            if (i == lit) c.scale(1.09f, 1.09f, x, 36f)
            art.tile(c, t, x, 36f, firstOutline + i)
            if (t.badge > 0) art.badge(c, t.badge, x + 24f, 14f)
            c.restore()
            art.text(c, t.label, x, 88f, 12f, 500, cell - 8f, CENTER)
        }
    }

    private fun at(x: Float) = (x / cell).toInt().takeIf { x >= 0f && it < tiles.size }

    override fun touch(x: Float, y: Float) { lit = at(x) ?: -1 }
    override fun untouch() { lit = -1 }

    override fun tap(x: Float, y: Float): Boolean {
        open(at(x) ?: return false)
        return true
    }

    override fun hold(x: Float, y: Float): Boolean {
        val i = at(x) ?: return false
        menu(i, seenX + cell * (i + 0.5f), seenY + 36f)
        return true
    }
}

/** Empty space. */
class SpaceBlock(private val size: Float) : Block() {
    override fun height(width: Float) = size
    override fun draw(c: Canvas, width: Float) {}
}

/** A folder's name in the middle of the page. */
class TitleBlock(private val art: GlassArt, private val title: String, private val press: () -> Unit) : Block() {
    private var middle = 0f

    override fun height(width: Float): Float {
        middle = width / 2f
        return 44f
    }

    override fun draw(c: Canvas, width: Float) = art.text(c, title, width / 2f, 32f, 28f, 400, width - 20f, CENTER)

    override fun tap(x: Float, y: Float): Boolean {
        if (kotlin.math.abs(x - middle) > art.width(title, 28f, 400) / 2f + 20f) return false
        press()
        return true
    }
}

/** The droplet of a tile, without its name. */
fun GlassArt.tile(c: Canvas, t: Tile, x: Float, y: Float, outline: Int, radius: Float = 32f) {
    droplet(c, x, y, radius, outline * 2, t.rgb, if (t.glyph == null) 0.42f else 0.72f)
    if (t.glyph != null) glyph(c, t.glyph, x, y, radius * 0.9f) else t.icon()?.let { picture(c, it, x, y, radius * 1.16f) }
}

/** One line of a list: a picture or drawing, a name, a smaller note, and something at the end. */
class Row(
    val title: String,
    val note: String = "",
    val glyph: String? = null,
    val icon: () -> Bitmap? = { null },
    val preview: (() -> Bitmap?)? = null,
    val value: String = "",
    val checked: Boolean = false,
    val act: (() -> Unit)? = null
)

/** A glass card with rows, such as settings or things to pick from. */
class RowsBlock(private val art: GlassArt, private val rows: List<Row>, private val kind: Int) : Block() {
    private var lit = -1
    private var tops = FloatArray(0)
    private var room = 0f

    private fun tall(r: Row) = if (r.preview != null) 92f else if (r.note.isNotEmpty()) 68f else 58f

    override fun height(width: Float): Float {
        tops = FloatArray(rows.size + 1)
        for (i in rows.indices) tops[i + 1] = tops[i] + tall(rows[i])
        room = width
        return tops[rows.size]
    }

    override fun draw(c: Canvas, width: Float) {
        art.card(c, 0f, 0f, width, tall, kind)
        for ((i, r) in rows.withIndex()) {
            val high = tops[i + 1] - tops[i]
            val middle = tops[i] + high / 2f
            if (i > 0) art.rule(c, 22f, width - 22f, tops[i])
            if (i == lit) art.pill(c, 8f, tops[i] + 5f, width - 8f, tops[i + 1] - 5f, GlassArt.white(0.14f))
            var x = 24f
            val icon = r.icon()
            if (icon != null) {
                art.picture(c, icon, 40f, middle, 34f)
                x = 70f
            } else if (r.glyph != null) {
                art.glyph(c, r.glyph, 38f, middle, 24f)
                x = 68f
            }
            var end = width - 22f
            if (r.checked) {
                art.glyph(c, "check", end - 9f, middle, 21f, thick = 2.4f)
                end -= 32f
            }
            if (r.value.isNotEmpty()) {
                val w = art.width(r.value, 14f, 500)
                art.text(c, r.value, end, middle + 5f, 14f, 500, align = RIGHT, color = GlassArt.alpha(art.textColor, 0.75f))
                end -= w + 14f
            }
            r.preview?.let { of ->
                of()?.let { b ->
                    val scale = minOf(104f / b.width, 70f / b.height)
                    art.photo(c, b, end - 104f, middle - 35f, end, middle + 35f, scale)
                }
                end -= 116f
            }
            if (r.note.isEmpty()) {
                art.text(c, r.title, x, middle + 5.4f, 15.5f, 500, end - x)
            } else {
                art.text(c, r.title, x, middle - 3f, 15.5f, 500, end - x)
                art.text(c, r.note, x, middle + 17f, 12.5f, 400, end - x, color = GlassArt.alpha(art.textColor, 0.78f))
            }
        }
    }

    private fun at(y: Float): Int = rows.indices.firstOrNull { y >= tops[it] && y < tops[it + 1] } ?: -1

    override fun touch(x: Float, y: Float) { lit = at(y).takeIf { it >= 0 && rows[it].act != null } ?: -1 }
    override fun untouch() { lit = -1 }

    override fun tap(x: Float, y: Float): Boolean {
        rows.getOrNull(at(y))?.act?.invoke()
        return true
    }
}

package dev.droplet.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** One line in a menu. */
class Choice(
    val label: String,
    val glyph: String? = null,
    val checked: Boolean = false,
    val act: () -> Unit = {}
)

/**
 * A glass card with a short menu, a question, or a line to write in. It either belongs to a place on the screen,
 * such as an icon, or sits in the middle. Drawing and touch only, so it can be tested alone. Lengths are in dp.
 */
class MenuCard(
    private val art: GlassArt,
    private val title: String,
    private val text: String = "",
    private val choices: List<Choice> = emptyList(),
    private val buttons: List<Choice> = emptyList(),
    /** What the line to write in starts with, or null if there is none. */
    val field: String? = null
) {
    /** The thing the menu belongs to. */
    class Anchor(val x: Float, val y: Float, val radius: Float)

    val box = RectF()

    /** Where the line to write in goes. */
    val fieldBox = RectF()

    /** The card grows out of this point. */
    var fromX = 0f
        private set
    var fromY = 0f
        private set

    private var lines: List<String> = emptyList()
    private var titleBase = 0f
    private var textBase = 0f
    private var rowsTop = 0f
    private var buttonTop = 0f
    private var spots: List<RectF> = emptyList()
    private var pressed: Choice? = null

    /** Finds a place between [top] and [bottom] on a screen that is [width] wide. */
    fun place(width: Float, top: Float, bottom: Float, anchor: Anchor?) {
        val small = anchor != null
        compact = small
        val wide = if (small) minOf(258f, width - 28f) else minOf(width - 36f, 360f)
        val pad = 22f
        var y = 0f
        if (title.isNotEmpty()) {
            titleBase = if (small) 31f else 38f
            y = if (small) 44f else 50f
        } else {
            y = 8f
        }
        // Long texts, such as test results, get smaller letters so they fit.
        textSize = if (text.count { it == '\n' } > 7) 12.5f else 14f
        step = textSize * 1.48f
        lines = if (text.isEmpty()) emptyList() else art.lines(text, textSize, 400, wide - pad * 2, 26)
        textBase = y + textSize * 0.8f + 2f
        if (lines.isNotEmpty()) y += lines.size * step + 12f
        val fieldTop = y + 2f
        if (field != null) y += 66f
        rowsTop = y
        y += choices.size * ROW
        if (choices.isNotEmpty()) y += 8f
        var placed = emptyList<RectF>()
        if (buttons.isNotEmpty()) {
            y += 4f
            buttonTop = y
            // Side by side when they fit, else one under the other.
            val room = (wide - 36f - 10f * (buttons.size - 1)) / buttons.size
            val fits = buttons.all { art.width(it.label, 14.5f, 600) + 26f <= room }
            placed = buttons.mapIndexed { i, _ ->
                if (fits) RectF(18f + i * (room + 10f), y, 18f + i * (room + 10f) + room, y + BUTTON)
                else RectF(18f, y + i * (BUTTON + 9f), wide - 18f, y + i * (BUTTON + 9f) + BUTTON)
            }
            y = placed.last().bottom + 18f
        }
        val tall = y

        val left: Float
        val up: Float
        if (anchor == null) {
            left = (width - wide) / 2f
            up = top + (bottom - top - tall) * 0.5f
            fromX = width / 2f
            fromY = up + tall * 0.6f
        } else {
            left = (anchor.x - wide * if (anchor.x < width / 2f) 0.28f else 0.72f).coerceIn(14f, width - 14f - wide)
            val gap = anchor.radius + 14f
            val under = anchor.y + gap
            val over = anchor.y - gap - tall
            up = when {
                under + tall <= bottom - 10f -> under
                over >= top + 10f -> over
                else -> (bottom - 10f - tall).coerceAtLeast(top + 10f)
            }
            fromX = anchor.x.coerceIn(left + 20f, left + wide - 20f)
            fromY = if (up >= anchor.y) up else up + tall
        }
        box.set(left, up, left + wide, up + tall)
        fieldBox.set(left + 18f, up + fieldTop, left + wide - 18f, up + fieldTop + 50f)
        spots = placed
    }

    private var compact = false
    private var textSize = 14f
    private var step = 20f

    /** The main button, which the keyboard's Done key also presses. */
    fun buttonOne(): Choice? = buttons.firstOrNull()

    fun draw(c: Canvas) {
        c.save()
        c.translate(box.left, box.top)
        val wide = box.width()
        Where.inside(box.left, box.top) { art.pane(c, 0f, 0f, wide, box.height()) }
        if (title.isNotEmpty()) {
            if (compact) art.text(c, title, 22f, titleBase, 13f, 600, wide - 44f, color = GlassArt.alpha(art.textColor, 0.78f))
            else art.text(c, title, 22f, titleBase, 19f, 600, wide - 44f)
        }
        for ((i, line) in lines.withIndex()) {
            art.text(c, line, 22f, textBase + i * step, textSize, 400, wide - 40f, color = GlassArt.alpha(art.textColor, 0.90f))
        }
        for ((i, choice) in choices.withIndex()) {
            val y = rowsTop + i * ROW
            if (i > 0 || title.isNotEmpty() || lines.isNotEmpty()) art.rule(c, 20f, wide - 20f, y)
            if (choice === pressed) art.pill(c, 7f, y + 3f, wide - 7f, y + ROW - 3f, GlassArt.white(0.20f))
            val x = if (choice.glyph != null) 58f else 22f
            choice.glyph?.let { art.glyph(c, it, 34f, y + ROW / 2f, 22f) }
            art.text(c, choice.label, x, y + ROW / 2f + 5.2f, 15f, 500, wide - x - if (choice.checked) 52f else 18f)
            if (choice.checked) art.glyph(c, "check", wide - 32f, y + ROW / 2f, 20f, thick = 2.4f)
        }
        for ((i, spot) in spots.withIndex()) {
            val main = i == 0
            val b = buttons[i]
            val light = if (main) 0.93f else 0.18f
            art.pill(c, spot.left, spot.top, spot.right, spot.bottom, GlassArt.white(if (b === pressed) light - 0.12f * (if (main) 1 else -1) else light))
            art.text(
                c, b.label, spot.centerX(), spot.centerY() + 5f, 14.5f, 600, spot.width() - 16f,
                Paint.Align.CENTER, if (main) art.inkColor else art.textColor
            )
        }
        c.restore()
    }

    /** What is under a finger, or null. */
    fun at(x: Float, y: Float): Choice? {
        val lx = x - box.left
        val ly = y - box.top
        if (lx < 0f || lx > box.width()) return null
        spots.forEachIndexed { i, s -> if (s.contains(lx, ly)) return buttons[i] }
        if (choices.isEmpty() || ly < rowsTop) return null
        return choices.getOrNull(((ly - rowsTop) / ROW).toInt())
    }

    /** Lights up the line under the finger. True if that changed. */
    fun press(x: Float, y: Float): Boolean {
        val now = at(x, y)
        if (now === pressed) return false
        pressed = now
        return true
    }

    /** The finger is gone. Returns what it chose. */
    fun choose(x: Float, y: Float): Choice? {
        val was = pressed
        pressed = null
        return at(x, y)?.takeIf { it === was }
    }

    companion object {
        const val ROW = 52f
        const val BUTTON = 48f
    }
}

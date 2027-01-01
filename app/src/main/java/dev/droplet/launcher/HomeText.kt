package dev.droplet.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * What lies on the home screen besides the glass: texts, icon names, badges, the search mark and the dots for the pages.
 * Redrawn only when something changes. While the pages move, their texts are part of the moving picture instead.
 */
class HomeText(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private var theme: Theme? = null
    private var pages: List<HomePage> = emptyList()
    private var texts: List<Pair<TextSpec, Paint>> = emptyList()
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drop = RectF()

    /** The page on screen. */
    var page = 0
        set(value) = set(field, value) { field = value }

    /** The pages move, so only what stays in place is drawn here. */
    var moving = false
        set(value) = set(field, value) { field = value }

    /** One bit for each icon that is away from its place, so its name is hidden. */
    @Volatile var hidden = 0
        set(value) {
            if (field != value) {
                field = value
                postInvalidate()
            }
        }

    var battery = ""
        set(value) = set(field, value) { field = value }

    /** A short message that takes the place of the battery line, used by the speed test. */
    var notice = ""
        set(value) = set(field, value) { field = value }

    /** How many notifications each icon on each page stands for, by the icon's number. */
    var badges: List<Map<Int, Int>> = emptyList()
        set(value) = set(field, value) { field = value }

    /** Free places to outline while an icon is being moved, in the design's own units. */
    var rings: List<Slot> = emptyList()
        set(value) = set(field, value) { field = value }

    /** A page that is pulled over the home screen and does not cover it by itself. */
    var lid: Overlay? = null

    /** What to say on a page without anything on it. */
    var hint = ""

    /** Pages with nothing on them. */
    var empty: Set<Int> = emptySet()
        set(value) = set(field, value) { field = value }

    private inline fun <T> set(old: T, new: T, store: () -> Unit) {
        if (old == new) return
        store()
        invalidate()
    }

    private var art: GlassArt? = null

    fun show(stage: Stage, fonts: Fonts, art: GlassArt) {
        this.art = art
        rings = emptyList()
        val t = stage.theme
        theme = t
        pages = stage.pages
        hidden = 0
        texts = t.home.texts.map { spec ->
            spec to Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = spec.color
                typeface = fonts.weight(spec.weight)
                letterSpacing = spec.spacing
                textAlign = when (spec.align) {
                    "center" -> Paint.Align.CENTER
                    "right" -> Paint.Align.RIGHT
                    else -> Paint.Align.LEFT
                }
            }
        }
        label.color = t.textColor
        label.typeface = fonts.weight(600)
        label.textAlign = Paint.Align.CENTER
        label.setShadowLayer(5f * unit, 0f, unit, t.shadowColor)
        mark.color = t.textColor
        mark.style = Paint.Style.STROKE
        mark.strokeCap = Paint.Cap.ROUND
        invalidate()
    }

    // ---- the dots ----

    private var at = 0f
    private var dotShare = 0f
    private var dotsUntil = 0L
    private var lastFrame = 0L

    /** Keeps the dots on screen, for example while an icon is carried. */
    var keepDots = false
        set(value) = set(field, value) { field = value }

    /** The pages are at [where] now. Shows the dots for a while. */
    fun moved(where: Float) {
        at = where
        dotsUntil = SystemClock.uptimeMillis() + 900
        invalidate()
    }

    private fun drawDots(canvas: Canvas, t: Theme, sx: Float, sy: Float, h: Float) {
        val now = SystemClock.uptimeMillis()
        val ms = (now - lastFrame).coerceIn(0, 34)
        lastFrame = now
        val goal = if (pages.size > 1 && (moving || keepDots || now < dotsUntil)) 1f else 0f
        if (dotShare != goal) {
            val step = ms / 160f
            dotShare = if (goal > dotShare) minOf(goal, dotShare + step) else maxOf(goal, dotShare - step)
            postInvalidateOnAnimation()
        } else if (goal == 1f && !moving && !keepDots) {
            postInvalidateDelayed(dotsUntil - now + 5)
        }
        if (dotShare == 0f) return
        val search = t.home.search
        val x = (search?.x ?: (t.home.width / 2f)) * sx
        val y = search?.let { it.y * sy } ?: if (t.home.split < t.home.height) t.home.split * sy else h - 30f
        canvas.save()
        canvas.scale(unit, unit)
        dot.color = t.textColor
        val gap = 15f
        val first = x - gap * (pages.size - 1) / 2f
        dot.alpha = (105 * dotShare).toInt()
        for (i in pages.indices) canvas.drawCircle(first + gap * i, y, 3.2f, dot)
        // The full drop stretches to the next dot, and its tail follows.
        val here = floor(at)
        val part = at - here
        val head = 1f - (1f - part) * (1f - part)
        val tail = part * part
        val r = 3.9f - 0.9f * (head - tail)
        drop.set(first + gap * (here + tail) - r, y - r, first + gap * (here + head) + r, y + r)
        dot.alpha = (255 * dotShare).toInt()
        canvas.drawRoundRect(drop, r, r, dot)
        canvas.restore()
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        val t = theme ?: return
        if (lid?.cut(canvas) == false) return
        val w = width / unit
        val h = height / unit
        val sx = w / t.home.width
        val sy = h / t.home.height
        val scale = minOf(sx, sy)

        if (!moving) page(canvas, page, hidden, w, h)
        icons(canvas, page, hidden, w, h, true)

        for (slot in rings) {
            mark.strokeWidth = 1.5f * unit
            mark.alpha = 130
            canvas.drawCircle(slot.x * sx * unit, slot.y * sy * unit, t.radius * scale * 0.9f * unit, mark)
            mark.alpha = 255
        }

        drawDots(canvas, t, sx, sy, h)
        t.home.search?.let {
            if (dotShare == 1f) return@let
            val x = it.x * sx * unit
            val y = it.y * sy * unit
            val size = it.size * scale * unit
            mark.alpha = (255 * (1f - dotShare)).toInt()
            mark.strokeWidth = size * 0.122f
            canvas.drawCircle(x - size * 0.11f, y - size * 0.11f, size * 0.39f, mark)
            canvas.drawLine(x + size * 0.18f, y + size * 0.18f, x + size * 0.5f, y + size * 0.5f, mark)
            mark.alpha = 255
        }
    }

    /** Everything of a page that moves with it. */
    private fun page(canvas: Canvas, number: Int, hidden: Int, w: Float, h: Float) {
        val t = theme ?: return
        val sx = w / t.home.width
        val sy = h / t.home.height
        if (number == 0) {
            val now = Date()
            for ((spec, paint) in texts) {
                paint.textSize = spec.size * minOf(sx, sy) * unit
                if (spec.dots) lamps(canvas, words(spec, now), spec.x * sx * unit, spec.y * sy * unit, paint)
                else canvas.drawText(words(spec, now), spec.x * sx * unit, spec.y * sy * unit, paint)
            }
        } else if (number in empty && rings.isEmpty()) {
            label.textSize = 15f * unit
            val middle = (t.home.more.y + t.home.more.rowHeight * (t.home.more.rows - 1) / 2f) * sy
            for ((i, line) in hint.split('\n').withIndex()) canvas.drawText(line, w / 2f * unit, (middle + i * 22f) * unit, label)
        }
        icons(canvas, number, hidden, w, h, false)
    }

    private val lit = HashMap<String, FloatArray>()

    /** Writes with lamps. Their grid is the one in the light.glsl of Dots, so both fall on the same places. */
    private fun lamps(canvas: Canvas, words: String, x: Float, y: Float, paint: Paint) {
        val cell = maxOf(floor(2f * unit + 0.5f), 3f) * 2f
        val places = lit.getOrPut("$words $x $y ${paint.textSize} ${paint.textAlign} $width") {
            // Only the last few are of any use again.
            if (lit.size > 4) lit.clear()
            // One pixel for each lamp.
            val b = Bitmap.createBitmap(ceil(width / cell).toInt(), ceil(height / cell).toInt(), Bitmap.Config.ARGB_8888)
            Canvas(b).apply {
                scale(1f / cell, 1f / cell)
                drawText(words, x, y, paint)
            }
            val pixels = IntArray(b.width * b.height)
            b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
            val on = pixels.indices.filter { pixels[it] ushr 24 > 127 }
            FloatArray(on.size * 2) { i ->
                val at = on[i / 2]
                ((if (i % 2 == 0) at % b.width else at / b.width) + 0.5f) * cell
            }
        }
        lamp.color = paint.color
        lamp.strokeWidth = cell * 0.91f
        canvas.drawPoints(places, lamp)
    }

    private val lamp = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /** The names and badges of a page's icons, either in the dock or above it. */
    private fun icons(canvas: Canvas, number: Int, hidden: Int, w: Float, h: Float, dock: Boolean) {
        val t = theme ?: return
        val s = pages.getOrNull(number)?.scene ?: return
        val sx = w / t.home.width
        val sy = h / t.home.height
        val radius = t.radius * minOf(sx, sy)
        label.textSize = 12f * unit
        val room = w / 4.2f * unit
        for (d in s.droplets) {
            val slot = d.icon.slot
            if (slot.dock != dock || !slot.showLabel || hidden and (1 shl d.index) != 0) continue
            canvas.drawText(shorten(d.icon.label, room), slot.x * sx * unit, (slot.y * sy + radius + 18f) * unit, label)
        }
        val counts = badges.getOrNull(number)?.takeIf { it.isNotEmpty() } ?: return
        val a = art ?: return
        canvas.save()
        canvas.scale(unit, unit)
        for (d in s.droplets) {
            val count = counts[d.index] ?: continue
            if (d.icon.slot.dock != dock || hidden and (1 shl d.index) != 0) continue
            a.badge(canvas, count, d.icon.slot.x * sx + radius * 0.72f, d.icon.slot.y * sy - radius * 0.72f)
        }
        canvas.restore()
    }

    // ---- pictures of the texts, for while the pages move ----

    /** Tells whether the picture of a page would be any different now. */
    fun look(number: Int, hidden: Int): String {
        val b = StringBuilder()
        if (number == 0) {
            val now = Date()
            for ((spec, _) in texts) b.append(words(spec, now)).append('|')
        }
        return b.append(badges.getOrNull(number)).append(hidden).append(number in empty).append(width).append(height).toString()
    }

    /** The texts of a page on nothing, from the top of the screen down to the line above the dock. */
    fun picture(number: Int, hidden: Int): Bitmap? {
        val t = theme ?: return null
        if (width == 0 || height == 0) return null
        val tall = ceil(minOf(t.home.split / t.home.height * height + 8 * unit, height.toFloat())).toInt()
        val b = Bitmap.createBitmap(width, tall, Bitmap.Config.ARGB_8888)
        page(Canvas(b), number, hidden, width / unit, height / unit)
        return b
    }

    private fun words(spec: TextSpec, now: Date): String = when (spec.kind) {
        "clock" -> {
            val day = android.text.format.DateFormat.is24HourFormat(context)
            val pattern = if (spec.format != "auto") spec.format else if (day) "H:mm" else "h:mm"
            SimpleDateFormat(pattern, Locale.getDefault()).format(now)
        }
        "date" -> SimpleDateFormat(spec.format, Locale.getDefault()).format(now)
        "battery" -> notice.ifEmpty { battery }
        else -> spec.format
    }

    private fun shorten(text: String, room: Float): String {
        if (label.measureText(text) <= room) return text
        val fits = label.breakText(text, true, room - label.measureText("…"), null)
        return text.take(fits).trimEnd() + "…"
    }
}

/** The theme's font in any weight. */
class Fonts(context: Context, theme: Theme) {

    private val file: File? = theme.font?.let { bytes ->
        // Android reads fonts from a file, so keep a copy named after its contents.
        val folder = File(context.cacheDir, "fonts").apply { mkdirs() }
        File(folder, "${bytes.contentHashCode()}-${bytes.size}.ttf").also { f ->
            if (!f.exists() || f.length() != bytes.size.toLong()) f.writeBytes(bytes)
        }
    }

    init {
        if (file != null && build(400) == null) {
            throw ThemeProblem(theme.fontName ?: "font", "this file is not a font that Android can read. Use a .ttf or .otf file")
        }
    }

    private fun build(weight: Int): Typeface? = try {
        Typeface.Builder(file!!).setFontVariationSettings("'wght' $weight").build()
    } catch (e: RuntimeException) {
        null
    }

    fun weight(value: Int): Typeface =
        (if (file != null) build(value) else null)
            ?: Typeface.create(if (value >= 500) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
}

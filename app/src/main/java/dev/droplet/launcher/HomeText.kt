package dev.droplet.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The still parts of the home screen: texts, icon names and the search mark. Redrawn only when they change. */
class HomeText(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private var theme: Theme? = null
    private var scene: Scene? = null
    private var texts: List<Pair<TextSpec, Paint>> = emptyList()
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)

    /** One bit for each icon that is away from its place, so its name is hidden. */
    @Volatile var hidden = 0
        set(value) {
            if (field != value) {
                field = value
                postInvalidate()
            }
        }

    var battery = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** A short message that takes the place of the battery line, used by the speed test. */
    var notice = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** How many notifications each icon stands for, by the icon's number. */
    var badges: Map<Int, Int> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Free places to outline while an icon is being moved, in the design's own units. */
    var rings: List<Slot> = emptyList()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var art: GlassArt? = null

    fun show(stage: Stage, fonts: Fonts, art: GlassArt) {
        this.art = art
        rings = emptyList()
        val t = stage.theme
        theme = t
        scene = stage.scene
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

    override fun onDraw(canvas: Canvas) {
        val t = theme ?: return
        val s = scene ?: return
        val w = width / unit
        val h = height / unit
        val sx = w / t.home.width
        val sy = h / t.home.height
        val scale = minOf(sx, sy)
        val now = Date()

        for ((spec, paint) in texts) {
            paint.textSize = spec.size * scale * unit
            canvas.drawText(words(spec, now), spec.x * sx * unit, spec.y * sy * unit, paint)
        }

        label.textSize = 12f * unit
        val room = w / 4.2f * unit
        for (d in s.droplets) {
            val slot = d.icon.slot
            if (!slot.showLabel || hidden and (1 shl d.index) != 0) continue
            canvas.drawText(
                shorten(d.icon.label, room), slot.x * sx * unit,
                (slot.y * sy + t.radius * scale + 18f) * unit, label
            )
        }

        if (badges.isNotEmpty()) art?.let { a ->
            canvas.save()
            canvas.scale(unit, unit)
            for (d in s.droplets) {
                val count = badges[d.index] ?: continue
                if (hidden and (1 shl d.index) != 0) continue
                a.badge(canvas, count, d.icon.slot.x * sx + d.radius * 0.72f, d.icon.slot.y * sy - d.radius * 0.72f)
            }
            canvas.restore()
        }
        for (slot in rings) {
            mark.strokeWidth = 1.5f * unit
            mark.alpha = 130
            canvas.drawCircle(slot.x * sx * unit, slot.y * sy * unit, t.radius * scale * 0.9f * unit, mark)
            mark.alpha = 255
        }

        t.home.search?.let {
            val x = it.x * sx * unit
            val y = it.y * sy * unit
            val size = it.size * scale * unit
            mark.strokeWidth = size * 0.122f
            canvas.drawCircle(x - size * 0.11f, y - size * 0.11f, size * 0.39f, mark)
            canvas.drawLine(x + size * 0.18f, y + size * 0.18f, x + size * 0.5f, y + size * 0.5f, mark)
        }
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

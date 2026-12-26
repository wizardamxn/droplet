package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the line at the top shows. */
data class PhoneState(
    /** 0 to 3 while connected, 0 to 4 with a SIM card, otherwise -1. */
    val wifi: Int = -1,
    val signal: Int = -1,
    /** "5G", "4G" and so on, only while mobile data carries the connection. */
    val network: String = "",
    val battery: Int = -1,
    val charging: Boolean = false,
    val saver: Boolean = false,
    /** Drawings for everything else that is on, most important first. */
    val marks: List<String> = emptyList()
)

/** Draws the time, the apps with news, signal and battery in the theme's own style. Lengths are in dp. */
class StatusArt(private val art: GlassArt) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    /**
     * @param tall the height of the line
     * @param holeLeft where the camera begins, and [holeRight] where it ends. Nothing is drawn between them
     * @param apps small pictures of the apps with notifications, already in the right colour
     */
    fun draw(
        c: Canvas, width: Float, tall: Float, holeLeft: Float, holeRight: Float,
        time: String, apps: List<Bitmap>, s: PhoneState, color: Int
    ) {
        val y = tall / 2f + 2f
        left(c, y, holeLeft - 8f, time, apps, color)
        right(c, width - 26f, y, holeRight + 8f, s, color)
    }

    private fun left(c: Canvas, y: Float, end: Float, time: String, apps: List<Bitmap>, color: Int) {
        art.text(c, time, 26f, y + 5f, 14f, 600, color = color)
        var x = 26f + art.width(time, 14f, 600) + 9f
        val room = ((end - x) / STEP).toInt().coerceAtLeast(0)
        // If not all of them fit, the last place says how many more there are.
        val shown = if (apps.size <= room) apps.size else (room - 1).coerceAtLeast(0)
        for (i in 0 until shown) {
            art.picture(c, apps[i], x + 7f, y, 14f)
            x += STEP
        }
        if (shown < apps.size && room > 0) art.text(c, "+${apps.size - shown}", x, y + 4.4f, 12f, 600, color = color)
    }

    private fun right(c: Canvas, from: Float, y: Float, end: Float, s: PhoneState, color: Int) {
        var x = from
        if (s.battery >= 0) {
            battery(c, x, y, s, color)
            x -= 27f + if (s.charging) 15f else 0f
            x -= 6f
        }
        if (s.wifi >= 0) {
            fan(c, x - 8f, y, s.wifi, color)
            x -= 16f + 5f
        }
        if (s.signal >= 0) {
            for (i in 3 downTo 0) {
                val h = 4f + i * 2.4f
                line.color = if (i < s.signal) color else GlassArt.alpha(color, 0.32f)
                box.set(x - 3f, y + 5.6f - h, x, y + 5.6f)
                c.drawRoundRect(box, 1.4f, 1.4f, line)
                x -= 4.5f
            }
            x -= 2f
            if (s.network.isNotEmpty()) {
                art.text(c, s.network, x, y + 4.4f, 11.5f, 600, align = Paint.Align.RIGHT, color = color)
                x -= art.width(s.network, 11.5f, 600) + 3f
            }
            x -= 3f
        }
        for (mark in s.marks) {
            if (x - 15f < end) break
            art.glyph(c, mark, x - 7.5f, y, 15f, color, 2.1f)
            x -= STEP
        }
    }

    /** The number sits inside the battery. Its colour turns where the filling ends. */
    private fun battery(c: Canvas, right: Float, y: Float, s: PhoneState, color: Int) {
        val w = 27f
        val h = 14f
        val left = right - w
        val edge = left + w * s.battery / 100f
        val fill = when {
            s.battery <= 15 && !s.charging -> 0xFFFF5A4F.toInt()
            s.saver -> 0xFFF2B84B.toInt()
            else -> color
        }
        val ink = art.inkColor
        box.set(left, y - h / 2, right, y + h / 2)
        line.color = GlassArt.alpha(color, 0.34f)
        c.drawRoundRect(box, 4.6f, 4.6f, line)
        val label = s.battery.toString()
        art.text(c, label, left + w / 2f, y + 3.9f, 10.5f, 700, align = Paint.Align.CENTER, color = color)
        c.save()
        c.clipRect(left, y - h, edge, y + h)
        line.color = fill
        box.set(left, y - h / 2, right, y + h / 2)
        c.drawRoundRect(box, 4.6f, 4.6f, line)
        art.text(c, label, left + w / 2f, y + 3.9f, 10.5f, 700, align = Paint.Align.CENTER, color = ink)
        c.restore()
        if (s.charging) art.glyph(c, "bolt", left - 8f, y, 14f, color, 2f)
    }

    /** Wi-Fi as a dot and two arcs, of which the weak ones are faint. */
    private fun fan(c: Canvas, x: Float, y: Float, level: Int, color: Int) {
        val foot = y + 4.6f
        line.color = color
        c.drawCircle(x, foot, 1.7f, line)
        line.style = Paint.Style.STROKE
        line.strokeWidth = 2f
        line.strokeCap = Paint.Cap.ROUND
        for (i in 0..1) {
            val r = 5.4f + i * 4.4f
            line.color = if (level > i + 1 || level > i && i == 0) color else GlassArt.alpha(color, 0.32f)
            box.set(x - r, foot - r, x + r, foot + r)
            c.drawArc(box, 225f, 90f, false, line)
        }
        line.style = Paint.Style.FILL
    }

    companion object {
        const val STEP = 18.5f

        /** A copy in a single colour. */
        fun tinted(shape: Bitmap, color: Int): Bitmap {
            val w = shape.width
            val h = shape.height
            val pixels = IntArray(w * h)
            shape.getPixels(pixels, 0, w, 0, 0, w, h)
            val solid = color ushr 24
            for (i in pixels.indices) pixels[i] = (color and 0xFFFFFF) or (((pixels[i] ushr 24) * solid / 255) shl 24)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(pixels, 0, w, 0, 0, w, h) }
        }
    }
}

/** The line at the top of the home screen that takes the place of the phone's own status bar. */
@SuppressLint("ViewConstructor")
class StatusLine(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private var art: StatusArt? = null
    private var color = 0
    private var painted: List<Bitmap> = emptyList()

    /** The camera at the top of the screen, in pixels. Empty if there is none. */
    var holeLeft = 0
    var holeRight = 0

    var state = PhoneState()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** The shapes of the apps with notifications. Only how solid each point is counts. */
    var apps: List<Bitmap> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            paintApps()
        }

    fun style(art: GlassArt, color: Int) {
        this.art = StatusArt(art)
        if (this.color != color) {
            this.color = color
            paintApps()
        }
        invalidate()
    }

    private fun paintApps() {
        painted = apps.map { StatusArt.tinted(it, color) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val a = art ?: return
        val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        val time = SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
        val w = width / unit
        val left = if (holeRight > holeLeft) holeLeft / unit else w / 2f
        val right = if (holeRight > holeLeft) holeRight / unit else w / 2f
        canvas.save()
        canvas.scale(unit, unit)
        a.draw(canvas, w, height / unit, left, right, time, painted, state, color)
        canvas.restore()
    }
}

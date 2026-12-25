package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the line at the top shows. [signal] is 0 to 4, or -1 without a SIM card. */
data class PhoneState(
    val wifi: Boolean = false, val bluetooth: Boolean = false, val vibrate: Boolean = false,
    val saver: Boolean = false, val signal: Int = -1, val battery: Int = -1, val charging: Boolean = false,
    /** Waiting notifications. */
    val notes: Int = 0
)

/** Draws the time, signal and battery in the theme's own style. Lengths are in dp. */
class StatusArt(private val art: GlassArt) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    /** [tall] is the height of the line. The middle stays free, because many phones have their camera there. */
    fun draw(c: Canvas, width: Float, tall: Float, time: String, s: PhoneState, color: Int) {
        val y = tall / 2f + 2f
        art.text(c, time, 26f, y + 5f, 14f, 600, color = color)
        if (s.notes > 0) {
            val after = 26f + art.width(time, 14f, 600) + 17f
            art.glyph(c, "bell", after, y, 15f, color, 2.1f)
            art.text(c, if (s.notes > 99) "99+" else s.notes.toString(), after + 10f, y + 4.6f, 13f, 600, color = color)
        }
        var x = width - 26f
        if (s.battery >= 0) {
            val w = 25f
            val h = 12.5f
            line.color = GlassArt.alpha(color, 0.42f)
            box.set(x - w, y - h / 2, x, y + h / 2)
            c.drawRoundRect(box, 4.2f, 4.2f, line)
            c.save()
            c.clipRect(x - w, y - h, x - w + w * s.battery / 100f, y + h)
            line.color = if (s.battery <= 15 && !s.charging) 0xFFFF5A4F.toInt() else color
            c.drawRoundRect(box, 4.2f, 4.2f, line)
            c.restore()
            x -= w + 6f
            val label = s.battery.toString()
            art.text(c, label, x, y + 4.6f, 13f, 600, align = Paint.Align.RIGHT, color = color)
            x -= art.width(label, 13f, 600) + 3f
            if (s.charging) {
                art.glyph(c, "bolt", x - 6f, y, 14f, color, 2f)
                x -= 15f
            }
            x -= 6f
        }
        if (s.signal >= 0) {
            for (i in 3 downTo 0) {
                val h = 4f + i * 2.5f
                line.color = if (i < s.signal) color else GlassArt.alpha(color, 0.32f)
                box.set(x - 3f, y + 6f - h, x, y + 6f)
                c.drawRoundRect(box, 1.4f, 1.4f, line)
                x -= 4.7f
            }
            x -= 5f
        }
        for ((on, glyph) in listOf(s.wifi to "wifi", s.bluetooth to "bluetooth", s.vibrate to "vibrate", s.saver to "saver")) {
            if (!on) continue
            art.glyph(c, glyph, x - 8f, y, 16f, color, 2.1f)
            x -= 21f
        }
    }
}

/** The line at the top of the home screen that takes the place of the phone's own status bar. */
@SuppressLint("ViewConstructor")
class StatusLine(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private var art: StatusArt? = null
    private var color = 0

    var state = PhoneState()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    fun style(art: GlassArt, color: Int) {
        this.art = StatusArt(art)
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val a = art ?: return
        val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        canvas.save()
        canvas.scale(unit, unit)
        a.draw(canvas, width / unit, height / unit, SimpleDateFormat(pattern, Locale.getDefault()).format(Date()), state, color)
        canvas.restore()
    }
}

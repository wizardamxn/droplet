package dev.droplet.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path

/** The liquid edge of a page that is being pulled out. Everything here is in pixels, except in [Pull]. */
class EdgeArt(private val side: Side) {

    /** Everything on the page's side of the edge. */
    val shape = Path()
    private val line = Path()
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val p = FloatArray(Pull.EDGE)

    fun trace(pull: Pull, w: Float, h: Float, unit: Float) {
        pull.edge((if (side == Side.LEFT) h else w) / unit, p)
        for (i in p.indices step 2) {
            val along = p[i] * unit
            val out = p[i + 1] * unit
            p[i] = if (side == Side.LEFT) out else along
            p[i + 1] = when (side) {
                Side.LEFT -> along
                Side.BOTTOM -> h - out
                else -> out
            }
        }
        val flat = if (side == Side.BOTTOM) h - pull.out * unit else pull.out * unit
        // Start and end outside the screen, so the ends of the line are never seen.
        val far = (if (side == Side.LEFT) h else w) + FAR
        for (path in arrayOf(line, shape)) {
            path.reset()
            if (side == Side.LEFT) path.moveTo(flat, -FAR) else path.moveTo(-FAR, flat)
            path.lineTo(p[0], p[1])
            path.cubicTo(p[2], p[3], p[4], p[5], p[6], p[7])
            path.cubicTo(p[8], p[9], p[10], p[11], p[12], p[13])
            if (side == Side.LEFT) path.lineTo(flat, far) else path.lineTo(far, flat)
        }
        when (side) {
            Side.LEFT -> { shape.lineTo(-FAR, far); shape.lineTo(-FAR, -FAR) }
            Side.BOTTOM -> { shape.lineTo(far, h + FAR); shape.lineTo(-FAR, h + FAR) }
            else -> { shape.lineTo(far, -FAR); shape.lineTo(-FAR, -FAR) }
        }
        shape.close()
    }

    /** Light caught in the rim: a soft glow and a thin bright line. It fades as the page reaches its place. */
    fun shine(c: Canvas, share: Float, unit: Float) {
        val clear = 1f - share * share * share
        c.save()
        c.clipPath(shape)
        rim.color = Color.argb((13 * clear).toInt(), 255, 255, 255)
        for (wide in BANDS) {
            rim.strokeWidth = wide * unit
            c.drawPath(line, rim)
        }
        c.restore()
        rim.strokeWidth = 1.4f * unit
        rim.color = Color.argb((225 * clear).toInt(), 255, 255, 255)
        c.drawPath(line, rim)
    }

    private companion object {
        // Farther than the bulge is wide, so the line never folds back.
        const val FAR = 900f
        val BANDS = floatArrayOf(34f, 26f, 19f, 13f, 8f, 4f)
    }
}

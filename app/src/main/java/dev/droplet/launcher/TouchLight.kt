package dev.droplet.launcher

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * The light under a finger, for glass that is drawn on a Canvas: the panels, lists and menus.
 * It lights only what is there, so it spreads from one piece of glass to the next and leaves the gaps dark.
 */
class TouchLight {
    private val glow = Glow()
    private val area = RectF()
    private val place = Matrix()
    private var downY = 0f

    private val shine = RadialGradient(
        0f, 0f, 1f, intArrayOf(GlassArt.white(0.48f), 0x50FFFFFF, 0x1AFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.32f, 0.68f, 1f), Shader.TileMode.CLAMP
    )
    private val paint = Paint().apply {
        shader = shine
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    }

    fun press(x: Float, y: Float) {
        downY = y
        glow.press(x, y)
    }

    /** [scrolls] is true if moving up or down moves the page, which is no longer a touch on one piece of glass. */
    fun move(x: Float, y: Float, scrolls: Boolean) {
        if (scrolls && kotlin.math.abs(y - downY) > HomeTouch.SLOP) glow.letGo() else glow.move(x, y)
    }

    fun letGo() = glow.letGo()

    /** Moves on. Returns true while the light still changes. */
    fun advance(ms: Float) = glow.advance(ms)

    /** Lights what [draw] draws. Call it after that was drawn as usual. */
    fun light(canvas: Canvas, draw: (Canvas) -> Unit) {
        val strength = glow.strength
        if (strength <= 0f) return
        val r = glow.reach * 1.5f
        area.set(glow.x - r, glow.y - r, glow.x + r, glow.y + r)
        place.setScale(r, r)
        place.postTranslate(glow.x, glow.y)
        shine.setLocalMatrix(place)
        paint.alpha = (strength * 255).toInt()
        val state = canvas.saveLayer(area, null)
        draw(canvas)
        canvas.drawRect(area, paint)
        canvas.restoreToCount(state)
    }
}

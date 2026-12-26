package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/** A short message in a glass drop near the bottom of the screen, sometimes with one thing to tap. */
@SuppressLint("ViewConstructor")
class Whisper(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private val spring = Spring(330f, 0.68f)
    private val box = RectF()
    private var art: GlassArt? = null
    private var text = ""
    private var button = ""
    private var act: () -> Unit = {}
    private var lines: List<String> = emptyList()
    private var lastFrame = 0L
    private val leave = Runnable { hide() }

    init {
        visibility = INVISIBLE
    }

    fun style(art: GlassArt) {
        this.art = art
        invalidate()
    }

    /** False if there is no theme yet to draw the message with. */
    fun say(words: String, button: String = "", act: () -> Unit = {}): Boolean {
        art ?: return false
        text = words
        this.button = button
        this.act = act
        layOut()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            spring.jump(0f)
        }
        spring.goal = 1f
        lastFrame = SystemClock.uptimeMillis()
        invalidate()
        removeCallbacks(leave)
        // Long enough to read, and longer when there is something to tap.
        postDelayed(leave, 1800L + words.length * 45L + if (button.isEmpty()) 0L else 2200L)
        return true
    }

    fun hide() {
        removeCallbacks(leave)
        if (visibility != VISIBLE) return
        spring.goal = 0f
        lastFrame = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun layOut() {
        val art = art ?: return
        if (width == 0) return
        val wide = width / unit
        val side = if (button.isEmpty()) 0f else art.width(button, 14f, 600) + 30f
        lines = art.lines(text, 14f, 500, wide - 92f - side, 4)
        val inner = lines.maxOfOrNull { art.width(it, 14f, 500) } ?: 0f
        val w = inner + 48f + side
        val h = lines.size * 20f + 28f
        val bottom = height / unit - paddingBottom / unit - 26f
        box.set((wide - w) / 2f, bottom - h, (wide + w) / 2f, bottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layOut()

    override fun onDraw(canvas: Canvas) {
        val art = art ?: return
        val now = SystemClock.uptimeMillis()
        val moving = spring.advance((now - lastFrame).coerceIn(1, 34).toFloat(), 0.003f)
        lastFrame = now
        val p = spring.value
        canvas.save()
        canvas.scale(unit, unit)
        // It rises from the bottom edge, and is a little wider than tall while it moves.
        canvas.translate(0f, (1f - p) * (height / unit - box.top + 20f))
        val s = 1f + 0.10f * (1f - p)
        canvas.scale(s, 1f / s, box.centerX(), box.centerY())
        val glass = Where.glass?.takeIf { canvas.isHardwareAccelerated }
        glass?.alone(art.theme, GlassArt.alpha(art.theme.panelColor, 0.62f), width / unit, height / unit, 0f, (1f - p) * (height / unit - box.top + 20f))
        art.note(canvas, box.left, box.top, box.right, box.bottom)
        glass?.end()
        for ((i, line) in lines.withIndex()) art.text(canvas, line, box.left + 24f, box.top + 28f + i * 20f, 14f, 500)
        if (button.isNotEmpty()) {
            val w = art.width(button, 14f, 600)
            val middle = box.centerY()
            art.pill(canvas, box.right - w - 34f, middle - 16f, box.right - 8f, middle + 16f, GlassArt.white(0.22f))
            art.text(canvas, button, box.right - w - 21f, middle + 5f, 14f, 600)
        }
        canvas.restore()
        if (moving) postInvalidateOnAnimation() else if (spring.goal == 0f) post { if (spring.goal == 0f) visibility = INVISIBLE }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x / unit
        // Everything outside the message belongs to what is under it.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return spring.goal == 1f && box.contains(x, event.y / unit)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val art = art ?: return true
            if (button.isNotEmpty() && x > box.right - art.width(button, 14f, 600) - 44f) {
                performClick()
                act()
            }
            hide()
        }
        return true
    }
}

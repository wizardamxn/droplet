package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.hypot

/** Turns fingers on the screen into steps: how far they moved together, how much they spread, and where they are. */
class Pinch(private val step: (dx: Float, dy: Float, spread: Float, x: Float, y: Float) -> Unit) {
    private var x = 0f
    private var y = 0f
    private var size = 0f
    private var count = 0

    /** Where all fingers are now, as x and y in turn. Whenever one comes or goes, only the new places count. */
    fun at(places: FloatArray) {
        val n = places.size / 2
        if (n == 0) {
            count = 0
            return
        }
        var mx = 0f
        var my = 0f
        for (i in 0 until n) {
            mx += places[i * 2] / n
            my += places[i * 2 + 1] / n
        }
        var wide = 0f
        for (i in 0 until n) wide += hypot(places[i * 2] - mx, places[i * 2 + 1] - my) / n
        if (n == count) {
            val spread = if (n > 1 && size > 1f && wide > 1f) wide / size else 1f
            if (mx != x || my != y || spread != 1f) step(mx - x, my - y, spread, mx, my)
        }
        x = mx
        y = my
        size = wide
        count = n
    }
}

/**
 * Lies over the home screen while you try a wallpaper. Fingers move and zoom the picture, and a card has the rest.
 * Behind it is the real home screen, so you see your icons and the glass on the new picture all the time.
 */
@SuppressLint("ViewConstructor")
class WallpaperEditor(context: Context, private val change: (WallLook) -> Unit) : FrameLayout(context) {

    private val unit = resources.displayMetrics.density
    private val card = PageView(context, 18f, 14f)
    private var art: GlassArt? = null
    private var shape = 1f
    private var done: (WallLook?) -> Unit = {}

    var look = WallLook(1f, 0.5f, 0.5f, 0f, 0f)
        private set

    val isOpen: Boolean get() = visibility == VISIBLE

    private val pinch = Pinch { dx, dy, spread, x, y ->
        val w = width.toFloat()
        val h = height.toFloat()
        put(look.pushed(dx / w, dy / h, spread, x / w, y / h, shape, w / h))
    }

    init {
        visibility = View.GONE
        isClickable = true
        setWillNotDraw(false)
        addView(card, LayoutParams(0, 0))
    }

    private fun put(next: WallLook) {
        if (next == look) return
        look = next
        change(next)
    }

    /** [done] gets how the picture should lie, or null if you changed your mind. */
    fun open(picture: OwnPicture, art: GlassArt, done: (WallLook?) -> Unit) {
        this.art = art
        this.done = done
        shape = picture.shape
        look = picture.look
        val light = Wallpapers.brightness(art.textColor) > 0.5f
        card.page.show(
            listOf(
                LineBlock(art, "Move the picture with one finger, zoom with two."),
                NamedBlock(art, "Blur", SliderBlock(art, "drop", look.blur) { put(look.copy(blur = it)) }),
                NamedBlock(
                    art, if (light) "Darker" else "Lighter",
                    SliderBlock(art, if (light) "dark" else "sun", look.shade) { put(look.copy(shade = it)) }
                ),
                ButtonsBlock(art, listOf("Cancel" to { finish(null) }, "Use this picture" to { finish(look) }), main = 1)
            ), true
        )
        visibility = VISIBLE
        place()
        alpha = 0f
        animate().alpha(1f).setDuration(220).start()
        dim(false)
    }

    /** Leaves without the new picture. False if nothing was open. */
    fun cancel(): Boolean {
        if (!isOpen) return false
        finish(null)
        return true
    }

    private fun finish(result: WallLook?) {
        if (!isOpen) return
        visibility = View.GONE
        done(result)
    }

    private fun place() {
        if (width == 0) return
        val side = (14 * unit).toInt()
        val high = (HIGH * unit).toInt()
        card.measure(
            MeasureSpec.makeMeasureSpec(width - side * 2, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY)
        )
        val bottom = height - bottomRoom - side
        card.layout(side, bottom - high, width - side, bottom)
        invalidate()
    }

    /** What the navigation buttons need, in pixels. */
    var bottomRoom = 0
        set(value) {
            field = value
            place()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = place()

    override fun onDraw(canvas: Canvas) {
        val art = art ?: return
        canvas.save()
        canvas.scale(unit, unit)
        val state = if (shown < 1f) canvas.saveLayerAlpha(0f, 0f, width / unit, height / unit, (shown * 255).toInt()) else -1
        art.pane(canvas, card.left / unit, card.top / unit, card.right / unit, card.bottom / unit, 0.86f)
        if (state >= 0) canvas.restoreToCount(state)
        canvas.restore()
    }

    // ---- the card steps back while the picture moves ----

    private var shown = 1f

    private fun dim(on: Boolean) {
        shown = if (on) 0.25f else 1f
        card.alpha = shown
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val gone = when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ALL
            MotionEvent.ACTION_POINTER_UP -> event.actionIndex
            else -> NOBODY
        }
        val fingers = (0 until event.pointerCount).filter { gone != ALL && it != gone }
        pinch.at(FloatArray(fingers.size * 2) { i -> if (i % 2 == 0) event.getX(fingers[i / 2]) else event.getY(fingers[i / 2]) })
        if (event.actionMasked == MotionEvent.ACTION_DOWN) dim(true)
        if (gone == ALL) dim(false)
        return true
    }

    private companion object {
        /** Height of the card in dp: the line, two sliders, the buttons, and the gaps between them. */
        const val HIGH = 14f + 22f + 14f + 50f + 14f + 50f + 14f + 46f + 14f
        const val NOBODY = -1
        const val ALL = -2
    }
}

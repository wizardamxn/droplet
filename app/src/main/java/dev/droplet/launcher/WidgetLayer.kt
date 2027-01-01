package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The widgets that lie on the home pages. They keep their own buttons and lists. A swipe that a widget has no use for
 * moves the home screen instead, and a long press opens the widget's menu or lifts it off the page.
 */
@SuppressLint("ViewConstructor")
class WidgetLayer(context: Context, private val widgets: Widgets, private val host: Host) : ViewGroup(context) {

    /** A widget and where it goes, in dp. */
    class Item(val slot: String, val page: Int, val id: Int, val box: RectF) {
        val look get() = "$slot $page $id $box"
    }

    interface Host {
        /** Touches that belong to the home screen under the widget. */
        fun pass(event: MotionEvent)
        fun menu(item: Item)

        /** The widget moves along with the finger, which is at [x], [y] in dp. Its upper left corner is at [left], [top]. */
        fun lifted(item: Item, x: Float, y: Float, first: Boolean)
        fun dropped(item: Item, left: Float, top: Float)

        /** An edge was pulled to a new place. Says where the edges go, or null if there is no room. */
        fun stretch(item: Item, to: RectF): RectF?
        fun stretched(item: Item, box: RectF)
    }

    private class Held(var item: Item, val view: View, val real: Boolean) {
        /** The size its app knows about, and until when it glides to its place. */
        var told = 0 to 0
        var gliding = 0L
    }

    private val unit = resources.displayMetrics.density
    private val shown = ArrayList<Held>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = RectF()

    /** Where the screen is, counted in pages. */
    var at = 0f
        set(value) {
            if (field == value) return
            field = value
            arrange()
        }

    var color = -1
        set(value) {
            field = value
            line.color = value
            knob.color = value
            invalidate()
        }

    private val drained = Paint().apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }

    /** Shows widgets without their colours, for a theme that has none. */
    var grey = false
        set(value) {
            if (field == value) return
            field = value
            for (h in shown) tone(h.view)
        }

    private fun tone(view: View) =
        if (grey && view !is OwnWidget) view.setLayerType(View.LAYER_TYPE_HARDWARE, drained) else view.setLayerType(View.LAYER_TYPE_NONE, null)

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    /** Shows exactly these widgets. Those that were there before stay as they are. */
    fun show(items: List<Item>, message: (Item) -> View) {
        val stretched = stretching?.item?.id
        val before = ArrayList(shown)
        shown.clear()
        for (item in items) {
            val old = before.firstOrNull { it.item.id == item.id && it.real }
            if (old != null) {
                before.remove(old)
                old.item = item
                shown.add(old)
                continue
            }
            val view = widgets.view(item.id)
            val v = view ?: message(item)
            tone(v)
            addView(v)
            shown.add(Held(item, v, view != null))
        }
        for (old in before) {
            if (old === lifted) lifted = null
            removeView(old.view)
        }
        // More changes can follow, so the frame stays around its widget.
        stretching = shown.firstOrNull { it.item.id == stretched }?.also { frame.set(it.item.box) }
        requestLayout()
        arrange()
    }

    /** Takes one widget away, because it stopped working or gets another chance. [show] builds it again. */
    fun drop(id: Int) {
        val h = shown.firstOrNull { it.item.id == id } ?: return
        if (h === under) {
            removeCallbacks(hold)
            forgetDown()
        }
        if (h === lifted) lifted = null
        if (h === stretching) stretching = null
        shown.remove(h)
        removeView(h.view)
    }

    /** Builds the widgets again next time, for example after their app was updated. */
    fun forget() {
        for (h in shown) removeView(h.view)
        shown.clear()
        lifted = null
        stretching = null
    }

    override fun onMeasure(wide: Int, high: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wide), MeasureSpec.getSize(high))
        for (h in shown) h.view.measure(
            MeasureSpec.makeMeasureSpec((h.item.box.width() * unit).roundToInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((h.item.box.height() * unit).roundToInt(), MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (h in shown) {
            val box = h.item.box
            val x = (box.left * unit).roundToInt()
            val y = (box.top * unit).roundToInt()
            h.view.layout(x, y, x + h.view.measuredWidth, y + h.view.measuredHeight)
            val size = box.width().toInt() to box.height().toInt()
            if (h.told != size) {
                h.told = size
                widgets.tellSize(h.view, size.first, size.second)
            }
        }
        arrange()
    }

    private fun arrange() {
        for (h in shown) {
            if (h === lifted) continue
            val away = h.item.page - at
            if (SystemClock.uptimeMillis() > h.gliding) {
                h.view.translationX = away * width
                h.view.translationY = 0f
            }
            // Still measured, so it is ready when its page comes.
            h.view.visibility = if (abs(away) < 1f) View.VISIBLE else View.INVISIBLE
            // What lies behind its glass has changed.
            if (h.view.visibility == View.VISIBLE) (h.view as? OwnWidget)?.fresh()
        }
        invalidate()
    }

    // ---- touch ----

    private var down: MotionEvent? = null
    private var under: Held? = null
    private var lifted: Held? = null
    private var passing = false
    private var held = false
    private var grabX = 0f
    private var grabY = 0f

    private val hold = Runnable {
        val h = under ?: return@Runnable
        held = true
        host.menu(h.item)
    }

    private fun find(e: MotionEvent) = shown.firstOrNull {
        it.view.visibility == View.VISIBLE && abs(it.item.page - at) < 0.01f &&
            it.item.box.contains(e.x / unit, e.y / unit)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(e)
            MotionEvent.ACTION_MOVE -> {
                val d = down ?: return false
                if (held) return true
                val dx = e.x - d.x
                val dy = e.y - d.y
                if (hypot(dx, dy) < HomeTouch.SLOP * unit) return false
                removeCallbacks(hold)
                val h = under ?: return false
                // A list inside the widget keeps the swipes that it can use.
                if (abs(dy) > abs(dx) && scrolls(h.view, d.x - h.view.x, d.y - h.view.y, if (dy > 0f) -1 else 1)) {
                    under = null
                    return false
                }
                passing = true
                host.pass(d)
                host.pass(e)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                // The finger only opened the menu, so the widget must not take this for a tap.
                if (held) return true
                forgetDown()
            }
        }
        return false
    }

    /** A list in the widget began to scroll. */
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
        if (disallow) removeCallbacks(hold)
        super.requestDisallowInterceptTouchEvent(disallow)
    }

    private fun begin(e: MotionEvent) {
        removeCallbacks(hold)
        forgetDown()
        passing = false
        held = false
        under = find(e)
        if (under == null) return
        down = MotionEvent.obtain(e)
        postDelayed(hold, HomeTouch.HOLD)
    }

    private fun forgetDown() {
        down?.recycle()
        down = null
        under = null
    }

    private fun scrolls(v: View, x: Float, y: Float, way: Int): Boolean {
        if (v.canScrollVertically(way)) return true
        val group = v as? ViewGroup ?: return false
        for (i in group.childCount - 1 downTo 0) {
            val c = group.getChildAt(i)
            val cx = x + group.scrollX - c.left
            val cy = y + group.scrollY - c.top
            if (c.visibility == View.VISIBLE && cx >= 0 && cy >= 0 && cx < c.width && cy < c.height && scrolls(c, cx, cy, way)) return true
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return under != null
        if (passing) {
            host.pass(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                passing = false
                forgetDown()
            }
            return true
        }
        val h = under ?: return true
        val d = down ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (lifted == null) {
                    val far = hypot(e.x - d.x, e.y - d.y) / unit
                    if (!held) {
                        // The widget itself has no use for touches, so the home screen may want them.
                        if (far > HomeTouch.SLOP) {
                            removeCallbacks(hold)
                            passing = true
                            host.pass(d)
                            host.pass(e)
                        }
                        return true
                    }
                    if (far < HomeTouch.SLOP * 1.4f) return true
                    lift(h, d)
                    move(h, e)
                    host.lifted(h.item, e.x / unit, e.y / unit, true)
                    return true
                }
                move(h, e)
                host.lifted(h.item, e.x / unit, e.y / unit, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                if (lifted != null) {
                    host.dropped(h.item, (h.view.left + h.view.translationX) / unit, (h.view.top + h.view.translationY) / unit)
                }
                held = false
                forgetDown()
            }
        }
        return true
    }

    private fun lift(h: Held, d: MotionEvent) {
        lifted = h
        h.view.bringToFront()
        grabX = d.x - h.view.left
        grabY = d.y - h.view.top
        h.view.pivotX = grabX
        h.view.pivotY = grabY
        h.view.animate().scaleX(1.05f).scaleY(1.05f).alpha(0.88f).setDuration(140).start()
    }

    private fun move(h: Held, e: MotionEvent) {
        h.view.translationX = e.x - grabX - h.view.left
        h.view.translationY = e.y - grabY - h.view.top
        (h.view as? OwnWidget)?.fresh()
    }

    /** The lifted widget glides to its place, which may be a new one. */
    fun settle(item: Item) {
        val h = lifted ?: return
        lifted = null
        val x = h.view.left + h.view.translationX
        val y = h.view.top + h.view.translationY
        h.item = item
        val left = (item.box.left * unit).roundToInt()
        val top = (item.box.top * unit).roundToInt()
        h.view.layout(left, top, left + h.view.width, top + h.view.height)
        h.view.translationX = x - left
        h.view.translationY = y - top
        h.view.visibility = View.VISIBLE
        h.gliding = SystemClock.uptimeMillis() + 280
        h.view.animate().translationX((item.page - at) * width).translationY(0f)
            .scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).withEndAction { (h.view as? OwnWidget)?.fresh() }.start()
        requestLayout()
    }

    // ---- making a widget larger or smaller ----

    private var stretching: Held? = null
    private var side = 0
    private var pulls = false

    fun stretch(item: Item) {
        stretching = shown.firstOrNull { it.item.id == item.id } ?: return
        frame.set(item.box)
        invalidate()
    }

    fun stopStretching(): Boolean {
        if (stretching == null) return false
        stretching = null
        invalidate()
        return true
    }

    private fun stretchTouch(e: MotionEvent): Boolean {
        val h = stretching ?: return true
        val x = e.x / unit
        val y = e.y / unit
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val gaps = floatArrayOf(
                    hypot(x - frame.left, y - frame.centerY()), hypot(x - frame.centerX(), y - frame.top),
                    hypot(x - frame.right, y - frame.centerY()), hypot(x - frame.centerX(), y - frame.bottom)
                )
                side = gaps.indices.minByOrNull { gaps[it] }!!
                pulls = gaps[side] < 40f
                // A touch anywhere else is the end of it.
                if (!pulls && !frame.contains(x, y)) stopStretching()
            }
            MotionEvent.ACTION_MOVE -> if (pulls) {
                val want = RectF(frame)
                when (side) {
                    0 -> want.left = x
                    1 -> want.top = y
                    2 -> want.right = x
                    else -> want.bottom = y
                }
                val fits = host.stretch(h.item, want)
                if (fits != null && fits != frame) {
                    frame.set(fits)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> if (pulls) {
                pulls = false
                if (frame != h.item.box) host.stretched(h.item, RectF(frame))
            }
            MotionEvent.ACTION_CANCEL -> {
                pulls = false
                frame.set(h.item.box)
                invalidate()
            }
        }
        return true
    }

    /** Tells if something at this point, in dp, lies above the widgets and takes the touch. */
    var covered: (x: Float, y: Float) -> Boolean = { _, _ -> false }

    /** While a widget is being stretched, every touch belongs to that. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (stretching != null) {
            stretchTouch(e)
            return true
        }
        // While the pages move, a touch catches them.
        if (e.actionMasked == MotionEvent.ACTION_DOWN && abs(at - at.roundToInt()) > 0.01f) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN && covered(e.x / unit, e.y / unit)) return false
        return super.dispatchTouchEvent(e)
    }

    /** A page that is pulled over the home screen and does not cover it by itself. */
    var lid: Overlay? = null

    override fun dispatchDraw(canvas: Canvas) {
        if (lid?.cut(canvas) == false) return
        super.dispatchDraw(canvas)
        if (stretching == null) return
        canvas.save()
        canvas.scale(unit, unit)
        line.strokeWidth = 2f
        canvas.drawRoundRect(frame, 24f, 24f, line)
        for ((x, y) in listOf(
            frame.left to frame.centerY(), frame.centerX() to frame.top, frame.right to frame.centerY(), frame.centerX() to frame.bottom
        )) canvas.drawCircle(x, y, 8f, knob)
        canvas.restore()
    }
}

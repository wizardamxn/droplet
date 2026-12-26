package dev.droplet.launcher

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.widget.FrameLayout
import kotlin.math.hypot

/** Holds everything on the screen. Something that was held on any page can leave it with the finger. */
class Root(context: Context) : FrameLayout(context) {

    private val unit = resources.displayMetrics.density
    private var start: ((Float, Float) -> Unit)? = null
    private var follow: (MotionEvent) -> Unit = {}
    private var taking = false
    private var x = 0f
    private var y = 0f

    /**
     * From now until the finger lets go, moving it away calls [begin] with the place in dp.
     * The pages below get nothing more then, and [next] gets the rest of this touch.
     */
    fun offer(begin: (Float, Float) -> Unit, next: (MotionEvent) -> Unit) {
        start = begin
        follow = next
        heldX = x
        heldY = y
    }

    private var heldX = 0f
    private var heldY = 0f

    /** Runs with the next picture, below everything else on the screen, and then never again. */
    var warm: ((Canvas) -> Unit)? = null
        set(value) {
            field = value
            invalidate()
        }

    override fun dispatchDraw(canvas: Canvas) {
        val once = warm
        if (once != null && canvas.isHardwareAccelerated) {
            warm = null
            once(canvas)
        }
        super.dispatchDraw(canvas)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        x = e.x
        y = e.y
        val last = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            start = null
            taking = false
        }
        if (taking) {
            follow(e)
            if (last) taking = false
            return true
        }
        val begin = start
        if (begin != null && e.actionMasked == MotionEvent.ACTION_MOVE && hypot(x - heldX, y - heldY) > HomeTouch.SLOP * 0.9f * unit) {
            start = null
            taking = true
            val stop = MotionEvent.obtain(e)
            stop.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(stop)
            stop.recycle()
            begin(x / unit, y / unit)
            return true
        }
        if (last) start = null
        return super.dispatchTouchEvent(e)
    }
}

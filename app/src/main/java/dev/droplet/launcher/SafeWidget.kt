package dev.droplet.launcher

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.widget.RemoteViews

/**
 * A widget that cannot take the home screen down with it. Its layout comes from another app, and some only work in the
 * home screen that their maker had in mind. The first error stops the widget, and [failed] gets the reason.
 */
@SuppressLint("ViewConstructor")
class SafeWidget(context: Context, private val failed: (Throwable) -> Unit) : AppWidgetHostView(context) {

    var broken = false
        private set

    /** Called after its app has sent something new. */
    var changed: () -> Unit = {}

    private fun fail(e: Throwable) {
        if (broken) return
        broken = true
        failed(e)
    }

    override fun updateAppWidget(views: RemoteViews?) {
        if (broken) return
        try {
            super.updateAppWidget(views)
            changed()
        } catch (e: Throwable) {
            fail(e)
        }
    }

    override fun onMeasure(wide: Int, high: Int) {
        if (!broken) try {
            super.onMeasure(wide, high)
            return
        } catch (e: Throwable) {
            fail(e)
        }
        setMeasuredDimension(MeasureSpec.getSize(wide), MeasureSpec.getSize(high))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!broken) try {
            super.onLayout(changed, left, top, right, bottom)
        } catch (e: Throwable) {
            fail(e)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (broken) return
        val state = canvas.save()
        try {
            super.dispatchDraw(canvas)
        } catch (e: Throwable) {
            fail(e)
        }
        canvas.restoreToCount(state)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (broken) return false
        return try {
            super.dispatchTouchEvent(event)
        } catch (e: Throwable) {
            fail(e)
            false
        }
    }
}

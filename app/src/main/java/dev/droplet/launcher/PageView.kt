package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/** Shows a [Page] on screen and passes touches to it. */
@SuppressLint("ViewConstructor")
class PageView(context: Context, side: Float, gap: Float) : View(context) {

    private val unit = resources.displayMetrics.density
    private var lastFrame = 0L

    val page = Page(side, gap) { invalidate() }

    private val hold = Runnable {
        if (page.hold()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Turns a place on the page into a place in the window. Both in dp. */
    fun spot(x: Float, y: Float): FloatArray {
        val at = IntArray(2)
        getLocationInWindow(at)
        return floatArrayOf(x + at[0] / unit, y + at[1] / unit)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = page.resize(w / unit, h / unit)

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val moving = page.advance((now - lastFrame).coerceIn(1, 32).toFloat())
        lastFrame = now
        canvas.save()
        canvas.scale(unit, unit)
        page.draw(canvas)
        canvas.restore()
        if (moving) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x / unit
        val y = event.y / unit
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                page.down(x, y, event.eventTime)
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(HomeTouch.HOLD))
            }
            MotionEvent.ACTION_MOVE -> page.move(x, y, event.eventTime)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                page.up(x, y, event.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                page.cancel()
            }
        }
        return true
    }
}

/**
 * A full page over the home screen: a blurred picture, tinted, with something on top.
 * It is pulled out by the finger with a liquid edge, or grows out of a point like a folder does.
 */
@SuppressLint("ViewConstructor")
open class Overlay(context: Context, private val side: Side) : FrameLayout(context) {

    protected val unit: Float = resources.displayMetrics.density
    private val pull = Pull()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = EdgeArt(side)
    private val fit = Matrix()
    private var backdrop: Bitmap? = null
    private var tint = 0
    private var lastFrame = 0L
    private var pointX = 0f
    private var pointY = 0f

    /** Open or opening. A page that is still being pulled out counts from the moment it is let go. */
    val isOpen: Boolean get() = visibility == VISIBLE && pull.opening

    /** How much of the page is out, from 0 to 1. */
    val share: Float get() = if (visibility == VISIBLE) pull.share else 0f

    /** Called when the page is gone, so whatever it needed can stop. */
    var onClosed: () -> Unit = {}

    /** Called for every step, with how much of the page is out. */
    var onMoved: (Float) -> Unit = {}

    init {
        // Not GONE, so the page is measured ahead of time and the first swipe does not have to wait for that.
        visibility = INVISIBLE
        isClickable = true
        setWillNotDraw(false)
    }

    fun setBackdrop(picture: Bitmap?, color: Int) {
        backdrop = picture
        tint = color
        paint.shader = picture?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        fitBackdrop()
        invalidate()
    }

    private fun fitBackdrop() {
        val b = backdrop ?: return
        if (width == 0) return
        fit.setScale(width / b.width.toFloat(), height / b.height.toFloat())
        paint.shader?.setLocalMatrix(fit)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        measureTravel()
        fitBackdrop()
    }

    private fun measureTravel() {
        // A page that has not been shown yet has no size of its own.
        val box = if (width > 0) this else parent as? View ?: return
        val now = when (side) {
            Side.LEFT -> box.width / unit
            Side.POINT -> 300f
            else -> box.height / unit
        }
        if (now <= 0f || now == pull.size) return
        pull.size = now
        if (!pull.held) pull.jump(pull.opening)
    }

    // ---- drawing ----

    private val partly: Boolean get() = pull.out < pull.size

    override fun computeScroll() {
        val now = SystemClock.uptimeMillis()
        val ms = (now - lastFrame).coerceIn(1, 34).toFloat()
        lastFrame = now
        val before = pull.out
        val moving = pull.advance(ms)
        if (moving) postInvalidateOnAnimation()
        if (pull.out != before || !moving && pull.share == 0f) onMoved(pull.share)
        if (!moving && !pull.opening && pull.out == 0f) post { if (!pull.opening && !pull.held && pull.out == 0f) gone() }
    }

    override fun onDraw(canvas: Canvas) {
        val fade = if (side == Side.POINT) (pull.share * 255).toInt() else 255
        shade.color = if (backdrop == null) tint or (255 shl 24) else tint
        shade.alpha = shade.alpha * fade / 255
        paint.alpha = fade
        val w = width.toFloat()
        val h = height.toFloat()
        if (side == Side.POINT || !partly) {
            if (backdrop != null) canvas.drawRect(0f, 0f, w, h, paint)
            canvas.drawRect(0f, 0f, w, h, shade)
            return
        }
        edge.trace(pull, w, h, unit)
        if (backdrop != null) canvas.drawPath(edge.shape, paint)
        canvas.drawPath(edge.shape, shade)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!partly) {
            super.dispatchDraw(canvas)
            return
        }
        val left = (pull.size - pull.out) * unit
        val state = canvas.save()
        when (side) {
            Side.POINT -> {
                canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (pull.share * 255).toInt())
                val s = 0.45f + 0.55f * pull.share
                canvas.scale(s, s, pointX, pointY)
            }
            else -> {
                canvas.clipPath(edge.shape)
                // The page itself moves less than its edge, so it seems to lie behind the glass.
                val lag = 0.30f * left
                canvas.translate(if (side == Side.LEFT) -lag else 0f, if (side == Side.TOP) -lag else if (side == Side.BOTTOM) lag else 0f)
            }
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(state)
        if (side == Side.POINT) return
        edge.shine(canvas, pull.share, unit)
    }

    // ---- opening and closing ----

    private fun appear() {
        measureTravel()
        if (visibility != VISIBLE) {
            pull.jump(false)
            visibility = VISIBLE
        }
        lastFrame = SystemClock.uptimeMillis()
        invalidate()
    }

    /** The finger takes the page. */
    fun grab() {
        appear()
        pull.grab()
    }

    fun drag(by: Float, across: Float) {
        pull.drag(by, across)
        invalidate()
    }

    fun letGo(speed: Float) {
        pull.letGo(speed)
        if (pull.opening) opened() else closing()
        invalidate()
    }

    /** For a folder: the place on the screen it grows out of, in pixels. */
    fun growFrom(x: Float, y: Float) {
        pointX = x
        pointY = y
    }

    protected fun reveal() {
        if (isOpen && !pull.held) return
        appear()
        pull.send(true)
        opened()
    }

    open fun close(quickly: Boolean = false) {
        if (visibility != VISIBLE) return
        if (quickly) {
            closing()
            pull.jump(false)
            onMoved(0f)
            gone()
            return
        }
        if (!pull.opening && !pull.held) return
        closing()
        pull.send(false)
        lastFrame = SystemClock.uptimeMillis()
        invalidate()
    }

    /** The page has decided to open, or to close. */
    protected open fun opened() {}
    protected open fun closing() {}

    private fun gone() {
        if (visibility != VISIBLE) return
        visibility = INVISIBLE
        onClosed()
    }

    // ---- the finger on the open page ----

    private var downX = 0f
    private var downY = 0f
    private var decided = false
    private var taken = false
    private var last = 0f
    private var lastTime = 0L
    private var speed = 0f
    private var travelled = 0f

    /** True if a swipe that starts like this moves the page away. All in dp. */
    protected open fun leaves(x: Float, y: Float, dx: Float, dy: Float): Boolean = false

    private fun along(e: MotionEvent) = when (side) {
        Side.TOP -> e.y - downY
        Side.LEFT -> e.x - downX
        else -> downY - e.y
    } / unit

    private fun take(e: MotionEvent) {
        taken = true
        downX = e.x
        downY = e.y
        last = 0f
        lastTime = e.eventTime
        speed = 0f
        travelled = 0f
        grab()
    }

    private fun watch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                decided = false
                taken = false
                // Catch a page that is still moving.
                if (pull.share < 0.9f) take(e)
            }
            MotionEvent.ACTION_MOVE -> if (!taken && !decided) {
                val dx = (e.x - downX) / unit
                val dy = (e.y - downY) / unit
                if (maxOf(abs(dx), abs(dy)) > HomeTouch.SLOP) {
                    decided = true
                    if (leaves(downX / unit, downY / unit, dx, dy)) take(e)
                }
            }
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        watch(event)
        return taken
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!taken) {
            // Nothing on the page wanted this finger.
            if (event.actionMasked != MotionEvent.ACTION_DOWN) watch(event)
            if (!taken) return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val now = along(event)
                val dt = event.eventTime - lastTime
                if (dt > 0) speed = speed * 0.35f + (now - last) / dt * 0.65f
                last = now
                lastTime = event.eventTime
                travelled = maxOf(travelled, abs(now))
                drag(now, if (side == Side.LEFT) event.y / height else event.x / width)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                taken = false
                decided = true
                if (travelled < HomeTouch.SLOP) {
                    // Only a tap on a moving page, so let it go where it was going.
                    pull.send(pull.opening)
                    postInvalidateOnAnimation()
                } else {
                    letGo(if (event.eventTime - lastTime > 70) 0f else speed)
                }
            }
        }
        return true
    }
}

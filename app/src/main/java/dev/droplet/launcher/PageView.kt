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

/** Something that pages of blocks lie on, and that knows what is behind their glass. */
interface Backing {
    /** Draws [piece] again when the light or what lies behind it changes. */
    fun watch(piece: View)

    /** The live glass, if there can be some on this canvas. */
    fun glassOn(canvas: Canvas): LiveGlass?

    /** Call before glass is drawn on a part of the page at [x], [y], and [LiveGlass.end] after that. */
    fun begin(glass: LiveGlass, x: Float, y: Float): Boolean
}

/** Shows a [Page] on screen and passes touches to it. */
@SuppressLint("ViewConstructor")
class PageView(context: Context, side: Float, gap: Float) : View(context) {

    private val unit = resources.displayMetrics.density
    private var lastFrame = 0L
    private var downY = 0f

    val page = Page(side, gap) { invalidate() }
    private val light = TouchLight()
    private val place = IntArray(2)

    /** The page this lies on, which knows what is behind the glass. */
    private val sheet: Backing? by lazy {
        var up = parent
        while (up != null && up !is Backing) up = up.parent
        (up as? Backing)?.also { it.watch(this) }
    }

    private val hold = Runnable {
        if (page.hold()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Turns a place on the page into a place in the window. Both in dp. */
    fun spot(x: Float, y: Float): FloatArray {
        getLocationInWindow(place)
        return floatArrayOf(x + place[0] / unit, y + place[1] / unit)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = page.resize(w / unit, h / unit)

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val ms = (now - lastFrame).coerceIn(1, 32).toFloat()
        var moving = page.advance(ms) or light.advance(ms)
        lastFrame = now
        canvas.save()
        canvas.scale(unit, unit)
        val glass = sheet?.glassOn(canvas)
        if (glass != null) {
            getLocationInWindow(place)
            if (sheet!!.begin(glass, place[0] / unit, place[1] / unit)) moving = true
            page.draw(canvas)
            glass.end()
        } else {
            page.draw(canvas)
            light.light(canvas) { page.draw(it) }
        }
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
                light.press(x, y)
                downY = y
                val at = spot(x, y)
                Where.glass?.light?.press(at[0], at[1])
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(HomeTouch.HOLD))
            }
            MotionEvent.ACTION_MOVE -> {
                page.move(x, y, event.eventTime)
                light.move(x, y, true)
                val at = spot(x, y)
                // Moving up or down moves the page, which is no longer a touch on one piece of glass.
                if (abs(y - downY) > HomeTouch.SLOP) Where.glass?.light?.letGo() else Where.glass?.light?.move(at[0], at[1])
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                page.up(x, y, event.eventTime)
                light.letGo()
                Where.glass?.light?.letGo()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                page.cancel()
                light.letGo()
                Where.glass?.light?.letGo()
            }
        }
        invalidate()
        return true
    }
}

/**
 * A full page over the home screen: a blurred picture, tinted, with something on top.
 * It is pulled out by the finger with a liquid edge, or grows out of a point like a folder does.
 */
@SuppressLint("ViewConstructor")
open class Overlay(context: Context, private val side: Side) : FrameLayout(context), Backing {

    protected val unit: Float = resources.displayMetrics.density
    private val pull = Pull()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = EdgeArt(side)
    private val fit = Matrix()
    private var backdrop: Bitmap? = null
    private var tint = 0
    private var theme: Theme? = null

    /** What the glass on this page shows bent. */
    private val ground = Ground()

    /** Everything on this page that is drawn with glass, so it has to be drawn again when the page or the light moves. */
    private val pieces = ArrayList<View>()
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

    /** True if the glass engine draws this page's sheet, so that only what lies on it is drawn here. */
    protected open val inGlass: Boolean get() = false

    /** [picture] is what lies behind the page, small and blurred. With a [theme], its glass can bend it. */
    fun setBackdrop(picture: Bitmap?, color: Int, theme: Theme? = null) {
        backdrop = picture
        tint = color
        this.theme = theme
        ground.soft = picture
        ground.shade = color
        relight()
        paint.shader = picture?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        fitBackdrop()
        invalidate()
    }

    // ---- glass ----

    override fun watch(piece: View) {
        if (piece !in pieces) pieces.add(piece)
    }

    /** Draws all glass again, because what lies behind it or the light on it has changed. */
    fun relight() {
        for (piece in pieces) piece.invalidate()
    }

    override fun glassOn(canvas: Canvas): LiveGlass? =
        Where.glass?.takeIf { canvas.isHardwareAccelerated && ground.soft != null && theme != null && width > 0 }

    override fun begin(glass: LiveGlass, x: Float, y: Float): Boolean =
        glass.begin(ground, theme!!, width / unit, height / unit, x, y)

    /** Where the page is drawn while it moves. */
    private fun follow() {
        val before = ground.x + ground.y + ground.zoom
        ground.x = 0f
        ground.y = 0f
        ground.zoom = 1f
        val lag = LAG * (pull.size - pull.out)
        when (side) {
            Side.TOP -> ground.y = -lag
            Side.BOTTOM -> ground.y = lag
            Side.LEFT -> ground.x = -lag
            Side.POINT -> {
                ground.zoom = 0.45f + 0.55f * pull.share
                ground.x = pointX / unit * (1f - ground.zoom)
                ground.y = pointY / unit * (1f - ground.zoom)
            }
        }
        if (Where.glass != null && ground.x + ground.y + ground.zoom != before) relight()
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

    private var stepping = false
    private var told = -1f

    /** Runs before each picture while anything moves, so that everything on screen sees the same place of the page. */
    private val step = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val ms = (now - lastFrame).coerceIn(1, 34).toFloat()
            lastFrame = now
            val moving = pull.advance(ms)
            if (partly && side != Side.POINT && width > 0) edge.trace(pull, width.toFloat(), height.toFloat(), unit)
            val more = stepped(ms, pull)
            if (moving || pull.out != told) {
                told = pull.out
                follow()
                invalidate()
                onMoved(pull.share)
            }
            if (!moving && !pull.opening && pull.out == 0f) post { if (!pull.opening && !pull.held && pull.out == 0f) gone() }
            if (moving || more) postOnAnimation(this) else stepping = false
        }
    }

    /** Moves the page on from the next picture. */
    protected fun kick() {
        if (stepping) return
        stepping = true
        postOnAnimation(step)
    }

    /** One step of the motion. Return true while more are needed. */
    protected open fun stepped(ms: Float, pull: Pull): Boolean = false

    /** Keeps what lies below from drawing where this page is. Returns false if nothing of it can be seen. */
    fun cut(canvas: Canvas): Boolean {
        if (visibility != VISIBLE || pull.out <= 0f) return true
        if (!partly) return false
        if (side != Side.POINT) canvas.clipOutPath(edge.shape)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (inGlass) return
        val fade = if (side == Side.POINT) (pull.share * 255).toInt() else 255
        shade.color = if (backdrop == null) tint or (255 shl 24) else tint
        shade.alpha = shade.alpha * fade / 255
        paint.alpha = fade
        val w = width.toFloat()
        val h = height.toFloat()
        if (side == Side.POINT || !partly) {
            glassOn(canvas)?.takeIf { it.own }?.let { glass ->
                if (fade < 255) canvas.saveLayerAlpha(0f, 0f, w, h, fade) else canvas.save()
                canvas.scale(unit, unit)
                begin(glass, -ground.x, -ground.y)
                glass.cover(canvas, false)
                glass.end()
                canvas.restore()
                return
            }
            if (backdrop != null) canvas.drawRect(0f, 0f, w, h, paint)
            canvas.drawRect(0f, 0f, w, h, shade)
            return
        }
        glassOn(canvas)?.let { glass ->
            canvas.save()
            canvas.scale(unit, unit)
            begin(glass, -ground.x, -ground.y)
            glass.sheet(canvas, side, pull.out, pull.bulge, pull.across * (if (side == Side.LEFT) h else w) / unit, pull.share)
            glass.end()
            canvas.restore()
            return
        }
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
                val lag = LAG * left
                canvas.translate(if (side == Side.LEFT) -lag else 0f, if (side == Side.TOP) -lag else if (side == Side.BOTTOM) lag else 0f)
            }
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(state)
        if (side == Side.POINT || inGlass || glassOn(canvas) != null) return
        edge.shine(canvas, pull.share, unit)
    }

    // ---- opening and closing ----

    private fun appear() {
        measureTravel()
        if (visibility != VISIBLE) {
            pull.jump(false)
            told = -1f
            if (width > 0) edge.trace(pull, width.toFloat(), height.toFloat(), unit)
            visibility = VISIBLE
        }
        lastFrame = SystemClock.uptimeMillis()
        kick()
    }

    /** The finger takes the page. */
    fun grab() {
        appear()
        pull.grab()
    }

    fun drag(by: Float, across: Float) {
        pull.drag(by, across)
        kick()
    }

    fun letGo(speed: Float) {
        pull.letGo(speed)
        if (pull.opening) opening() else closing()
        kick()
    }

    private fun opening() {
        if (!inGlass) Where.glass?.arrive()
        opened()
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
        opening()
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
        kick()
    }

    /** The page has decided to open, or to close. */
    protected open fun opened() {}
    protected open fun closing() {}

    private fun gone() {
        if (visibility != VISIBLE) return
        visibility = INVISIBLE
        left()
        onClosed()
    }

    /** The page is off the screen. */
    protected open fun left() {}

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
                    kick()
                } else {
                    letGo(if (event.eventTime - lastTime > 70) 0f else speed)
                }
            }
        }
        return true
    }

    private companion object {
        /** How far the page itself stays behind its edge. */
        const val LAG = 0.30f
    }
}

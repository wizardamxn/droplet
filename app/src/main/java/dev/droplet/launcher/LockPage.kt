package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * What Droplet shows over the lock screen: the wallpaper, and on it a column of glass that a swipe up lifts away.
 * It only knows how to look and move. Unlocking is Android's.
 */
@SuppressLint("ViewConstructor")
class LockPage(context: Context, private val unlock: () -> Unit) : FrameLayout(context), Backing {

    private val unit = resources.displayMetrics.density
    private val column = LinearLayout(context)
    private val list = PageView(context, SIDE, 12f)
    private val foot = PageView(context, SIDE, 0f)
    private val ground = Ground()
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val whole = RectF()
    private val pieces = ArrayList<View>()
    private var wall: Bitmap? = null
    private var art: GlassArt? = null

    /** How far the column is lifted, in dp. */
    private val lift = Spring(260f, 0.82f)
    private var held = false
    private var moving = false
    private var lastFrame = 0L

    /** Cards and the clock. */
    val page: Page get() = list.page

    init {
        setWillNotDraw(false)
        isClickable = true
        column.orientation = LinearLayout.VERTICAL
        column.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        column.addView(foot, LinearLayout.LayoutParams(MATCH_PARENT, (FOOT * unit).toInt()))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        for (p in listOf(list.page, foot.page)) p.closesUpwards = true
    }

    fun style(art: GlassArt, wall: Bitmap, soft: Bitmap, below: Block) {
        this.art = art
        this.wall = wall
        ground.soft = soft
        ground.window = 0.9f
        // Lighter than on the pages of the home screen, because the wallpaper itself lies around the cards.
        ground.shade = GlassArt.alpha(art.theme.panelColor, (art.theme.panelColor ushr 24) / 255f * 0.80f)
        foot.page.show(listOf(below))
        relight()
        invalidate()
    }

    /** Something in the row at the bottom changed. */
    fun footChanged() = foot.invalidate()

    fun relight() {
        for (piece in pieces) piece.invalidate()
    }

    override fun watch(piece: View) {
        if (piece !in pieces) pieces.add(piece)
    }

    override fun glassOn(canvas: Canvas): LiveGlass? =
        Where.glass?.takeIf { canvas.isHardwareAccelerated && ground.soft != null && art != null && width > 0 }

    override fun begin(glass: LiveGlass, x: Float, y: Float): Boolean =
        glass.begin(ground, art!!.theme, width / unit, height / unit, x, y)

    override fun onDraw(canvas: Canvas) {
        val wall = wall ?: return
        // The picture lives on the graphics chip, so nothing else can draw it.
        if (!canvas.isHardwareAccelerated && wall.config == Bitmap.Config.HARDWARE) return
        whole.set(0f, 0f, width.toFloat(), height.toFloat())
        val own = glassOn(canvas)?.takeIf { it.own }
        if (own == null) {
            canvas.drawBitmap(wall, null, whole, picture)
        } else {
            canvas.save()
            canvas.scale(unit, unit)
            begin(own, 0f, 0f)
            own.cover(canvas, true)
            own.end()
            canvas.restore()
        }
        // It gets darker as the column leaves, like the question for your PIN that follows.
        // Flat glass is clear, so without the live kind the wallpaper is always a little darker behind the words.
        val dark = maxOf(if (glassOn(canvas) == null) 0.42f else 0f, 0.70f * share)
        if (dark <= 0f) return
        shade.color = GlassArt.alpha(art?.theme?.panelColor ?: return, dark)
        canvas.drawRect(whole, shade)
    }

    /** Called once, when the page has been on screen for a moment and nothing went wrong. */
    var onSeen: (() -> Unit)? = null

    /** Called for every picture. */
    var onDrawn: () -> Unit = {}

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (wall == null) return
        onDrawn()
        onSeen?.let { postDelayed({ it() }, 500) }
        onSeen = null
    }

    private val share: Float get() = if (height == 0) 0f else (lift.value * unit / (height * 0.5f)).coerceIn(0f, 1f)

    // ---- the swipe up ----

    private val step = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            if (!held) moving = lift.advance((now - lastFrame).coerceIn(1, 34).toFloat(), 0.3f)
            lastFrame = now
            place()
            if (moving && !held) postOnAnimation(this) else moving = false
        }
    }

    private fun place() {
        column.translationY = -lift.value * unit
        column.alpha = 1f - share
        relight()
        invalidate()
    }

    private fun go() {
        if (moving) return
        moving = true
        lastFrame = SystemClock.uptimeMillis()
        postOnAnimation(step)
    }

    /** Puts everything back, because it stays locked or was locked again. */
    fun settle(quickly: Boolean = false) {
        held = false
        if (quickly) {
            lift.jump(0f)
            place()
            return
        }
        lift.goal = 0f
        go()
    }

    private var downX = 0f
    private var downY = 0f
    private var decided = false
    private var taken = false
    private var speed = 0f
    private var last = 0f
    private var lastTime = 0L

    private fun watchFinger(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                decided = false
                taken = false
            }
            MotionEvent.ACTION_MOVE -> if (!decided) {
                val dx = (e.x - downX) / unit
                val dy = (e.y - downY) / unit
                if (maxOf(abs(dx), abs(dy)) <= HomeTouch.SLOP) return
                decided = true
                val below = if (downY > height - paddingBottom - FOOT * unit) foot else list
                if (below.page.leaves(dx, dy)) {
                    taken = true
                    held = true
                    downY = e.y
                    speed = 0f
                    last = 0f
                    lastTime = e.eventTime
                }
            }
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        watchFinger(e)
        return taken
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!taken) {
            if (e.actionMasked != MotionEvent.ACTION_DOWN) watchFinger(e)
            if (!taken) return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val up = (downY - e.y) / unit
                val dt = e.eventTime - lastTime
                if (dt > 0) speed = speed * 0.35f + (up - last) / dt * 0.65f
                last = up
                lastTime = e.eventTime
                lift.jump(up.coerceAtLeast(0f))
                place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                taken = false
                held = false
                val quick = if (e.eventTime - lastTime > 70) 0f else speed
                val opens = e.actionMasked == MotionEvent.ACTION_UP && (quick > 0.45f || (last > 130f && quick > -0.2f))
                lift.speed = quick.coerceIn(-4f, 4f) * 1000f
                lift.goal = if (opens) height / unit * 0.5f else 0f
                go()
                if (opens) unlock()
            }
        }
        return true
    }

    companion object {
        /** The room on both sides. */
        const val SIDE = 20f

        /** The row with the torch and the camera. */
        private const val FOOT = 96f
    }
}

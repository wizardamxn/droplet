package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout

/** Shows a [MenuCard] over everything else, on a blurred picture of the screen behind it. */
@SuppressLint("ViewConstructor")
class GlassMenu(private val activity: Activity) : FrameLayout(activity) {

    private val unit = resources.displayMetrics.density
    private val input = EditText(activity)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val whole = RectF()
    private val shade = Paint()
    private val light = TouchLight()
    private val ground = Ground()
    private val grow = Spring(420f, 0.74f)
    private val fade = Spring(520f, 1f)
    private var art: GlassArt? = null
    private var fonts: Fonts? = null
    private var card: MenuCard? = null
    private var anchor: MenuCard.Anchor? = null
    private var keep: ((Canvas) -> Unit)? = null
    private var frost: Bitmap? = null
    private var lastFrame = 0L
    private var onMiss: () -> Unit = {}

    val isOpen: Boolean get() = visibility == VISIBLE && fade.goal == 1f

    /** What was written in the line, without spaces around it. */
    val written: String get() = input.text.toString().trim()

    init {
        visibility = INVISIBLE
        isClickable = true
        setWillNotDraw(false)
        input.visibility = View.GONE
        input.setSingleLine(true)
        input.textSize = 16f
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        input.filters = arrayOf(InputFilter.LengthFilter(24))
        input.setPadding((20 * unit).toInt(), 0, (20 * unit).toInt(), 0)
        addView(input, LayoutParams(0, 0))
    }

    fun style(art: GlassArt, fonts: Fonts) {
        this.art = art
        this.fonts = fonts
        input.setTextColor(art.textColor)
        input.typeface = fonts.weight(500)
        input.background = GradientDrawable().apply {
            cornerRadius = 25 * unit
            setColor(Color.argb(56, 255, 255, 255))
            setStroke(unit.toInt().coerceAtLeast(1), Color.argb(120, 255, 255, 255))
        }
        if (isOpen) close()
    }

    /**
     * @param frost the blurred screen, or null to only darken it
     * @param keep draws the thing the menu belongs to again, so it stays sharp. Its canvas is in dp
     */
    fun show(card: MenuCard, anchor: MenuCard.Anchor?, frost: Bitmap?, keep: ((Canvas) -> Unit)?, onMiss: () -> Unit = {}) {
        this.card = card
        this.anchor = anchor
        this.frost = frost
        this.keep = keep
        this.onMiss = onMiss
        // One menu that follows another takes over its blurred background.
        if (visibility != VISIBLE) fade.jump(0f)
        visibility = VISIBLE
        grow.jump(0f)
        grow.goal = 1f
        fade.goal = 1f
        lastFrame = SystemClock.uptimeMillis()
        place()
        if (card.field != null) {
            input.visibility = View.VISIBLE
            input.setText(card.field)
            input.selectAll()
            input.requestFocus()
            input.post { keyboard().showSoftInput(input, 0) }
            input.setOnEditorActionListener { _, _, _ ->
                card.buttonOne()?.let { pick(it) }
                true
            }
        } else {
            input.visibility = View.GONE
        }
        invalidate()
    }

    fun close(quickly: Boolean = false) {
        if (visibility != VISIBLE) return
        if (input.visibility == View.VISIBLE) {
            keyboard().hideSoftInputFromWindow(windowToken, 0)
            input.clearFocus()
            input.visibility = View.GONE
        }
        if (quickly) {
            gone()
            return
        }
        fade.goal = 0f
        grow.goal = 0.7f
        invalidate()
    }

    private fun gone() {
        visibility = INVISIBLE
        fade.jump(0f)
        card = null
        keep = null
        frost = null
    }

    private fun pick(choice: Choice) {
        close()
        choice.act()
    }

    private fun place() {
        val c = card ?: return
        if (width == 0) return
        c.place(width / unit, paddingTop / unit, (height - paddingBottom) / unit, anchor)
        val b = c.fieldBox
        val p = input.layoutParams as LayoutParams
        p.width = (b.width() * unit).toInt()
        p.height = (b.height() * unit).toInt()
        // The view adds its own padding to a child's place, so take it off again.
        input.translationX = b.left * unit - paddingLeft
        input.translationY = b.top * unit - paddingTop
        input.layoutParams = p
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        place()
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        super.setPadding(left, top, right, bottom)
        // The keyboard came or went.
        place()
        invalidate()
    }

    override fun computeScroll() {
        val now = SystemClock.uptimeMillis()
        val ms = (now - lastFrame).coerceIn(1, 34).toFloat()
        lastFrame = now
        val a = grow.advance(ms, 0.002f)
        val b = fade.advance(ms, 0.004f)
        input.alpha = fade.value.coerceIn(0f, 1f)
        val lit = light.advance(ms)
        if (a || b || lit) postInvalidateOnAnimation()
        if (!b && fade.goal == 0f) post { if (fade.goal == 0f) gone() }
    }

    override fun onDraw(canvas: Canvas) {
        val c = card ?: return
        val art = art ?: return
        val f = fade.value.coerceIn(0f, 1f)
        whole.set(0f, 0f, width.toFloat(), height.toFloat())
        frost?.let {
            picture.alpha = (f * 255).toInt()
            canvas.drawBitmap(it, null, whole, picture)
        }
        shade.color = GlassArt.alpha(art.theme.panelColor, f * if (frost == null) 0.72f else 0.34f)
        canvas.drawRect(whole, shade)
        canvas.save()
        canvas.scale(unit, unit)
        val glass = Where.glass?.takeIf { canvas.isHardwareAccelerated }
        ground.soft = frost ?: glass?.plain
        // Without a picture of the screen, the wallpaper stands in for it.
        ground.shade = GlassArt.alpha(art.theme.panelColor, if (frost == null) 0.50f else 0.34f)
        fun lay(zoom: Float, x: Float, y: Float): Boolean {
            ground.zoom = zoom
            ground.x = x * (1f - zoom)
            ground.y = y * (1f - zoom)
            return glass != null && glass.begin(ground, art.theme, width / unit, height / unit, 0f, 0f)
        }
        var shining = false
        keep?.let {
            canvas.saveLayerAlpha(0f, 0f, width / unit, height / unit, (f * 255).toInt())
            shining = lay(1f, 0f, 0f)
            it(canvas)
            glass?.end()
            canvas.restore()
        }
        val s = 0.42f + 0.58f * grow.value
        canvas.saveLayerAlpha(0f, 0f, width / unit, height / unit, (f * 255).toInt())
        canvas.scale(s, s, c.fromX, c.fromY)
        if (lay(s, c.fromX, c.fromY)) shining = true
        val live = glass?.on == true
        c.draw(canvas)
        glass?.end()
        if (!live) light.light(canvas) { c.draw(it) }
        canvas.restore()
        canvas.restore()
        if (shining) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val c = card ?: return true
        if (fade.goal == 0f) return true
        val x = event.x / unit
        val y = event.y / unit
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                light.press(x, y)
                Where.glass?.light?.press(x, y)
            }
            MotionEvent.ACTION_MOVE -> {
                light.move(x, y, false)
                Where.glass?.light?.move(x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                light.letGo()
                Where.glass?.light?.letGo()
            }
        }
        invalidate()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> c.press(x, y)
            MotionEvent.ACTION_UP -> {
                val choice = c.choose(x, y)
                if (choice != null) {
                    performClick()
                    pick(choice)
                } else if (!c.box.contains(x, y)) {
                    close()
                    onMiss()
                }
            }
            MotionEvent.ACTION_CANCEL -> c.press(-1f, -1f)
        }
        return true
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
}

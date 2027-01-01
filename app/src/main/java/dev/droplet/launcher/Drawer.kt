package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/** The drawing a theme has for an app, such as the camera, and the colour of its glass. */
class Face(val role: String, val drawing: String, val rgb: FloatArray)

/**
 * Every installed app in glass droplets, with a search box. Also used to pick an app for a place.
 * The droplets are the same as on the home pages: [glass] draws them, together with the sheet they are on.
 */
@SuppressLint("ViewConstructor")
class Drawer(
    private val activity: Activity,
    private val apps: Apps,
    private val glass: GlassRenderer,
    /** Asks for one new picture of the glass while [leads] is true, and otherwise for as many as it needs. */
    private val picture: () -> Unit
) : Overlay(activity, Side.BOTTOM) {

    private val title = TextView(activity)
    private val search = EditText(activity)
    private val view = ShelfView(activity)
    private var shelf: Shelf? = null
    private var words: ShelfWords? = null
    private var shown: List<AppEntry> = emptyList()
    private var art: GlassArt? = null
    private var pick: (AppEntry) -> Unit = {}

    /** Where on the screen the droplet is that was just tapped, in pixels. Null if an app was chosen with the keyboard. */
    var tapped: Rect? = null
        private set

    /** Called for a long press on an app, with the middle and the radius of its droplet on the screen in dp. */
    var onHold: (AppEntry, Float, Float, Float) -> Unit = { _, _, _, _ -> }

    /** Apps that the theme has a drawing for, by their key. */
    var faces: Map<String, Face> = emptyMap()

    /** Notifications per package, shown as badges. */
    var badges: Map<String, Int> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                filter(false)
            }
        }

    init {
        val column = LinearLayout(activity)
        column.orientation = LinearLayout.VERTICAL
        title.textSize = 20f
        title.setPadding(px(26), px(14), px(26), 0)
        column.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        search.hint = "Search apps"
        search.setSingleLine(true)
        search.textSize = 16f
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        search.setPadding(px(24), 0, px(24), 0)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = filter(true)
        })
        search.setOnEditorActionListener { _, _, _ ->
            tapped = null
            shown.firstOrNull()?.let { pick(it) }
            true
        }
        val place = LinearLayout.LayoutParams(MATCH_PARENT, px(52))
        place.setMargins(px(20), px(14), px(20), px(4))
        column.addView(search, place)
        column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        view.page.closesDownwards = true
    }

    override fun leaves(x: Float, y: Float, dx: Float, dy: Float): Boolean {
        // The part above the apps does not scroll, so a swipe down there always moves the page.
        if (y * unit < view.top) return dy > abs(dx)
        return view.page.leaves(dx, dy)
    }

    fun style(art: GlassArt, fonts: Fonts) {
        this.art = art
        // The names are written on the drawing thread, which needs tools of its own.
        words = ShelfWords(GlassArt(art.theme, unit) { fonts.weight(it) }, fonts.weight(600), unit)
        val color = art.textColor
        title.setTextColor(color)
        title.typeface = fonts.weight(600)
        search.setTextColor(color)
        search.typeface = fonts.weight(500)
        search.setHintTextColor(GlassArt.alpha(color, 0.75f))
        search.background = GradientDrawable().apply {
            cornerRadius = 26 * unit
            setColor(Color.argb(46, 255, 255, 255))
            setStroke(px(1), Color.argb(90, 255, 255, 255))
        }
        filter(false)
    }

    /** Fills the page with all apps. An empty [heading] leaves the space for the apps. */
    fun prepare(heading: String, onPick: (AppEntry) -> Unit) {
        title.text = heading
        title.visibility = if (heading.isEmpty()) View.GONE else View.VISIBLE
        pick = onPick
        // Changing the text makes a new list by itself.
        if (search.text.isNotEmpty()) search.setText("") else filter(true)
    }

    fun open(heading: String, withKeyboard: Boolean, onPick: (AppEntry) -> Unit) {
        prepare(heading, onPick)
        reveal()
        if (withKeyboard) {
            search.requestFocus()
            search.post { keyboard().showSoftInput(search, 0) }
        }
    }

    override fun closing() {
        keyboard().hideSoftInputFromWindow(windowToken, 0)
        search.clearFocus()
    }

    /** Call after apps were installed or removed. */
    fun refresh() = filter(false)

    private fun filter(fromTop: Boolean) {
        val art = art ?: return
        val words = words ?: return
        val here = Locale.getDefault()
        val typed = search.text.toString().trim().lowercase(here)
        // Names that start with the search come first.
        shown = apps.all.filter { typed in it.label.lowercase(here) }
            .sortedBy { if (it.label.lowercase(here).startsWith(typed)) 0 else 1 }
        val edition = apps.edition
        val list = Shelf(art.theme, shown.map { app ->
            val face = faces[app.key]
            ShelfIcon(
                if (face != null) "drawing ${face.role}" else "$edition ${app.key}", app.label, face?.rgb ?: Theme.CLEAR,
                badges[app.component.packageName] ?: 0
            ) { face?.drawing ?: apps.icon(app) }
        }, words)
        shelf = list
        glass.shelf = list
        fill(fromTop)
        if (leads) nudge() else picture()
    }

    /** Puts the rows under the finger. Their height depends on the screen, and this page is just as high. */
    private fun fill(fromTop: Boolean) {
        val art = art ?: return
        val list = shelf ?: return
        if (height == 0) return
        val high = ShelfBlock.rowPixels(list, height)
        val blocks = ArrayList<Block>()
        val some = shown
        for (row in 0 until list.rows) {
            blocks.add(ShelfBlock(list, row, high, unit, { glass.shelfRow(row) }, { i ->
                tapped = spotOf(row, i - row * list.columns, high)
                pick(some[i])
            }, { i, d, y ->
                val at = view.spot(d.homeX, y - view.page.scroll)
                onHold(some[i], at[0], at[1], d.radius)
            }))
        }
        if (some.isEmpty()) {
            val typed = search.text.toString().trim()
            val (head, text) = if (apps.all.isEmpty()) "One moment" to "Droplet is reading your apps."
            else "Nothing found" to "No app matches \"$typed\"."
            blocks.add(SpaceBlock(16f))
            blocks.add(InsetBlock(MessageBlock(art, head, text, emptyList()), 20f))
        }
        blocks.add(SpaceBlock(20f))
        view.page.show(blocks, fromTop)
    }

    private fun spotOf(row: Int, column: Int, high: Int): Rect? {
        val d = glass.shelfRow(row)?.droplets?.getOrNull(column) ?: return null
        val at = view.spot(d.homeX, row * high / unit + d.homeY - view.page.scroll)
        return around(at[0], at[1], d.radius, unit)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h != oldh) fill(false)
    }

    // ---- together with the glass ----

    override val inGlass: Boolean get() = true

    /** True while the page is on screen, and so decides when the glass is drawn. */
    val leads: Boolean get() = visibility == VISIBLE

    private var asked = false

    /** Something on the glass has changed. */
    fun nudge() {
        if (!leads) return
        asked = true
        kick()
    }

    override fun stepped(ms: Float, pull: Pull): Boolean {
        val scrolls = view.page.advance(ms)
        val s = glass.sheet
        val at = IntArray(2)
        view.getLocationInWindow(at)
        val changed = s.out != pull.out || s.bulge != pull.bulge || s.scroll != view.page.scroll || s.top != at[1]
        s.top = at[1]
        s.scroll = view.page.scroll
        s.bulge = pull.bulge
        s.across = pull.across
        s.share = pull.share
        s.out = pull.out
        // One picture for each step, until nothing on the glass moves any more.
        val more = scrolls || changed || asked || !glass.rested
        asked = false
        if (more) {
            glass.expect()
            picture()
        }
        return more
    }

    override fun left() {
        glass.sheet.out = 0f
        glass.sheet.share = 0f
        picture()
    }

    /** The list for the finger. What it shows is part of the glass, except for a message when nothing is found. */
    private inner class ShelfView(context: Context) : View(context) {

        val page: Page = Page(0f, 0f) {
            invalidate()
            nudge()
        }

        private val hold = Runnable {
            if (page.hold()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        fun spot(x: Float, y: Float): FloatArray {
            val at = IntArray(2)
            getLocationInWindow(at)
            return floatArrayOf(x + at[0] / unit, y + at[1] / unit)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = page.resize(w / unit, h / unit)

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(unit, unit)
            page.draw(canvas)
            canvas.restore()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x / unit
            val y = event.y / unit
            val at = spot(x, y)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    page.down(x, y, event.eventTime)
                    glass.light.press(at[0], at[1])
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(HomeTouch.HOLD))
                }
                MotionEvent.ACTION_MOVE -> {
                    page.move(x, y, event.eventTime)
                    glass.light.move(at[0], at[1])
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(hold)
                    glass.light.letGo()
                    page.up(x, y, event.eventTime)
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    glass.light.letGo()
                    page.cancel()
                }
            }
            nudge()
            return true
        }
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private fun px(dp: Int) = (dp * unit).toInt()
}

/** The square around a droplet, from dp to pixels. */
fun around(x: Float, y: Float, radius: Float, unit: Float) = Rect(
    ((x - radius) * unit).toInt(), ((y - radius) * unit).toInt(), ((x + radius) * unit).toInt(), ((y + radius) * unit).toInt()
)

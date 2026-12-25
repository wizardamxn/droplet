package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/** Every installed app in glass droplets, with a search box. Also used to pick an app for a place. */
@SuppressLint("ViewConstructor")
class Drawer(private val activity: Activity, private val apps: Apps) : Overlay(activity, Side.BOTTOM) {

    private val title = TextView(activity)
    private val search = EditText(activity)
    private val view = PageView(activity, 14f, 10f)
    private var shown: List<AppEntry> = emptyList()
    private var art: GlassArt? = null
    private var pick: (AppEntry) -> Unit = {}

    /** Called for a long press on an app, with the middle of its icon on the screen in dp and its outline's number. */
    var onHold: (AppEntry, Float, Float, Int) -> Unit = { _, _, _, _ -> }

    /** Notifications per package, shown as badges. */
    var badges: Map<String, Int> = emptyMap()
        set(value) {
            if (field != value) {
                field = value
                if (isOpen) filter(false)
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
        if (isOpen) filter(false)
    }

    /** Fills the page with all apps. An empty [heading] leaves the space for the apps. */
    fun prepare(heading: String, onPick: (AppEntry) -> Unit) {
        title.text = heading
        title.visibility = if (heading.isEmpty()) View.GONE else View.VISIBLE
        pick = onPick
        search.setText("")
        filter(true)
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

    /** Draws the first icons once without showing them, so the first swipe is as smooth as the next ones. */
    fun warmUp(canvas: Canvas) = view.page.draw(canvas)

    /** Call after apps were installed or removed. */
    fun refresh() = filter(false)

    private fun filter(fromTop: Boolean) {
        val art = art ?: return
        val here = Locale.getDefault()
        val words = search.text.toString().trim().lowercase(here)
        // Names that start with the search come first.
        shown = apps.all.filter { words in it.label.lowercase(here) }
            .sortedBy { if (it.label.lowercase(here).startsWith(words)) 0 else 1 }
        val blocks = ArrayList<Block>()
        for ((row, some) in shown.chunked(COLUMNS).withIndex()) {
            val tiles = some.map { app ->
                Tile(app.label, { apps.icon(app) }, null, Theme.CLEAR, badges[app.component.packageName] ?: 0)
            }
            blocks.add(TilesBlock(art, tiles, COLUMNS, row * COLUMNS, { pick(some[it]) }, { i, x, y ->
                val at = view.spot(x, y)
                onHold(some[i], at[0], at[1], row * COLUMNS + i)
            }))
        }
        if (shown.isEmpty()) {
            val (head, text) = if (apps.all.isEmpty()) "One moment" to "Droplet is reading your apps."
            else "Nothing found" to "No app matches \"$words\"."
            blocks.add(MessageBlock(art, head, text, emptyList()))
        }
        blocks.add(SpaceBlock(20f))
        view.page.show(blocks, fromTop)
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private fun px(dp: Int) = (dp * unit).toInt()

    private companion object {
        const val COLUMNS = 4
    }
}

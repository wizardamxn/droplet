package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** A page for widgets from your other apps. */
@SuppressLint("ViewConstructor")
class WidgetPage(private val activity: Activity, private val widgets: Widgets) : Overlay(activity, Side.LEFT) {

    private class Item(val id: Int, var height: Int)

    private val saved = activity.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    private val items = ArrayList<Item>()
    private val head = PageView(activity, 20f, 6f)
    private val column = LinearLayout(activity)
    private var art: GlassArt? = null
    private var editing = false
    private var ready = false

    init {
        val list = JSONArray(saved.getString("list", "[]"))
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            items.add(Item(o.getInt("id"), o.getInt("height")))
        }
        val outer = LinearLayout(activity)
        outer.orientation = LinearLayout.VERTICAL
        outer.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, px(66)))
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(px(20), px(6), px(20), px(24))
        val scroller = ScrollView(activity)
        scroller.isVerticalScrollBarEnabled = false
        // What lies behind the glass stays in place while the list moves.
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> if (Where.glass != null) relight() }
        scroller.addView(column, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        outer.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(outer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun style(art: GlassArt) {
        this.art = art
        ready = false
        if (isOpen) fill()
    }

    /** Builds the page if it is not ready. Widgets take a moment, so call this before they are needed. */
    fun prepare() {
        if (ready && !editing) return
        editing = false
        fill()
    }

    /** Build the page again next time, for example after an app was removed. */
    fun stale() {
        ready = false
    }

    fun open() {
        prepare()
        reveal()
    }

    override fun leaves(x: Float, y: Float, dx: Float, dy: Float) = dx < 0f && -dx > abs(dy) * 1.2f

    private fun fill() {
        val art = art ?: return
        ready = true
        head.page.show(listOf(HeaderBlock(art, "Widgets") { close() }))
        column.removeAllViews()
        for (item in items.toList()) {
            val info = widgets.about(item.id)
            if (info == null) {
                // Its app was removed.
                drop(item)
                continue
            }
            val view = widgets.view(item.id, info)
            if (view != null) {
                widgets.tellSize(view, (resources.displayMetrics.widthPixels / unit).toInt() - 40, item.height)
                column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, px(item.height)).apply { bottomMargin = px(12) })
            } else {
                row(listOf(MessageBlock(
                    art, "This widget does not work here", widgets.problem(item.id) ?: "Android could not open it.",
                    listOf("Remove" to { drop(item); fill() }, "Try again" to { widgets.retry(item.id); fill() })
                )), 150)
            }
            if (editing) row(
                listOf(ButtonsBlock(art, listOf(
                    "Smaller" to { resize(item, -40) }, "Bigger" to { resize(item, 40) }, "Remove" to { drop(item); fill() }
                ))), 62
            )
        }
        if (items.isEmpty()) {
            row(listOf(MessageBlock(art, "No widgets yet", "Add a widget from any app on your phone, such as a calendar or weather.", emptyList())), 130)
        }
        val buttons = ArrayList<Pair<String, () -> Unit>>()
        buttons.add("Add widget" to { widgets.choose(::add) })
        if (items.isNotEmpty()) buttons.add((if (editing) "Done" else "Edit") to { editing = !editing; fill() })
        row(listOf(ButtonsBlock(art, buttons)), 66)
    }

    private fun row(blocks: List<Block>, height: Int) {
        val view = PageView(activity, 0f, 4f)
        view.page.show(blocks)
        column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, px(height)).apply { bottomMargin = px(8) })
    }

    private fun resize(item: Item, by: Int) {
        item.height = (item.height + by).coerceIn(80, 560)
        save()
        fill()
    }

    private fun drop(item: Item) {
        widgets.delete(item.id)
        items.remove(item)
        save()
    }

    private fun save() {
        val list = JSONArray()
        for (i in items) list.put(JSONObject().put("id", i.id).put("height", i.height))
        saved.edit().putString("list", list.toString()).apply()
    }

    private fun add(id: Int) {
        val info = widgets.about(id) ?: return
        items.add(Item(id, widgets.least(info).second.toInt().coerceIn(100, 400)))
        save()
        fill()
        reveal()
    }

    private fun px(dp: Int) = (dp * unit).toInt()
}

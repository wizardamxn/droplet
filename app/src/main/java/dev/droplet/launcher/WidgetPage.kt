package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** A page for widgets from your other apps. */
@SuppressLint("ViewConstructor")
class WidgetPage(private val activity: Activity, private val work: (() -> Unit) -> Unit) : Overlay(activity, Side.LEFT) {

    private class Item(val id: Int, var height: Int)

    private val manager = AppWidgetManager.getInstance(activity)
    private val host = AppWidgetHost(activity.applicationContext, HOST)
    private val saved = activity.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    private val items = ArrayList<Item>()
    private val head = PageView(activity, 20f, 6f)
    private val column = LinearLayout(activity)
    private var art: GlassArt? = null
    private var editing = false
    private var ready = false

    /** Shows a page to pick from, or puts it away for null. Says false if the page was closed in the meantime. */
    var onPick: (blocks: List<Block>?, first: Boolean) -> Boolean = { _, _ -> false }
    private val previews = ConcurrentHashMap<String, Bitmap>()
    private var choosing = 0

    /** The widget that is waiting for a permission or for its own settings page. */
    private var waiting = 0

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

    fun startListening() = try {
        host.startListening()
    } catch (e: RuntimeException) {
        // One broken widget must not stop the home screen.
    }

    fun stopListening() = try {
        host.stopListening()
    } catch (e: RuntimeException) {
        // The same.
    }

    private fun fill() {
        val art = art ?: return
        ready = true
        head.page.show(listOf(HeaderBlock(art, "Widgets") { close() }))
        column.removeAllViews()
        for (item in items.toList()) {
            val info = manager.getAppWidgetInfo(item.id)
            if (info == null) {
                // Its app was removed.
                drop(item)
                continue
            }
            try {
                val view = host.createView(activity.applicationContext, item.id, info)
                view.clipToOutline = true
                view.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, 24 * unit)
                }
                val wide = (resources.displayMetrics.widthPixels / unit).toInt() - 40
                @Suppress("DEPRECATION")
                view.updateAppWidgetSize(null, wide, item.height, wide, item.height)
                column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, px(item.height)).apply { bottomMargin = px(12) })
            } catch (e: RuntimeException) {
                row(listOf(MessageBlock(art, "This widget did not open", "Remove it and add it again.", emptyList())), 120)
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
        buttons.add("Add widget" to { choose() })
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
        host.deleteAppWidgetId(item.id)
        items.remove(item)
        save()
    }

    private fun save() {
        val list = JSONArray()
        for (i in items) list.put(JSONObject().put("id", i.id).put("height", i.height))
        saved.edit().putString("list", list.toString()).apply()
    }

    // ---- adding: pick, allow, set up ----

    private class Found(val app: String, val icon: Bitmap?, val name: String, val info: AppWidgetProviderInfo)

    private fun choose() {
        val art = art ?: return
        val turn = ++choosing
        val wait = MessageBlock(art, "One moment", "Reading the widgets on your phone.", emptyList())
        onPick(listOf(HeaderBlock(art, "Add a widget") { onPick(null, false) }, wait), true)
        work {
            val all = find()
            post { if (turn == choosing) list(all) }
            // The pictures take longer, so they arrive a few at a time.
            for ((i, f) in all.withIndex()) {
                if (turn != choosing) return@work
                preview(f.info)
                if (i % 6 == 5 || i == all.size - 1) post { if (turn == choosing) list(all) }
            }
        }
    }

    private fun find(): List<Found> {
        val packages = activity.packageManager
        val icons = HashMap<String, Bitmap?>()
        return manager.installedProviders.map { info ->
            val from = info.provider.packageName
            val about = try { packages.getApplicationInfo(from, 0) } catch (e: PackageManager.NameNotFoundException) { null }
            val app = about?.let { packages.getApplicationLabel(it).toString() } ?: from
            val icon = icons.getOrPut(from) { about?.let { paint(packages.getApplicationIcon(it), 112) } }
            Found(app, icon, info.loadLabel(packages)?.trim().orEmpty().ifEmpty { app }, info)
        }.sortedWith(compareBy({ it.app.lowercase() }, { it.name.lowercase() }))
    }

    private fun preview(info: AppWidgetProviderInfo) {
        try {
            val drawable = info.loadPreviewImage(activity, 0) ?: return
            paint(drawable, (104 * unit).toInt())?.let { previews[info.provider.flattenToString()] = it }
        } catch (e: Exception) {
            // A widget without a readable picture is still fine to add.
        }
    }

    /** Draws a picture so that its longer side is [most] pixels. */
    private fun paint(d: Drawable, most: Int): Bitmap? {
        val w = d.intrinsicWidth.takeIf { it > 0 } ?: most
        val h = d.intrinsicHeight.takeIf { it > 0 } ?: most
        val scale = most / maxOf(w, h).toFloat()
        val b = Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, b.width, b.height)
        d.draw(Canvas(b))
        return b
    }

    private fun list(all: List<Found>) {
        val art = art ?: return
        val blocks = ArrayList<Block>()
        blocks.add(HeaderBlock(art, "Add a widget") { onPick(null, false) })
        for ((i, group) in all.groupBy { it.info.provider.packageName }.values.withIndex()) {
            val rows = arrayListOf(Row(group[0].app, icon = { group[0].icon }))
            for (f in group) {
                val cells = "${cells(f.info.minWidth)} × ${cells(f.info.minHeight)}"
                rows.add(Row(f.name, cells, preview = { previews[f.info.provider.flattenToString()] }) {
                    choosing++
                    onPick(null, false)
                    add(f.info)
                })
            }
            blocks.add(RowsBlock(art, rows, i))
        }
        if (all.isEmpty()) blocks.add(MessageBlock(art, "No widgets found", "None of your apps has a widget.", emptyList()))
        blocks.add(SpaceBlock(20f))
        // Stop reading pictures once nobody is looking.
        if (!onPick(blocks, false)) choosing++
    }

    /** Android's own rule for how many places a widget takes. */
    private fun cells(size: Int) = ((size / unit + 30f) / 70f).toInt().coerceIn(1, 6)

    private fun add(info: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        waiting = id
        if (manager.bindAppWidgetIdIfAllowed(id, info.provider)) {
            setUp(id)
            return
        }
        val ask = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(ask, ALLOW)
        } catch (e: RuntimeException) {
            host.deleteAppWidgetId(id)
        }
    }

    /** Some widgets have their own settings page that must come first. */
    private fun setUp(id: Int) {
        val info = manager.getAppWidgetInfo(id)
        val optional = info != null && info.widgetFeatures and
            AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0 && Build.VERSION.SDK_INT >= 28
        if (info?.configure == null || optional) {
            finish(id)
            return
        }
        try {
            host.startAppWidgetConfigureActivityForResult(activity, id, 0, SET_UP, null)
        } catch (e: RuntimeException) {
            finish(id)
        }
    }

    private fun finish(id: Int) {
        val info = manager.getAppWidgetInfo(id) ?: return
        items.add(Item(id, (info.minHeight / unit).toInt().coerceIn(100, 400)))
        save()
        fill()
        reveal()
    }

    /** Continues after a permission or settings page. True if the answer was meant for this page. */
    fun onResult(request: Int, ok: Boolean): Boolean {
        if (request != ALLOW && request != SET_UP) return false
        val id = waiting
        waiting = 0
        when {
            id == 0 -> {}
            !ok -> host.deleteAppWidgetId(id)
            request == ALLOW -> {
                waiting = id
                setUp(id)
            }
            else -> finish(id)
        }
        return true
    }

    private fun px(dp: Int) = (dp * unit).toInt()

    private companion object {
        const val HOST = 7001
        const val ALLOW = 71
        const val SET_UP = 72
    }
}

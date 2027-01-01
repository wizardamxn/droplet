package dev.droplet.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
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
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import java.util.concurrent.ConcurrentHashMap

/** Finds, adds and shows widgets of your other apps and Droplet's own, for the widget page and the home pages alike. */
class Widgets(
    private val activity: Activity, private val ui: Handler, private val crashes: Crashes, private val own: OwnWidgets,
    private val work: (() -> Unit) -> Unit
) {

    private val unit = activity.resources.displayMetrics.density
    private val manager = AppWidgetManager.getInstance(activity)
    private val host = object : AppWidgetHost(activity.applicationContext, HOST) {
        override fun onCreateView(context: Context, id: Int, info: AppWidgetProviderInfo?): AppWidgetHostView =
            SafeWidget(context) { e -> broke(id, e) }
    }
    private var art: GlassArt? = null

    /** Shows a page to pick from, or puts it away for null. Says false if the page was closed in the meantime. */
    var onPick: (blocks: List<Block>?, first: Boolean) -> Boolean = { _, _ -> false }
    private val previews = ConcurrentHashMap<String, Bitmap>()
    private var choosing = 0

    /** The widget that is waiting for a permission or for its own settings page, and who gets it then. */
    private var waiting = 0
    private var taker: (Int) -> Unit = {}

    fun style(art: GlassArt) {
        this.art = art
        own.art = art
    }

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

    private fun about(id: Int): AppWidgetProviderInfo? = if (id < 0) null else manager.getAppWidgetInfo(id)

    /** False if the app of this widget is gone. */
    fun exists(id: Int) = own.kind(id) != null || about(id) != null

    fun name(id: Int): String =
        own.kind(id)?.title ?: about(id)?.loadLabel(activity.packageManager)?.trim().orEmpty().ifEmpty { "Widget" }

    /** The smallest size it asks for, in dp. Null if its app is gone. */
    fun least(id: Int): Pair<Float, Float>? =
        own.kind(id)?.let { it.wide to it.tall } ?: about(id)?.let { it.minWidth / unit to it.minHeight / unit }

    // ---- widgets that do not work ----

    /** Widgets with an error since the start. The report has the details. */
    private val broken = HashSet<Int>()

    /** A widget that was on screen has stopped, so something else should take its place. */
    var onBroken: (Int) -> Unit = {}

    private fun broke(id: Int, e: Throwable) {
        broken.add(id)
        crashes.note("Widget ${about(id)?.provider?.flattenToShortString()}", e)
        ui.post { onBroken(id) }
    }

    /** Why a widget is not shown, or null if nothing is wrong with it. */
    fun problem(id: Int): String? = when {
        own.kind(id) != null -> null
        about(id) == null -> "Its app is gone."
        crashes.suspects.isOff(id) -> "It stopped Droplet, so it is turned off."
        id in broken -> "It has an error of its own."
        else -> null
    }

    fun canRetry(id: Int) = about(id) != null && problem(id) != null

    fun retry(id: Int) {
        broken.remove(id)
        crashes.suspects.retry(id)
    }

    private val calm = HashSet<Int>()
    private val allIsWell = Runnable {
        crashes.suspects.survived(calm.toSet())
        calm.clear()
    }

    /** The widget itself. Null if it does not open, and then [problem] tells why. */
    fun view(id: Int): View? = own.kind(id)?.let { own.view(it) } ?: about(id)?.let { view(id, it) }?.let {
        if (it is SafeWidget && canDress(id) && isDressed(id)) DressedWidget(activity, it, own) else it
    }

    private val saved = activity.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    /** Whether Droplet can draw this widget in the look of the theme. */
    fun canDress(id: Int) = about(id)?.provider?.packageName == DressedWidget.PLAYER
    fun isDressed(id: Int) = !saved.getBoolean("plain $id", false)
    fun dress(id: Int, on: Boolean) = saved.edit().apply { if (on) remove("plain $id") else putBoolean("plain $id", true) }.apply()

    /** A widget of another app, with round corners. */
    private fun view(id: Int, info: AppWidgetProviderInfo): AppWidgetHostView? = if (problem(id) != null) null else try {
        // If this stops everything, the next start knows which widget it was.
        crashes.suspects.begin(id)
        calm.add(id)
        ui.removeCallbacks(allIsWell)
        ui.postDelayed(allIsWell, 5000)
        host.createView(activity.applicationContext, id, info).takeUnless { (it as? SafeWidget)?.broken == true }?.apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, 24 * unit)
            }
            // Its size leaves enough space already.
            setPadding(0, 0, 0, 0)
        }
    } catch (e: Throwable) {
        broke(id, e)
        null
    }

    fun tellSize(view: View, wide: Int, tall: Int) = try {
        @Suppress("DEPRECATION")
        ((view as? DressedWidget)?.source ?: view as? AppWidgetHostView)?.updateAppWidgetSize(null, wide, tall, wide, tall)
    } catch (e: RuntimeException) {
        // It is drawn at the right size anyway.
    }

    fun delete(id: Int) {
        if (id < 0) return
        host.deleteAppWidgetId(id)
        dress(id, true)
        broken.remove(id)
        crashes.suspects.forget(id)
    }

    // ---- adding: pick, allow, set up ----

    private class Found(val app: String, val icon: Bitmap?, val name: String, val info: AppWidgetProviderInfo)

    /** Lets you pick a widget. [take] gets its number once it is ready to be shown. */
    fun choose(take: (Int) -> Unit) {
        val art = art ?: return
        taker = take
        val turn = ++choosing
        val wait = MessageBlock(art, "One moment", "Reading the widgets on your phone.", emptyList())
        onPick(listOf(HeaderBlock(art, "Add a widget") { onPick(null, false) }, ours(art), wait), true)
        work {
            val all = find()
            ui.post { if (turn == choosing) list(all) }
            // The pictures take longer, so they arrive a few at a time.
            var last = SystemClock.uptimeMillis()
            for ((i, f) in all.withIndex()) {
                if (turn != choosing) return@work
                preview(f.info)
                if (i < all.size - 1 && SystemClock.uptimeMillis() - last < 350) continue
                last = SystemClock.uptimeMillis()
                ui.post { if (turn == choosing) list(all) }
            }
        }
    }

    /** Droplet's own widgets come first. They are ready at once. */
    private fun ours(art: GlassArt) = RowsBlock(art, listOf(Row("Droplet")) + OwnWidgets.Kind.entries.map { kind ->
        Row(kind.title, kind.cells, kind.glyph) {
            choosing++
            onPick(null, false)
            taker(own.make(kind))
        }
    }, 0)

    private fun find(): List<Found> {
        val packages = activity.packageManager
        val icons = HashMap<String, Bitmap?>()
        return manager.installedProviders.map { info ->
            val from = info.provider.packageName
            val about = try { packages.getApplicationInfo(from, 0) } catch (e: PackageManager.NameNotFoundException) { null }
            val app = about?.let { packages.getApplicationLabel(it).toString() } ?: from
            val icon = icons.getOrPut(from) {
                try {
                    about?.let { paint(packages.getApplicationIcon(it), 112) }
                } catch (e: RuntimeException) {
                    // Some pictures cannot be copied. The name is enough then.
                    null
                }
            }
            Found(app, icon, info.loadLabel(packages)?.trim().orEmpty().ifEmpty { app }, info)
        }.sortedWith(Comparator { a, b ->
            val apps = a.app.compareTo(b.app, true)
            if (apps != 0) apps else a.name.compareTo(b.name, true)
        })
    }

    private fun preview(info: AppWidgetProviderInfo) {
        try {
            val drawable = info.loadPreviewImage(activity, 0) ?: return
            paint(drawable, (104 * unit).toInt())?.let { previews[info.provider.flattenToString()] = it }
        } catch (e: Throwable) {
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
        blocks.add(ours(art))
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
            blocks.add(RowsBlock(art, rows, i + 1))
        }
        if (all.isEmpty()) blocks.add(MessageBlock(art, "No other widgets found", "None of your apps has a widget.", emptyList()))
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
        if (manager.getAppWidgetInfo(id) != null) taker(id) else host.deleteAppWidgetId(id)
    }

    /** Continues after a permission or settings page. True if the answer was meant for a widget. */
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

    private companion object {
        const val HOST = 7001
        const val ALLOW = 71
        const val SET_UP = 72
    }
}

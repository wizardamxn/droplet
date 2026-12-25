package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/** The home screen. */
class HomeActivity : Activity(), GlassRenderer.Listener {

    /** A theme with everything needed to put it on screen. */
    private class Ready(val files: ThemeFiles, val stage: Stage, val fonts: Fonts, val look: List<String>)

    /** How one place on the home screen looks. [picture] is a drawing as text, a bitmap, or a list of those. */
    private class Shown(
        val label: String, val key: String, val picture: Any?, val rgb: FloatArray,
        val app: AppEntry?, val packages: Set<String>
    )

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val settings by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private lateinit var apps: Apps
    private lateinit var themes: ThemeStore
    private lateinit var renderer: GlassRenderer
    private lateinit var surface: GLSurfaceView
    private lateinit var text: HomeText
    private lateinit var places: Places
    private lateinit var drawer: Drawer
    private lateinit var panel: Panel
    private lateinit var folder: Panel
    private lateinit var widgets: WidgetPage
    private lateinit var controls: Controls
    private lateinit var music: MusicWatch
    private lateinit var sheet: Panel
    private lateinit var menu: GlassMenu
    private lateinit var whisper: Whisper
    private lateinit var status: StatusLine
    private lateinit var signal: PhoneSignal
    private lateinit var frost: Frost
    private lateinit var banner: TextView
    private lateinit var check: SpeedCheck
    private lateinit var live: LiveEdit

    @Volatile private var current: Ready? = null
    @Volatile private var onScreen = false
    @Volatile private var gpu = "Unknown GPU"
    private var refreshHz = 60f
    private var starting = true
    private var switches: ControlsBlock? = null
    private var batteryLevel = -1
    private var charging = false
    private var art: GlassArt? = null
    private var backdrop: Bitmap? = null
    private val expanded = HashSet<String>()

    /** Droplet draws its own line at the top, so a swipe from the very top opens its own page. */
    private var ownBar = true
    private val unit by lazy { resources.displayMetrics.density }
    private val pages: List<Overlay> by lazy { listOf(widgets, drawer, folder, panel, sheet) }

    // ---- start and stop ----

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        askForFastestScreen()
        apps = Apps(this)
        themes = ThemeStore(this)
        live = LiveEdit(::receive)

        val engineGlass = assets.open("engine/glass.glsl").bufferedReader().use { it.readText() }
        renderer = GlassRenderer(resources.displayMetrics.density, engineGlass, this)
        renderer.quality = settings.getInt("quality", 2)
        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 0, 0, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setOnTouchListener { _, event -> onHomeTouch(event) }
        }
        text = HomeText(this)
        val saved = getSharedPreferences("choices", Context.MODE_PRIVATE)
        places = Places(object : Places.Store {
            override fun get(slot: String) = saved.getString(slot, null)
            override fun put(slot: String, value: String?) = saved.edit().putString(slot, value).apply()
        })
        drawer = Drawer(this, apps)
        drawer.onHold = { app, x, y, n -> appMenu(app, x, y, n) }
        panel = Panel(this, Side.TOP)
        folder = Panel(this, Side.POINT)
        sheet = Panel(this, Side.BOTTOM)
        widgets = WidgetPage(this, ::work)
        widgets.onPick = { blocks, first ->
            when {
                blocks == null -> sheet.close()
                first || sheet.isOpen -> openSheet(blocks, first)
            }
            sheet.isOpen
        }
        menu = GlassMenu(this)
        whisper = Whisper(this)
        status = StatusLine(this)
        signal = PhoneSignal(this) { phoneChanged() }
        // Several changes in a row, like a moving slider, count as one.
        controls = Controls(this, ui, {
            ui.removeCallbacks(refresh)
            ui.postDelayed(refresh, 60)
        }, ::explainRefusal)
        music = MusicWatch(this) { fillPanel() }
        panel.onClosed = { expanded.clear() }
        banner = buildBanner()
        check = SpeedCheck(this, renderer, ui, { current?.stage?.scene }, { text.notice = it }, ::wake, ::showSpeed)

        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(text, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        for (page in pages) root.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        for (page in pages) page.onMoved = { out ->
            if (art?.theme?.darkStatusIcons == true) colorStatus()
            // The panel slides in behind the line at the top, so that steps aside until the panel is in its place.
            if (page === panel) status.alpha = maxOf(1f - out * 8f, (out - 0.88f) / 0.12f).coerceIn(0f, 1f)
        }
        root.addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(whisper, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, 0, Gravity.TOP))
        val side = (16 * unit).toInt()
        root.addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            setMargins(side, 0, side, 0)
        })
        frost = Frost(root, surface, ui) { listOf(menu, whisper, status) }
        ownBar = settings.getBoolean("ownBar", true)
        root.setOnApplyWindowInsetsListener { _, insets ->
            fit(insets)
            insets
        }
        setContentView(root)
        drawBehindBars(false)

        getSystemService(LauncherApps::class.java).registerCallback(packages, ui)
        firstTheme()
    }

    /** Keeps everything clear of the top line, the camera, the keyboard and the navigation buttons. */
    private fun fit(insets: WindowInsets) {
        @Suppress("DEPRECATION")
        val shown = insets.systemWindowInsetTop
        val top = if (ownBar) maxOf(shown, barHeight(), insets.displayCutout?.safeInsetTop ?: 0) else shown
        @Suppress("DEPRECATION")
        val bottom = if (Build.VERSION.SDK_INT >= 30) {
            insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.ime()).bottom
        } else {
            insets.systemWindowInsetBottom
        }
        for (page in pages) page.setPadding(0, top, 0, bottom)
        menu.setPadding(0, top, 0, bottom)
        whisper.setPadding(0, 0, 0, bottom)
        status.visibility = if (ownBar) View.VISIBLE else View.GONE
        status.layoutParams = status.layoutParams.apply { height = top }
        banner.translationY = top + 8 * unit
    }

    /** The phone's own status bar reports no height while it is hidden, so ask Android for its usual one. */
    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun barHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) resources.getDimensionPixelSize(id) else (28 * unit).toInt()
    }

    private fun firstTheme() {
        // If the last start never reached a first picture, do not try the same theme again.
        val stuck = settings.getBoolean("starting", false)
        settings.edit().putBoolean("starting", true).commit()
        val id = settings.getString("theme", FIRST) ?: FIRST
        work {
            var problem: String? = null
            val ready = if (stuck) {
                problem = "Droplet stopped while it was starting, so it opened the original $FIRST_NAME theme. " +
                    "Hold an empty spot to choose a theme again."
                prepare(themes.original(FIRST))
            } else {
                try {
                    prepare(themes.files(id))
                } catch (e: ThemeProblem) {
                    problem = e.message
                    prepare(themes.original(FIRST))
                }
            }
            ui.post {
                show(ready) { failed ->
                    if (failed != null && ready.stage.theme.id != FIRST) {
                        tell(failed)
                        work { val safe = prepare(themes.original(FIRST)); ui.post { show(safe, ::glassFailed) } }
                    } else {
                        glassFailed(failed)
                        problem?.let { tell(it) }
                    }
                }
            }
            apps.load()
            ui.post { appsChanged() }
            // Load the pictures now, so the app list scrolls smoothly the first time.
            for (app in apps.all) apps.icon(app)
        }
    }

    private fun glassFailed(message: String?) {
        // Without a theme on screen there is no glass to draw a menu with, so this uses the plain red message.
        if (message != null) tell("The glass effect could not start on $gpu. $message")
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(clock, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        text.invalidate()
        NoteService.onChange = { notesChanged() }
        NoteService.wake(this)
        music.start()
        controls.start()
        signal.start()
        phoneChanged()
        widgets.startListening()
        notesChanged()
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        current?.let { drawBehindBars(it.stage.theme.darkStatusIcons) }
        surface.onResume()
        ui.post { readRefreshRate() }
        notesChanged()
        wake()
        // Live editing only makes sense, and is only open, while USB debugging is on.
        if (Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1) live.start() else live.stop()
    }

    override fun onPause() {
        onScreen = false
        ui.removeCallbacks(rest)
        touch.cancel()
        check.stop()
        surface.onPause()
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(clock)
        NoteService.onChange = null
        music.stop()
        controls.stop()
        signal.stop()
        widgets.stopListening()
        closePages(quickly = true)
        super.onStop()
    }

    override fun onDestroy() {
        live.stop()
        getSystemService(LauncherApps::class.java).unregisterCallback(packages)
        ui.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    /** The home button was pressed while the home screen was already open. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        closePages()
    }

    private fun closePages(quickly: Boolean = false) {
        menuTurn++
        menu.close(quickly)
        for (page in pages) page.close(quickly)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // A home screen has nothing behind it, so back only closes what is open.
        val top = pages.lastOrNull { it.isOpen }
        when {
            menu.isOpen -> menu.close()
            panel.isOpen && panel.stopReply() -> {}
            top != null -> top.close()
            !isHome() -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        widgets.onResult(requestCode, resultCode == RESULT_OK)
    }

    // ---- themes ----

    /** Reads a theme and finds its apps. Slow, so never call it on the main thread. */
    private fun prepare(files: ThemeFiles): Ready {
        val theme = themes.read(files)
        val fonts = Fonts(this, theme)
        val sheet = IconSheet()
        val look = ArrayList<String>()
        val icons = ArrayList<HomeIcon>()
        for (slot in theme.home.slots) {
            val s = shown(theme, places.at(slot.app))
            look.add(if (s == null) "-" else "${s.label}|${s.key}|${s.packages.sorted()}")
            if (s == null) continue
            val cell = when (s.picture) {
                is String -> sheet.drawing(s.key, s.picture)
                is Bitmap -> sheet.app(s.key, s.picture)
                is List<*> -> sheet.folder(s.key, s.picture.filterNotNull())
                else -> -1
            }
            icons.add(HomeIcon(slot, s.label, cell, s.rgb, s.packages))
        }
        return Ready(files, Stage(theme, Scene(theme, icons), sheet), fonts, look)
    }

    /** Works out the name, picture and app for something on the home screen. Null means the place is free. */
    private fun shown(theme: Theme, content: Content): Shown? = when (content) {
        Content.Empty -> null
        is Content.Role -> {
            val app = apps.find(content.name)
            val slot = theme.home.slots.firstOrNull { it.app == content.name }
            val drawing = slot?.icon ?: content.name.takeIf { it in theme.glyphs }
            Shown(
                label = slot?.label ?: app?.label ?: plainName(content.name),
                key = drawing ?: app?.key ?: content.name,
                picture = drawing?.let { theme.glyphs[it] } ?: app?.let { apps.icon(it) },
                rgb = slot?.rgb ?: Theme.CLEAR,
                app = app,
                packages = setOfNotNull(app?.component?.packageName)
            )
        }
        is Content.App -> apps.byKey(content.key)?.let { app ->
            val slot = theme.home.slots.firstOrNull { it.app == content.drawing }
            val drawing = content.drawing?.let { theme.glyphs[slot?.icon ?: it] }
            Shown(
                label = if (drawing != null) slot?.label ?: app.label else app.label,
                key = if (drawing != null) "drawing ${content.drawing}" else app.key,
                picture = drawing ?: apps.icon(app),
                rgb = if (drawing != null) slot?.rgb ?: Theme.CLEAR else Theme.CLEAR,
                app = app,
                packages = setOf(app.component.packageName)
            )
        }
        is Content.Folder -> {
            val inside = content.items.mapNotNull { shown(theme, it) }
            if (inside.isEmpty()) null else Shown(
                label = content.name,
                key = "folder " + inside.take(4).joinToString { it.key },
                picture = inside.mapNotNull { it.picture },
                rgb = Theme.CLEAR,
                app = null,
                packages = inside.flatMap { it.packages }.toSet()
            )
        }
    }

    private fun plainName(app: String) =
        app.substringBefore('/').substringAfterLast('.').replaceFirstChar { it.titlecase(Locale.getDefault()) }

    /** Puts a theme on screen. [done] gets null once it is there, or what went wrong. */
    private fun show(ready: Ready, done: (String?) -> Unit) {
        check.stop()
        renderer.show(ready.stage) { problem ->
            ui.post {
                if (problem == null) {
                    current = ready
                    val a = GlassArt(ready.stage.theme, resources.displayMetrics.density) { ready.fonts.weight(it) }
                    art = a
                    text.show(ready.stage, ready.fonts, a)
                    drawer.style(a, ready.fonts)
                    panel.style(a, ready.fonts)
                    folder.style(a, ready.fonts)
                    sheet.style(a, ready.fonts)
                    widgets.style(a)
                    menu.style(a, ready.fonts)
                    whisper.style(a)
                    switches = null
                    colorStatus()
                    showBackdrop()
                    ui.removeCallbacks(warmUp)
                    ui.postDelayed(warmUp, 900)
                    notesChanged()
                    drawBehindBars(ready.stage.theme.darkStatusIcons)
                    if (starting) {
                        starting = false
                        settings.edit().putBoolean("starting", false).apply()
                        // The apps may have been read before this theme was on screen.
                        appsChanged()
                        welcome()
                    }
                }
                done(problem)
            }
        }
        wake()
    }

    private fun showBackdrop() {
        val color = current?.stage?.theme?.panelColor ?: return
        for (page in pages) if (page !== folder) page.setBackdrop(backdrop, color)
    }

    /** Prepares the pages while nothing happens, so the first swipe does not stutter. */
    private val warmUp = Runnable {
        if (!onScreen || pages.any { it.visibility == View.VISIBLE }) return@Runnable
        val nothing = Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        fillPanel(true)
        panel.page.draw(nothing)
        drawer.prepare("") { open(it, null) }
        drawer.warmUp(nothing)
        widgets.prepare()
    }

    // ---- the line at the top ----

    private val refresh = Runnable {
        phoneChanged()
        fillPanel()
    }

    private fun phoneChanged() {
        status.state = PhoneState(
            wifi = controls.isOn("wifi"), bluetooth = controls.isOn("bluetooth"), vibrate = controls.vibrates,
            saver = controls.isOn("saver"), signal = signal.level, battery = batteryLevel, charging = charging,
            notes = if (NoteService.isAllowed(this)) countNotes().values.sum() else 0
        )
    }

    private fun colorStatus() {
        val art = art ?: return
        val onPage = pages.any { it.share > 0.5f }
        status.style(art, if (art.theme.darkStatusIcons && !onPage) GlassArt.alpha(0x101418, 0.85f) else art.textColor)
    }

    override fun onBackdrop(picture: Bitmap) {
        ui.post {
            backdrop = picture
            showBackdrop()
        }
    }

    private fun choose(id: String) {
        work {
            try {
                val ready = prepare(themes.files(id))
                ui.post {
                    show(ready) { problem ->
                        if (problem == null) {
                            settings.edit().putString("theme", id).apply()
                            tell(null)
                        } else {
                            tell(problem)
                        }
                    }
                }
            } catch (e: ThemeProblem) {
                ui.post { tell(e.message) }
            }
        }
    }

    /** A theme arrived from the computer. Runs on the live-edit thread; the answer goes back to the computer. */
    private fun receive(id: String, files: Map<String, ByteArray>): String {
        if (!onScreen) throw ThemeProblem("phone", "open the Droplet home screen, then save again")
        val began = SystemClock.elapsedRealtime()
        try {
            val ready = prepare(MemoryFiles(id, files))
            val finished = CountDownLatch(1)
            var problem: String? = "phone: the home screen did not answer. Unlock the phone and save again"
            ui.post {
                show(ready) {
                    problem = it
                    finished.countDown()
                }
            }
            finished.await(8, TimeUnit.SECONDS)
            problem?.let { throw ThemeProblem(it.substringBefore(": "), it.substringAfter(": ")) }
            themes.save(id, files)
            settings.edit().putString("theme", id).apply()
            ui.post { tell(null) }
            return "${ready.stage.theme.name} is on the phone (${SystemClock.elapsedRealtime() - began} ms)"
        } catch (e: ThemeProblem) {
            ui.post { tell(e.message) }
            throw e
        }
    }

    // ---- apps ----

    private val packages = object : LauncherApps.Callback() {
        override fun onPackageAdded(name: String, user: UserHandle) = reload(name)
        override fun onPackageRemoved(name: String, user: UserHandle) = reload(name)
        override fun onPackageChanged(name: String, user: UserHandle) = reload(name)
        override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = reload(null)
        override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) = reload(null)
    }

    private fun reload(name: String?) = work {
        name?.let { apps.forgetIcons(it) }
        apps.load()
        ui.post {
            widgets.stale()
            appsChanged()
        }
    }

    /** Refreshes the list, and the home screen too if one of its icons or names is different now. */
    private fun appsChanged() {
        drawer.refresh()
        val now = current ?: return
        work {
            // Read the very files that are on screen, which may not be the saved ones.
            val fresh = prepare(now.files)
            if (fresh.look != now.look && current === now) ui.post { show(fresh) { problem -> problem?.let { tell(it) } } }
        }
    }

    private fun open(app: AppEntry, from: Rect?) {
        try {
            val options = from?.let {
                ActivityOptions.makeClipRevealAnimation(surface, it.left, it.top, it.width(), it.height()).toBundle()
            }
            getSystemService(LauncherApps::class.java)
                .startMainActivity(app.component, Process.myUserHandle(), from, options)
        } catch (e: RuntimeException) {
            // It was removed or switched off a moment ago.
            say("${app.label} could not be opened.")
            reload(app.component.packageName)
        }
    }

    private fun open(d: Droplet) {
        val slot = d.icon.slot.app
        val content = places.at(slot)
        if (content is Content.Folder) {
            openFolder(d)
            return
        }
        val app = current?.stage?.theme?.let { shown(it, content) }?.app
        if (app == null) {
            if (apps.all.isNotEmpty()) pickFor(d)
            return
        }
        val r = (d.radius * unit).toInt()
        val x = (d.homeX * unit).toInt()
        val y = (d.homeY * unit).toInt()
        open(app, Rect(x - r, y - r, x + r, y + r))
    }

    private fun openDrawer(withKeyboard: Boolean) = drawer.open("", withKeyboard) { open(it, null) }

    private fun pickFor(d: Droplet) {
        val slot = d.icon.slot.app
        val drawing = d.icon.slot.icon
        drawer.open("Choose an app for ${d.icon.label}", false) { app ->
            drawer.close()
            if (drawing == null) {
                put(slot, Content.App(app.key, null))
                return@open
            }
            popup(
                "Icon for ${app.label}",
                choices = listOf(
                    Choice("${app.label}'s own icon", "app") { put(slot, Content.App(app.key, null)) },
                    Choice("The ${d.icon.slot.label ?: d.icon.label} drawing", drawing) { put(slot, Content.App(app.key, slot)) }
                )
            )
        }
    }

    private fun put(slot: String, content: Content) {
        places.put(slot, content)
        appsChanged()
    }

    // ---- arranging the home screen ----

    /** Places with nothing in them, in the theme's order. */
    private fun freeSlots(): List<Slot> {
        val theme = current?.stage?.theme ?: return emptyList()
        // Until the apps are known, every place that holds one would look free.
        if (apps.all.isEmpty()) return emptyList()
        return theme.home.slots.filter { shown(theme, places.at(it.app)) == null }
    }

    /** Puts something in the first free place. False if the home screen is full. */
    private fun putInFreePlace(content: Content): Boolean {
        val slot = freeSlots().firstOrNull() ?: return false
        put(slot.app, content)
        return true
    }

    private fun appMenu(app: AppEntry, x: Float, y: Float, outline: Int) {
        val art = art ?: return
        val tile = Tile(app.label, { apps.icon(app) }, null, Theme.CLEAR)
        popup(
            app.label,
            choices = listOf(
                Choice("Put on home screen", "home") {
                    if (putInFreePlace(Content.App(app.key, null))) drawer.close()
                    else say("Your home screen is full. Remove an icon, or hold one icon over another to make a folder.")
                },
                Choice("App info", "info") { appDetails(app) },
                Choice("Uninstall", "trash") {
                    startSafely(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.component.packageName}")))
                }
            ),
            anchor = MenuCard.Anchor(x, y, 35f), keep = { c -> art.tile(c, tile, x, y, outline, 36f) }
        )
    }

    private fun startSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: RuntimeException) {
            say("This phone has no page for that.")
        }
    }

    private fun say(words: String, button: String = "", act: () -> Unit = {}) {
        if (!whisper.say(words, button, act)) tell(words)
    }

    /** One icon was let go over another one: [together] makes a folder, otherwise they change places. */
    private fun dropped(moving: Droplet, onto: Droplet, together: Boolean) {
        val from = moving.icon.slot.app
        val into = onto.icon.slot.app
        val first = places.at(from)
        val second = places.at(into)
        val words = when {
            !together -> {
                places.swap(from, into)
                "${moving.icon.label} and ${onto.icon.label} changed places"
            }
            !places.join(from, into) -> {
                say("A folder can hold ${Places.MOST} apps.")
                return
            }
            second is Content.Folder -> "Added to ${onto.icon.label}"
            else -> "New folder"
        }
        appsChanged()
        say(words, "Undo") {
            places.put(from, first)
            places.put(into, second)
            appsChanged()
        }
    }

    private fun remove(slot: String, name: String) {
        val before = places.at(slot)
        put(slot, Content.Empty)
        say("$name removed", "Undo") { put(slot, before) }
    }

    private fun openFolder(d: Droplet) {
        val tint = GlassArt.alpha(art?.theme?.panelColor ?: return, 0.40f)
        if (!fillFolder(d.icon.slot.app)) return
        folder.growFrom(d.homeX * unit, d.homeY * unit)
        frost.take { picture ->
            if (!onScreen) return@take
            folder.setBackdrop(picture ?: backdrop, tint)
            folder.open()
        }
    }

    private fun fillFolder(slot: String): Boolean {
        val art = art ?: return false
        val theme = current?.stage?.theme ?: return false
        val content = places.at(slot) as? Content.Folder ?: return false
        val inside = content.items.withIndex().mapNotNull { (i, item) -> shown(theme, item)?.let { i to it } }
        val counts = countNotes()
        val rows = inside.chunked(COLUMNS)
        val blocks = ArrayList<Block>()
        val high = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        blocks.add(SpaceBlock(maxOf(24f, (high - 130f - rows.size * 108f) / 2f - 40f)))
        blocks.add(TitleBlock(art, content.name) { renameFolder(slot, content.name) })
        blocks.add(SpaceBlock(10f))
        for ((r, row) in rows.withIndex()) {
            val tiles = row.map { (_, s) ->
                val drawing = s.picture as? String
                // The page draws by name, so look the drawing up again.
                val name = drawing?.let { d -> theme.glyphs.entries.firstOrNull { it.value == d }?.key }
                Tile(s.label, { s.picture as? Bitmap }, name, s.rgb, s.packages.sumOf { counts[it] ?: 0 })
            }
            blocks.add(TilesBlock(art, tiles, COLUMNS, r * COLUMNS, { i ->
                val app = row[i].second.app
                if (app != null) open(app, null) else say("${row[i].second.label} has no app on this phone.")
            }, { i, x, y -> folderItemMenu(slot, row[i].first, row[i].second, tiles[i], folder.spot(x, y), r * COLUMNS + i) }))
        }
        folder.page.onMiss = { folder.close() }
        folder.page.show(blocks, fromTop = true)
        return true
    }

    private fun renameFolder(slot: String, now: String) = popup(
        "Folder name", field = now,
        buttons = listOf(Choice("Save") {
            val name = menu.written
            if (name.isNotEmpty()) {
                places.rename(slot, name)
                if (folder.isOpen) fillFolder(slot)
                appsChanged()
            }
        }, Choice("Cancel"))
    )

    private fun folderItemMenu(slot: String, index: Int, item: Shown, tile: Tile, at: FloatArray, outline: Int) {
        val art = art ?: return
        val room = freeSlots().isNotEmpty()
        val choices = arrayListOf(Choice(if (room) "Move to home screen" else "Remove from folder", if (room) "home" else "trash") {
            val taken = places.takeOut(slot, index)
            if (taken != null) freeSlots().firstOrNull()?.let { places.put(it.app, taken) }
            if (!fillFolder(slot)) folder.close()
            appsChanged()
        })
        item.app?.let { app -> choices.add(Choice("App info", "info") { appDetails(app) }) }
        popup(
            item.label, choices = choices, anchor = MenuCard.Anchor(at[0], at[1], 35f),
            keep = { c -> art.tile(c, tile, at[0], at[1], outline, 36f) }
        )
    }

    // ---- notifications, music and controls ----

    /** Notifications you can dismiss, counted per app. */
    private fun countNotes(): Map<String, Int> =
        NoteService.notes.filter { it.isClearable }.groupingBy { it.packageName }.eachCount()

    private fun notesChanged() {
        val counts = countNotes()
        val droplets = current?.stage?.scene?.droplets ?: return
        text.badges = droplets.associate { d -> d.index to d.icon.packages.sumOf { counts[it] ?: 0 } }.filterValues { it > 0 }
        drawer.badges = counts
        phoneChanged()
        music.start()
        fillPanel()
    }

    private val laterPanel = Runnable { fillPanel() }

    private fun fillPanel(opening: Boolean = false) {
        val art = art ?: return
        if (!opening && panel.visibility != View.VISIBLE) return
        ui.removeCallbacks(laterPanel)
        if (!opening && panel.page.busy) {
            // Do not pull a slider or card away from under the finger.
            ui.postDelayed(laterPanel, 250)
            return
        }
        val spec = art.theme.panel
        val allowed = NoteService.isAllowed(this)
        val blocks = ArrayList<Block>()
        blocks.add(HeaderBlock(art, spec.title) { panel.close() })
        for (item in spec.items) {
            when (item) {
                "controls" -> {
                    // The same block stays, so its drops can fill and wobble.
                    val block = switches ?: ControlsBlock(art, { pressControl(it) }, { controls.openPage(it.id) }).also { switches = it }
                    block.update(controls.list(spec.controls))
                    blocks.add(block)
                }
                "brightness" -> blocks.add(SliderBlock(art, "sun", controls.brightness) {
                    if (controls.canWrite()) controls.brightness = it else askToWrite()
                })
                "volume" -> blocks.add(SliderBlock(art, "volume", controls.volume) { controls.volume = it })
                "music" -> if (allowed) music.song()?.let { song -> blocks.add(MusicBlock(art, song) { pressMusic(song, it) }) }
                "notifications" -> if (allowed) addNotes(art, blocks) else blocks.add(askForNotes(art))
            }
        }
        blocks.add(SpaceBlock(16f))
        panel.page.show(blocks, opening)
    }

    private fun addNotes(art: GlassArt, blocks: ArrayList<Block>) {
        val now = System.currentTimeMillis()
        val groups = NoteService.notes.groupBy { it.packageName }.values
        for ((i, group) in groups.withIndex()) {
            val name = group[0].packageName
            val app = apps.ofPackage(name)
            val notes = group.map { NoteService.describe(it, app, app?.label ?: appName(name), apps) }
                .filter { it.title.isNotEmpty() || it.text.isNotEmpty() }
            if (notes.isEmpty()) continue
            blocks.add(NotesBlock(art, notes, i, now, name in expanded, noteHost) {
                if (!expanded.remove(name)) expanded.add(name)
                fillPanel()
            })
        }
        if (NoteService.notes.any { it.isClearable }) {
            blocks.add(ButtonsBlock(art, listOf("Clear all" to { NoteService.dismissAll() })))
        } else if (NoteService.notes.isEmpty()) {
            blocks.add(MessageBlock(art, "All caught up", "New notifications appear here.", emptyList()))
        }
    }

    private fun appName(packageName: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        if (packageName == "android") "Android" else plainName(packageName)
    }

    private val noteHost = object : NoteHost {
        override fun open(note: Note) {
            if (NoteService.open(this@HomeActivity, note.key)) panel.close() else apps.ofPackage(note.packageName)?.let { open(it, null) }
        }

        override fun dismiss(notes: List<Note>) = NoteService.dismiss(notes.map { it.key })

        override fun act(note: Note, action: NoteAction) {
            if (action.asksForText) {
                panel.reply(note.title.ifEmpty { note.app }) { words ->
                    if (!NoteService.reply(this@HomeActivity, note.key, action.index, words)) say("The reply could not be sent.")
                }
            } else if (!NoteService.act(this@HomeActivity, note.key, action.index)) {
                say("${note.app} no longer offers this.")
            }
        }
    }

    private fun askForNotes(art: GlassArt): Block {
        val more = if (Build.VERSION.SDK_INT >= 33) {
            " If Android says the setting is restricted, close that message, tap App info below, open the menu at the top " +
                "right and choose Allow restricted settings. Then try again."
        } else {
            ""
        }
        return MessageBlock(
            art, "Show your notifications here",
            "This also turns on the music card and the numbers on your icons. Your notifications stay on this phone.$more",
            listOf("Turn on" to { openNoteAccess() }, "App info" to { startSafely(ownDetails()) })
        )
    }

    private fun openNoteAccess() {
        val own = if (Build.VERSION.SDK_INT >= 30) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NoteService.component(this).flattenToString())
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }
        try {
            startActivity(own)
        } catch (e: RuntimeException) {
            startSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    private fun ownDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun pressControl(c: Control) {
        panel.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val answer = controls.press(c.id)
        // Fill the drop right away, without waiting for the phone to report back.
        fillPanel()
        when (answer) {
            Controls.Answer.DONE -> {}
            Controls.Answer.ALLOW_WRITING -> askToWrite()
            Controls.Answer.NO_TORCH -> say("Droplet cannot reach this phone's torch.")
            Controls.Answer.CAMERA_BUSY -> say("The camera is in use, so the torch cannot turn on.")
            Controls.Answer.DO_NOT_DISTURB -> say("Do Not Disturb is on.", "Settings") { controls.openPage("sound") }
            Controls.Answer.REFUSED -> explainRefusal(c.id)
            Controls.Answer.NEEDS_COMPUTER -> {
                if (settings.getBoolean("toldAboutComputer", false)) controls.openPage(c.id) else explainComputer(c.id)
            }
        }
    }

    private fun explainRefusal(id: String) {
        val name = if (id == "wifi") "Wi-Fi" else if (id == "bluetooth") "Bluetooth" else "this switch"
        when (controls.whyRefused(id)) {
            Controls.Block.AIRPLANE ->
                say("Airplane mode is on, so only the phone's own page can switch Wi-Fi.", "Open") { controls.openPage(id) }
            Controls.Block.HOTSPOT ->
                say("Your hotspot is on. Turn it off first, then Droplet can switch Wi-Fi.")
            else -> {
                val said = controls.refusal.take(160)
                popup(
                    "Your phone blocked $name",
                    "Phone makers can stop apps from switching $name. First look in App info, under Permissions, for a " +
                        "$name entry and allow it.\nIf there is none, use the setup file on your computer. It starts a helper " +
                        "that switches $name for Droplet." + if (said.isEmpty()) "" else "\nThe phone said: $said",
                    buttons = listOf(
                        Choice("App info") { appPage() }, Choice("Open the $name page") { controls.openPage(id) }, Choice("Close")
                    )
                )
            }
        }
    }

    /** Droplet's own page in the phone's settings. */
    private fun appPage() =
        startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    private fun explainComputer(id: String? = null) {
        settings.edit().putBoolean("toldAboutComputer", true).apply()
        val rest = if (id == null) Choice("App info") { appPage() } else Choice("Open the page") { controls.openPage(id) }
        popup(
            "Setup with a computer",
            "Location and battery saver need this once. Wi-Fi and Bluetooth need it only if your phone blocks them, and then " +
                "again after every restart of the phone.\nOn Windows, open the droplet-themes folder and double-click " +
                "\"Set up switches\". It tells you what to do.",
            buttons = listOf(Choice("Close"), rest)
        )
    }

    private fun askToWrite() {
        if (menu.isOpen) return
        popup(
            "Allow brightness and rotation?",
            "Android asks you to allow this once. Turn on the switch for Droplet on the next page.",
            buttons = listOf(Choice("Continue") { controls.askToWrite() }, Choice("Not now"))
        )
    }

    private fun pressMusic(song: Song, action: String) {
        if (action != "open") {
            music.press(action)
            return
        }
        apps.ofPackage(song.packageName)?.let {
            panel.close()
            open(it, null)
        }
    }

    private fun appDetails(app: AppEntry) {
        try {
            getSystemService(LauncherApps::class.java)
                .startAppDetailsActivity(app.component, Process.myUserHandle(), null, null)
        } catch (e: RuntimeException) {
            say("The details of ${app.label} could not be opened.")
        }
    }

    // ---- touch ----

    private var touched: Droplet? = null
    private var over: Droplet? = null
    private var pulled: Overlay? = null

    /** The held icon has rested over another one long enough to mean a folder. */
    private var armed = false

    private val arm = Runnable {
        val scene = current?.stage?.scene ?: return@Runnable
        val o = over ?: return@Runnable
        armed = true
        surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        synchronized(scene) { scene.target = o }
        wake()
    }

    private val rest = Runnable { touch.rested() }

    private val touch = HomeTouch(object : HomeTouch.Host {
        override fun press(x: Float, y: Float): Boolean {
            val scene = current?.stage?.scene ?: return false
            over = null
            armed = false
            touched = synchronized(scene) { scene.touchDown(x, y) }
            return touched != null
        }

        override fun release() {
            ui.removeCallbacks(arm)
            text.rings = emptyList()
            current?.stage?.scene?.let { synchronized(it) { it.touchUp() } }
            wake()
        }

        override fun tap(x: Float, y: Float, onIcon: Boolean) {
            val scene = current?.stage?.scene ?: return
            val d = touched
            if (d != null) {
                surface.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                open(d)
            } else if (onSearch(scene, x, y)) {
                openDrawer(true)
            }
        }

        override fun hold(x: Float, y: Float, onIcon: Boolean) {
            surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val d = touched
            if (d != null) iconMenu(d) else homeMenu(x, y)
        }

        override fun carry(x: Float, y: Float, first: Boolean) {
            val scene = current?.stage?.scene ?: return
            val d = touched ?: return
            if (first) {
                // The finger wants to move the icon, so its menu goes away again.
                menuTurn++
                menu.close()
                text.rings = freeSlots()
            }
            synchronized(scene) { scene.touchMove(x, y) }
            follow(scene, d)
        }

        override fun drop() {
            val scene = current?.stage?.scene ?: return
            touched?.let { letGo(scene, it) }
            release()
        }

        override fun pull(side: Side): Boolean {
            val page = when (side) {
                Side.TOP -> {
                    fillPanel(true)
                    panel
                }
                Side.BOTTOM -> {
                    drawer.prepare("") { open(it, null) }
                    drawer
                }
                Side.LEFT -> {
                    widgets.prepare()
                    widgets
                }
                Side.POINT -> return false
            }
            whisper.hide()
            pulled = page
            page.grab()
            return true
        }

        override fun pulling(by: Float, across: Float) {
            pulled?.drag(by, across)
        }

        override fun pulled(speed: Float) {
            pulled?.letGo(speed)
            pulled = null
        }
    })

    private fun onHomeTouch(event: MotionEvent): Boolean {
        if (current == null || check.running) return true
        val x = event.x / unit
        val y = event.y / unit
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touch.width = surface.width / unit
                touch.height = surface.height / unit
                touch.down(x, y)
                ui.removeCallbacks(rest)
                ui.postDelayed(rest, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(HomeTouch.HOLD))
            }
            MotionEvent.ACTION_MOVE -> touch.move(x, y, event.eventTime)
            MotionEvent.ACTION_UP -> touch.up(x, y, event.eventTime)
            MotionEvent.ACTION_CANCEL -> touch.cancel()
            // The first finger left while another one is still down.
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0) touch.cancel()
        }
        if (!touch.waiting) ui.removeCallbacks(rest)
        wake()
        return true
    }

    /** Watches which icon the moving one is over. */
    private fun follow(scene: Scene, d: Droplet) {
        val now = synchronized(scene) { scene.droppedOn(d) }
        if (now === over) return
        over = now
        armed = false
        ui.removeCallbacks(arm)
        synchronized(scene) { scene.target = null }
        if (now != null) ui.postDelayed(arm, 380)
    }

    /** Decides what a moved icon does: into a free place, onto another icon, or back home. */
    private fun letGo(scene: Scene, d: Droplet) {
        over?.let {
            dropped(d, it, armed)
            return
        }
        val home = scene.theme.home
        val free = freeSlots().firstOrNull {
            hypot(it.x * scene.width / home.width - d.x, it.y * scene.height / home.height - d.y) < d.radius * 0.8f
        } ?: return
        places.swap(d.icon.slot.app, free.app)
        appsChanged()
    }

    private fun onSearch(scene: Scene, x: Float, y: Float): Boolean {
        val home = scene.theme.home
        val mark = home.search ?: return false
        return hypot(x - mark.x * scene.width / home.width, y - mark.y * scene.height / home.height) < 34f
    }

    // ---- menus ----

    /** Counts menus, so one that is still being prepared can be called off. */
    private var menuTurn = 0

    /** Shows a glass menu, either next to something on the screen or in the middle. */
    private fun popup(
        title: String, words: String = "", choices: List<Choice> = emptyList(), buttons: List<Choice> = emptyList(),
        field: String? = null, anchor: MenuCard.Anchor? = null, keep: ((Canvas) -> Unit)? = null
    ) {
        val art = art
        if (art == null) {
            tell(if (words.isEmpty()) title else "$title. $words")
            return
        }
        val card = MenuCard(art, title, words, choices, buttons, field)
        val turn = ++menuTurn
        whisper.hide()
        frost.take { picture -> if (turn == menuTurn && onScreen) menu.show(card, anchor, picture, keep) }
    }

    private fun iconMenu(d: Droplet) {
        val slot = d.icon.slot.app
        val content = places.at(slot)
        val choices = ArrayList<Choice>()
        if (content is Content.Folder) {
            choices.add(Choice("Rename", "pencil") { renameFolder(slot, content.name) })
        } else {
            choices.add(Choice("Choose another app", "rotate") { pickFor(d) })
            current?.stage?.theme?.let { shown(it, content) }?.app?.let { app ->
                choices.add(Choice("App info", "info") { appDetails(app) })
            }
        }
        if (places.isChanged(slot)) choices.add(Choice("Use the theme's app", "undo") { put(slot, Content.Role(slot)) })
        choices.add(Choice("Remove", "trash") { remove(slot, d.icon.label) })
        val turn = ++menuTurn
        val half = d.radius * 1.42f
        val x = d.homeX
        val y = d.homeY
        // A sharp piece of the real glass stays on top of the blur, so the held icon stands out.
        frost.piece((x * unit).toInt(), (y * unit).toInt(), (half * unit).toInt()) { piece ->
            if (turn != menuTurn) return@piece
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            popup(
                d.icon.label, choices = choices, anchor = MenuCard.Anchor(x, y, d.radius),
                keep = piece?.let { b -> { c: Canvas -> c.drawBitmap(b, null, RectF(x - half, y - half, x + half, y + half), paint) } }
            )
        }
    }

    private fun homeMenu(x: Float, y: Float) {
        val choices = ArrayList<Choice>()
        if (freeSlots().isNotEmpty()) choices.add(Choice("Add an app", "plus") {
            drawer.open("Choose an app", false) { app ->
                drawer.close()
                putInFreePlace(Content.App(app.key, null))
            }
        })
        choices.add(Choice("Widgets", "widgets") { widgets.open() })
        choices.add(Choice("Change theme", "palette") { themePage() })
        choices.add(Choice("Droplet settings", "settings") { settingsPage() })
        popup("", choices = choices, anchor = MenuCard.Anchor(x, y, 4f))
    }

    // ---- pages with lists ----

    private var laterSheet: Runnable? = null

    private fun openSheet(blocks: List<Block>, fresh: Boolean = false) {
        laterSheet?.let { ui.removeCallbacks(it) }
        if (sheet.isOpen && sheet.page.busy && !fresh) {
            // Do not pull the list away from under the finger.
            laterSheet = Runnable { if (sheet.isOpen) openSheet(blocks) }.also { ui.postDelayed(it, 200) }
            return
        }
        sheet.page.show(blocks, fresh || !sheet.isOpen)
        sheet.open()
    }

    private fun settingsPage(fresh: Boolean = true) {
        val art = art ?: return
        val look = listOf(
            Row("Theme", glyph = "palette", value = art.theme.name) { themePage() },
            Row("Glass", QUALITY_NOTES[renderer.quality], "drop", value = QUALITIES[renderer.quality]) { qualityPage() },
            Row(
                "Status bar", if (ownBar) "Droplet draws it" else "The phone draws it", "bar", value = if (ownBar) "Droplet" else "Phone"
            ) {
                ownBar = !ownBar
                settings.edit().putBoolean("ownBar", ownBar).apply()
                drawBehindBars(art.theme.darkStatusIcons)
                surface.requestApplyInsets()
                settingsPage(false)
            }
        )
        val allowed = listOf(
            Row("Home app", glyph = "home", value = if (isHome()) "Droplet" else "Another app") { askToBeHome() },
            Row("Notifications", glyph = "bell", value = if (NoteService.isAllowed(this)) "On" else "Off") { openNoteAccess() },
            Row("Brightness and rotation", glyph = "sun", value = if (controls.canWrite()) "On" else "Off") { controls.askToWrite() },
            Row(
                "Setup with a computer", "Location, saver, and Wi-Fi if blocked", "switch",
                value = if (SwitchHelper.ready) "Helper on" else if (controls.hasComputerPermission()) "Allowed" else "Off"
            ) { explainComputer() }
        )
        val rest = listOf(
            Row("Put all icons back", glyph = "undo") { confirmReset() },
            Row("Speed test", "Takes about 25 seconds", "speed") {
                sheet.close()
                check.start(refreshHz, about())
            }
        )
        openSheet(
            listOf(
                HeaderBlock(art, "Settings") { sheet.close() }, RowsBlock(art, look, 0), RowsBlock(art, allowed, 1),
                RowsBlock(art, rest, 2), SpaceBlock(16f)
            ), fresh
        )
    }

    private fun qualityPage() {
        val art = art ?: return
        // Best first, stored as 2, 1, 0.
        val rows = listOf(2, 1, 0).map { q ->
            Row(QUALITIES[q], QUALITY_NOTES[q], checked = renderer.quality == q) {
                renderer.quality = q
                settings.edit().putInt("quality", q).apply()
                wake()
                settingsPage(false)
            }
        }
        openSheet(listOf(HeaderBlock(art, "Glass") { sheet.close() }, RowsBlock(art, rows, 0)), true)
    }

    private fun confirmReset() = popup(
        "Put all icons back?", "Your folders and moved icons go back to the way the theme has them.",
        buttons = listOf(Choice("Put back") {
            for (slot in current?.stage?.theme?.home?.slots.orEmpty()) places.put(slot.app, Content.Role(slot.app))
            appsChanged()
            sheet.close()
        }, Choice("Cancel"))
    )

    private fun themePage() = work {
        val ids = themes.ids()
        val found = ids.map { id ->
            val name = try { themes.read(themes.files(id)).name } catch (e: ThemeProblem) { id }
            name to if (!themes.isEdited(id)) "" else if (id in themes.builtIn()) "With your edits" else "From your computer"
        }
        ui.post {
            val art = art ?: return@post
            val now = art.theme.id
            val rows = found.mapIndexed { i, (name, note) ->
                Row(name, note, "palette", checked = ids[i] == now) {
                    sheet.close()
                    choose(ids[i])
                }
            }
            val blocks = arrayListOf<Block>(HeaderBlock(art, "Themes") { sheet.close() }, RowsBlock(art, rows, 0))
            if (themes.isEdited(now)) {
                val builtIn = now in themes.builtIn()
                blocks.add(ButtonsBlock(art, listOf((if (builtIn) "Undo my edits" else "Remove this theme") to { confirmForget(now, builtIn) })))
            }
            openSheet(blocks, true)
        }
    }

    private fun confirmForget(id: String, builtIn: Boolean) = popup(
        if (builtIn) "Undo your edits?" else "Remove this theme?",
        "This removes the copy on the phone. The files on your computer stay as they are.",
        buttons = listOf(Choice(if (builtIn) "Undo my edits" else "Remove") {
            themes.forget(id)
            sheet.close()
            choose(if (builtIn) id else FIRST)
        }, Choice("Cancel"))
    )

    private fun showSpeed(results: String) = popup(
        "Speed test results", results,
        buttons = listOf(Choice("Copy results") {
            val board = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            board.setPrimaryClip(ClipData.newPlainText("Speed test results", results))
            say("Results copied")
        }, Choice("Close"))
    )

    private fun welcome() {
        if (settings.getBoolean("welcomed", false)) return
        settings.edit().putBoolean("welcomed", true).apply()
        if (isHome()) return
        popup(
            "Welcome to Droplet",
            "Swipe up for all apps, down for notifications, and right for widgets.\n" +
                "Hold an icon for its menu, or hold and drag it. Hold an empty spot for settings.\n" +
                "Your current home app stays installed, so you can switch back at any time.",
            buttons = listOf(Choice("Set as home app") { askToBeHome() }, Choice("Just try it"))
        )
    }

    private fun isHome(): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    }

    private fun askToBeHome() {
        val roles = if (Build.VERSION.SDK_INT >= 29 && !isHome()) getSystemService(RoleManager::class.java) else null
        try {
            if (Build.VERSION.SDK_INT >= 29 && roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                @Suppress("DEPRECATION")
                startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 1)
            } else {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            }
        } catch (e: RuntimeException) {
            tell("Open your phone's Settings, search for \"default apps\" and choose Droplet as the home app.")
        }
    }

    // ---- messages ----

    private fun buildBanner(): TextView {
        val unit = resources.displayMetrics.density
        return TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding((18 * unit).toInt(), (14 * unit).toInt(), (18 * unit).toInt(), (14 * unit).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 20 * unit
                setColor(Color.rgb(140, 28, 40))
            }
            visibility = View.GONE
            setOnClickListener { tell(null) }
        }
    }

    /** Shows a problem at the top of the screen until it is fixed or tapped. Null hides it. */
    private fun tell(problem: String?) {
        banner.text = problem
        banner.visibility = if (problem == null) View.GONE else View.VISIBLE
    }

    private val clock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) {
                text.invalidate()
                status.invalidate()
                return
            }
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val full = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || full <= 0) return
            val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val percent = level * 100 / full
            batteryLevel = percent
            this@HomeActivity.charging = charging
            phoneChanged()
            text.battery = if (charging) "Charging, $percent%" else "Battery $percent%"
        }
    }

    // ---- window ----

    @Suppress("DEPRECATION")
    private fun drawBehindBars(darkIcons: Boolean) {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            (if (darkIcons) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or
            (if (ownBar) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }

    @Suppress("DEPRECATION")
    private fun askForFastestScreen() {
        val display = windowManager.defaultDisplay
        val now = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: now
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    @Suppress("DEPRECATION")
    private fun readRefreshRate() {
        refreshHz = windowManager.defaultDisplay.refreshRate
        renderer.refreshHz = refreshHz
    }

    private fun about() = String.format(
        Locale.US, "%s\n%d x %d at %.0f Hz, Droplet 0.6.1", gpu, surface.width, surface.height, refreshHz
    )

    // ---- drawing ----

    /** Draw only while something moves, so a still home screen costs no battery. */
    private fun wake() {
        if (surface.renderMode != GLSurfaceView.RENDERMODE_CONTINUOUSLY) {
            surface.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        surface.requestRender()
    }

    override fun onGpu(name: String) {
        gpu = name
    }

    override fun onGpuTime(nanos: Long) = check.gpu(nanos)

    override fun onFrame(scene: Scene, nowNanos: Long, cpuNanos: Long, redrawn: Float) {
        check.frame(nowNanos, cpuNanos, redrawn)
        var bits = 0
        synchronized(scene) {
            for (d in scene.droplets) if (d.awayFromHome) bits = bits or (1 shl d.index)
        }
        text.hidden = bits
    }

    override fun onIdle() {
        ui.post {
            // A touch or a new theme may have arrived after the last frame, so look again before resting.
            val scene = current?.stage?.scene
            val still = scene == null || synchronized(scene) { !scene.active }
            if (still && !renderer.waiting && !check.running) surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }

    private fun work(job: () -> Unit) {
        try {
            worker.execute {
                try {
                    job()
                } catch (e: Exception) {
                    // A home screen must never close by itself, so show the problem and carry on.
                    ui.post { tell(e.message ?: e.toString()) }
                }
            }
        } catch (e: RejectedExecutionException) {
            // The home screen is closing.
        }
    }

    companion object {
        private const val COLUMNS = 4
        private const val FIRST = "monsoon"
        private const val FIRST_NAME = "Monsoon"
        private val QUALITIES = arrayOf("Flat", "Lite", "Full")
        private val QUALITY_NOTES = arrayOf("No bending, for slow phones", "Bending glass", "Bending glass with rainbow edges")
    }
}

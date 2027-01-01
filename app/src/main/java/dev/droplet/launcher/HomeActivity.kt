package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.SearchManager
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import android.provider.MediaStore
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
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/** The home screen. */
class HomeActivity : Activity(), GlassRenderer.Listener {

    /** A theme with everything needed to put it on screen. */
    private class Ready(
        val files: ThemeFiles, val stage: Stage, val fonts: Fonts, val look: List<String>, val spots: List<WidgetSpot>, val empty: Set<Int>,
        val faces: Map<String, Face>
    )

    /** A widget on a home page, in the design's own units. */
    private class WidgetSpot(val page: Int, val slot: String, val id: Int, val box: Board.Box)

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
    private lateinit var wallpapers: Wallpapers
    private lateinit var editor: WallpaperEditor
    private lateinit var renderer: GlassRenderer
    private lateinit var surface: GLSurfaceView
    private lateinit var text: HomeText
    private lateinit var places: Places
    private lateinit var drawer: Drawer
    private lateinit var panel: Panel
    private lateinit var folder: Panel
    private lateinit var crashes: Crashes
    private lateinit var widgets: Widgets
    private lateinit var own: OwnWidgets
    private lateinit var widgetPage: WidgetPage
    private lateinit var layer: WidgetLayer
    private lateinit var ghost: Ghost
    private lateinit var root: Root
    private lateinit var controls: Controls
    private lateinit var music: MusicWatch
    private lateinit var sheet: Panel
    private lateinit var menu: GlassMenu
    private lateinit var whisper: Whisper
    private lateinit var status: StatusLine
    private lateinit var signal: PhoneSignal
    private lateinit var link: PhoneLink
    private lateinit var frost: Frost
    private lateinit var tilt: TiltWatch
    private lateinit var banner: TextView
    private lateinit var check: SpeedCheck
    private lateinit var live: LiveEdit

    @Volatile private var current: Ready? = null

    /** What was prepared last, which may not be on screen yet. */
    @Volatile private var latest: Ready? = null

    /** How many home pages there are. */
    @Volatile private var pageCount = 2
    private val pager get() = renderer.pager
    private var visibleSince = 0L
    @Volatile private var onScreen = false
    @Volatile private var gpu = "Unknown GPU"
    private var starting = true

    /** You were somewhere else, so the light greets you when you come back. */
    private var away = false

    /** Whether the light on the glass follows how the phone is held. */
    private var followsPhone = true

    /** How often this screen can refresh, for each of its modes. */
    private var rates: List<Float> = emptyList()
    private var switches: ControlsBlock? = null
    private val levels = HashMap<String, Level>()
    private var deck: DeckBlock? = null
    private var batteryLevel = -1
    private var charging = false
    private var art: GlassArt? = null
    private var backdrop: Bitmap? = null

    /** The glass for everything above the home screen. Null on phones older than Android 13. */
    private var pageGlass: LiveGlass? = null
    private var enginePane = ""

    /** The program that [pageGlass] was made from. */
    private var paneSource = ""
    private var sharpBackdrop: Bitmap? = null
    private val expanded = HashSet<String>()

    /** Droplet draws its own line at the top, so a swipe from the very top opens its own page. */
    private var ownBar = true
    private val unit by lazy { resources.displayMetrics.density }
    private val pages: List<Overlay> by lazy { listOf(widgetPage, drawer, folder, panel, sheet) }

    // ---- start and stop ----

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // First of all, so that nothing after it can go wrong unseen.
        crashes = Crashes(this, VERSION)
        turnedOff = crashes.suspects.start(crashes.stopped)
        apps = Apps(applicationContext)
        Apps.last = apps
        LockWatch.start(this)
        themes = ThemeStore(this)
        wallpapers = Wallpapers(this, settings, themes)
        live = LiveEdit(::receive)

        askForFastestScreen()
        fun engine(name: String) = assets.open("engine/$name").bufferedReader().use { it.readText() }
        renderer = GlassRenderer(resources.displayMetrics.density, engine("glass.glsl"), engine("light.glsl"), this)
        renderer.rhythm.rates = rates
        renderer.quality = settings.getInt("quality", 2)
        enginePane = engine("pane.agsl")
        makePageGlass(enginePane)
        setPageGlass()
        renderer.clarity = settings.getInt("clarity", 1).coerceIn(0, 2)
        followsPhone = settings.getBoolean("followsPhone", true)
        freely = settings.getBoolean("freely", true)
        tilt = TiltWatch(this, ui) { x, y ->
            renderer.light.tilt(x, y)
            wake()
            Where.glass?.let { glass ->
                glass.light.tilt(x, y)
                for (page in pages) if (page.visibility == View.VISIBLE) page.relight()
                own.relight()
                if (menu.visibility == View.VISIBLE) menu.invalidate()
            }
        }
        pageCount = settings.getInt("pages", 2).coerceIn(1, Pager.MOST)
        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 0, 0, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setOnTouchListener { _, event -> onHomeTouch(event) }
        }
        text = HomeText(this)
        text.hint = "Hold an app in the list and drag it here,\nor hold this spot to add a widget."
        val moved = getSharedPreferences("texts", Context.MODE_PRIVATE)
        text.spots = object : HomeText.Spots {
            override fun get(name: String) = moved.getString(name, null)
            override fun put(name: String, value: String?) = moved.edit().putString(name, value).apply()
        }
        val saved = getSharedPreferences("choices", Context.MODE_PRIVATE)
        places = Places(object : Places.Store {
            override fun get(slot: String) = saved.getString(slot, null)
            override fun put(slot: String, value: String?) = saved.edit().putString(slot, value).apply()
        })
        drawer = Drawer(this, apps, renderer) {
            if (drawer.leads) {
                // The page asks for each picture right after it moved, so the two are always in step.
                if (surface.renderMode != GLSurfaceView.RENDERMODE_WHEN_DIRTY) surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                surface.requestRender()
            } else {
                wake()
            }
        }
        drawer.onClosed = ::wake
        drawer.onHold = { app, x, y, radius ->
            appMenu(app, x, y, radius)
            root.offer({ fx, fy ->
                dropMenu()
                drawer.close()
                val content = asContent(app)
                current?.stage?.theme?.let { shown(it, content) }?.let {
                    carry.float(Carry.Load(content, it.label, it.key, it.picture, it.rgb), fx, fy)
                    follow()
                }
            }, ::carryOn)
        }
        panel = Panel(this, Side.TOP)
        folder = Panel(this, Side.POINT)
        sheet = Panel(this, Side.BOTTOM)
        own = OwnWidgets(this, ownHost)
        widgets = Widgets(this, ui, crashes, own, ::work)
        widgetPage = WidgetPage(this, widgets)
        layer = WidgetLayer(this, widgets, widgetHost)
        layer.covered = { x, y -> text.textAt(x, y) >= 0 }
        ghost = Ghost(this)
        widgets.onBroken = ::rebuildWidget
        widgets.onPick = { blocks, first ->
            when {
                blocks == null -> if (first || pickPage == sheetPage) sheet.close()
                first -> {
                    openSheet(blocks, true)
                    pickPage = sheetPage
                }
                // Another page may be open by now, and that one stays.
                sheet.isOpen && pickPage == sheetPage -> showSheet(blocks, false)
            }
            sheet.isOpen && pickPage == sheetPage
        }
        menu = GlassMenu(this)
        whisper = Whisper(this)
        status = StatusLine(this)
        signal = PhoneSignal(this) { phoneSoon() }
        link = PhoneLink(this, ui) { phoneSoon() }
        // Several changes in a row, like a moving slider, count as one.
        controls = Controls(this, ui, {
            ui.removeCallbacks(refresh)
            ui.postDelayed(refresh, 60)
        }, ::explainRefusal)
        music = MusicWatch(this) {
            fillPanel()
            playingSoon()
        }
        panel.onClosed = {
            expanded.clear()
            switches?.fold()
        }
        banner = buildBanner()
        check = SpeedCheck(this, renderer, ui, { scene() }, {
            text.notice = it
            frontsSoon()
        }, ::wake, ::showSpeed)

        root = Root(this)
        root.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(text, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        for (page in pages) root.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        for (page in pages) page.onMoved = { out ->
            if (art?.theme?.darkStatusIcons == true) colorStatus()
            // The panel slides in behind the line at the top, so that steps aside until the panel is in its place.
            if (page === panel) status.alpha = maxOf(1f - out * 8f, (out - 0.88f) / 0.12f).coerceIn(0f, 1f)
            if (page === drawer) {
                text.invalidate()
                layer.invalidate()
            }
        }
        editor = WallpaperEditor(this) { look ->
            renderer.trial = look
            wake()
        }
        root.addView(editor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        text.lid = drawer
        layer.lid = drawer
        val size = (Ghost.SIZE * unit).toInt()
        root.addView(ghost, FrameLayout.LayoutParams(size, size))
        root.addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(whisper, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, 0, Gravity.TOP))
        val side = (16 * unit).toInt()
        root.addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            setMargins(side, 0, side, 0)
        })
        frost = Frost(root, surface, ui) { listOf(menu, whisper, status, ghost, editor) }
        surface.addOnLayoutChangeListener { _, l, t, r, b, l0, t0, r0, b0 ->
            if (r - l != r0 - l0 || b - t != b0 - t0) ui.post { showWidgets() }
        }
        root.viewTreeObserver.addOnPreDrawListener {
            keepEdges()
            true
        }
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

    private var ownsEdges = false

    /** With gesture navigation, a swipe from the side means "back". On the home pages it turns the page instead. */
    private fun keepEdges() {
        if (Build.VERSION.SDK_INT < 29) return
        val now = !menu.isOpen && (pages.none { it.visibility == View.VISIBLE } || editor.isOpen)
        if (now == ownsEdges || root.width == 0) return
        ownsEdges = now
        root.systemGestureExclusionRects = if (now) listOf(Rect(0, 0, root.width, root.height)) else emptyList()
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
        editor.bottomRoom = bottom
        whisper.setPadding(0, 0, 0, bottom)
        status.visibility = if (ownBar) View.VISIBLE else View.GONE
        status.layoutParams = status.layoutParams.apply { height = top }
        // Only a camera in the upper middle is in the way. One in a corner makes the line keep its usual distance.
        val hole = insets.displayCutout?.boundingRects?.firstOrNull {
            it.top < top && it.left > surface.width * 0.25f && it.right < surface.width * 0.75f
        }
        status.holeLeft = hole?.left ?: 0
        status.holeRight = hole?.right ?: 0
        status.invalidate()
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
                    "Hold an empty spot to choose a theme or wallpaper again."
                wallpapers.choice = ""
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
                    if (failed != null && (ready.stage.theme.id != FIRST || ready.stage.theme.isDressed)) {
                        tell(failed)
                        wallpapers.choice = ""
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
        NoteService.watch(this) { notesChanged() }
        NoteService.wake(this)
        music.start()
        controls.start()
        signal.start()
        link.start()
        phoneChanged()
        widgets.startListening()
        visibleSince = SystemClock.uptimeMillis()
        notesChanged()
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        current?.let { drawBehindBars(it.stage.theme.darkStatusIcons) }
        surface.onResume()
        pageGlass?.moves = TiltWatch.movesAllowed(this)
        setPageGlass()
        if (wantsLock) {
            wantsLock = false
            if (LockWatch.mayOpen(this)) ui.post { switchLock(true) }
        }
        if (LockWatch.failed(this)) say("The lock page did not start, so it is off again.")
        if (away) greet(0.3f)
        away = false
        if (followsPhone) tilt.start()
        ui.post { readRefreshRate() }
        notesChanged()
        frontsSoon()
        wake()
        // Live editing only makes sense, and is only open, while USB debugging is on.
        if (Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1) live.start() else live.stop()
    }

    override fun onPause() {
        onScreen = false
        ui.removeCallbacks(rest)
        touch.cancel()
        carry.cancel()
        check.stop()
        tilt.stop()
        renderer.light.letGo()
        surface.onPause()
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(clock)
        NoteService.stopWatching(this)
        music.stop()
        controls.stop()
        signal.stop()
        link.stop()
        widgets.stopListening()
        visibleSince = 0L
        away = true
        editor.cancel()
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

    /** The glass forms, and its light travels around it once. [from] is how much glass is there already. */
    private fun greet(from: Float) {
        if (!TiltWatch.movesAllowed(this)) return
        renderer.light.arrive(from)
        wake()
    }

    /** The home button was pressed while the home screen was already open. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val open = menu.isOpen || pages.any { it.isOpen }
        closePages()
        // Coming back from an app shows the page you left. Only a second press goes to the first one.
        if (!open && onceVisible()) goTo(0)
    }

    private fun onceVisible() = visibleSince != 0L && SystemClock.uptimeMillis() - visibleSince > 500

    private fun closePages(quickly: Boolean = false) {
        dropMenu(quickly)
        layer.stopStretching()
        for (page in pages) page.close(quickly)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // A home screen has nothing behind it, so back only closes what is open.
        val top = pages.lastOrNull { it.isOpen }
        when {
            menu.isOpen -> menu.close()
            editor.cancel() -> {}
            panel.isOpen && panel.stopReply() -> {}
            top != null -> top.close()
            layer.stopStretching() -> {}
            pager.aim > 0 -> goTo(0)
            !isHome() -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICTURE) {
            if (resultCode == RESULT_OK) data?.data?.let { tryPicture(it) }
            return
        }
        widgets.onResult(requestCode, resultCode == RESULT_OK)
    }

    // ---- themes ----

    /** Reads a theme and finds its apps. Slow, so never call it on the main thread. */
    private fun prepare(files: ThemeFiles): Ready {
        // The same files give the same theme, so pages that did not change can stay as they are.
        val old = latest?.takeIf { it.files === files }
        val theme = old?.stage?.theme ?: wallpapers.dress(themes.read(files), trying)
        val fonts = old?.fonts ?: Fonts(this, theme)
        val pages = ArrayList<HomePage>()
        val spots = ArrayList<WidgetSpot>()
        val empty = HashSet<Int>()
        for (number in 0 until pageCount) {
            val inside = HashMap<Slot, Shown?>()
            val board = board(theme, number, inside)
            for (b in board.blocks) spots.add(WidgetSpot(number, b.slot.app, b.id, board.box(b.slot, b.wide, b.tall)))
            if (number > 0 && apps.all.isNotEmpty() && board.empty) empty.add(number)
            val sheet = IconSheet()
            val look = ArrayList<String>()
            val icons = ArrayList<HomeIcon>()
            for (slot in board.slots) {
                val s = inside.getValue(slot)
                val where = if (slot.loose) "${slot.app} ${slot.x} ${slot.y} ${slot.outline}" else slot.app
                look.add(if (s == null) "$where -" else "$where ${s.label}|${s.key}|${s.packages.sorted()}")
                if (s == null || icons.size == Theme.MAX_ICONS) continue
                val cell = when (s.picture) {
                    is String -> sheet.drawing(s.key, s.picture)
                    is Bitmap -> sheet.app(s.key, s.picture)
                    is List<*> -> sheet.folder(s.key, s.picture.filterNotNull())
                    else -> -1
                }
                icons.add(HomeIcon(slot, s.label, cell, s.rgb, s.packages, s.key, s.picture))
            }
            val same = old?.stage?.pages?.firstOrNull { it.look == look }
            pages.add(same ?: HomePage(look, Scene(theme, icons), sheet))
        }
        val faces = faces(theme)
        val look = pages.flatMap { it.look } + spots.map { "${it.page} ${it.slot} ${it.id} ${it.box.left} ${it.box.top} ${it.box.right} ${it.box.bottom}" } +
            empty.sorted().toString() + faces.map { "${it.key} ${it.value.role}" }.sorted()
        return Ready(files, Stage(theme, pages), fonts, look, spots, empty, faces)
    }

    private var facesOf: List<AppEntry>? = null
    private var roles: Map<String, String> = emptyMap()

    /** The apps that this theme has a drawing for, so they look the same in the list as on the home screen. */
    private fun faces(theme: Theme): Map<String, Face> {
        val all = apps.all
        if (facesOf !== all) {
            // Looking up which app does what takes a moment, so remember it until apps come or go.
            val found = HashMap<String, String>()
            for (role in Apps.ROLES) apps.find(role)?.let { found[role] = it.key }
            roles = found
            facesOf = all
        }
        val faces = HashMap<String, Face>()
        for (slot in theme.home.slots) {
            val drawing = theme.glyphs[slot.icon ?: continue] ?: continue
            // An app that was picked for this drawing comes before the one the phone suggests.
            val picked = places.at(slot.app) as? Content.App
            val key = picked?.takeIf { it.drawing == slot.app }?.key ?: roles[slot.app] ?: continue
            if (key !in faces) faces[key] = Face(slot.app, drawing, slot.rgb)
        }
        return faces
    }

    /** An app the way the list shows it: with the theme's drawing if it has one. */
    private fun asContent(app: AppEntry) = Content.App(app.key, drawer.faces[app.key]?.role)

    /** One home page as places. [inside] gets what is shown at each of them. */
    private fun board(theme: Theme, page: Int, inside: HashMap<Slot, Shown?> = HashMap()): Board {
        val loose = Board.loose(theme.home, page, places, theme.radius)
        for (slot in theme.home.slots(page) + loose) inside[slot] = shown(theme, places.at(slot.app))
        return Board(theme.home, page, { places.at(it.app) }, loose, theme.radius) { inside[it] != null }
    }

    /** Works out the name, picture and app for something on the home screen. Null means the place is free. */
    private fun shown(theme: Theme, content: Content): Shown? = when (content) {
        Content.Empty, is Content.Widget -> null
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
        latest = ready
        check.stop()
        renderer.show(ready.stage) { problem ->
            ui.post {
                if (problem == null) {
                    val sameTheme = current?.stage?.theme === ready.stage.theme
                    current = ready
                    val a = art?.takeIf { sameTheme }
                        ?: GlassArt(ready.stage.theme, resources.displayMetrics.density) { ready.fonts.weight(it) }
                    art = a
                    text.show(ready.stage, ready.fonts, a)
                    text.empty = ready.empty
                    if (!pager.moving) text.page = pager.page
                    drawer.faces = ready.faces
                    showWidgets()
                    frontsSoon()
                    if (sameTheme) {
                        drawer.refresh()
                        notesChanged()
                        done(null)
                        return@post
                    }
                    val pane = ready.stage.theme.paneSource ?: enginePane
                    if (pane != paneSource && !makePageGlass(pane)) {
                        if (paneSource != enginePane) makePageGlass(enginePane)
                        say("This theme's pane.agsl does not work on this phone, so pages have the usual glass.")
                    }
                    greet(0f)
                    if (ready.stage.theme.glassSource?.let { GlassRenderer.isNew(it) } == false) {
                        say("This theme's glass.glsl was made for an older Droplet, so you see the usual glass.")
                    }
                    layer.color = a.textColor
                    layer.grey = a.theme.grey
                    ghost.style(a, ready.stage.theme.radius * surface.width / unit / ready.stage.theme.home.width)
                    drawer.style(a, ready.fonts)
                    panel.style(a, ready.fonts)
                    folder.style(a, ready.fonts)
                    sheet.style(a, ready.fonts)
                    widgets.style(a)
                    widgetPage.style(a)
                    menu.style(a, ready.fonts)
                    whisper.style(a)
                    switches = null
                    levels.clear()
                    deck = null
                    colorStatus()
                    showBackdrop()
                    ui.removeCallbacks(warmUp)
                    ui.postDelayed(warmUp, 900)
                    if (LockWatch.isOn(this)) ui.postDelayed({ LockLook.prepare(this, true) }, 1500)
                    notesChanged()
                    drawBehindBars(ready.stage.theme.darkStatusIcons)
                    if (starting) {
                        starting = false
                        settings.edit().putBoolean("starting", false).apply()
                        // The apps may have been read before this theme was on screen.
                        appsChanged()
                        laterPicture?.let { tryPicture(it) }
                        laterPicture = null
                        if (crashes.stopped) ui.postDelayed({ explainCrash() }, 1200) else welcome()
                    }
                } else {
                    latest = current
                }
                done(problem)
            }
        }
        wake()
    }

    /** Makes what pages and cards consist of. Returns false if this phone does not understand the program. */
    private fun makePageGlass(source: String): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        try {
            val fresh = LiveGlass(source, source != enginePane)
            fresh.density = unit
            fresh.moves = pageGlass?.moves ?: true
            val soft = backdrop
            val sharp = sharpBackdrop
            if (soft != null && sharp != null) fresh.wallpaper(soft, sharp)
            pageGlass = fresh
            paneSource = source
        } catch (e: RuntimeException) {
            // Without one the pages have the flat glass of older phones.
            pageProblem = e.message.orEmpty().take(300)
            return false
        }
        setPageGlass()
        return true
    }

    /** The setting for the glass counts for the pages too. */
    private fun setPageGlass() {
        Where.glass = pageGlass?.takeIf { renderer.quality > 0 }
        pageGlass?.full = renderer.quality == 2
        if (::own.isInitialized) own.relight()
    }

    private fun showBackdrop() {
        val color = current?.stage?.theme?.panelColor ?: return
        for (page in pages) if (page !== folder) page.setBackdrop(backdrop, color, art?.theme)
        own.relight()
    }

    /** Prepares the pages while nothing happens, so the first swipe does not stutter. */
    private val warmUp = Runnable {
        if (!onScreen || pages.any { it.visibility == View.VISIBLE }) return@Runnable
        art?.theme?.let { theme -> Where.glass?.let { glass -> root.warm = { glass.warm(it, theme) } } }
        val nothing = Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        fillPanel(true)
        panel.page.draw(nothing)
        drawer.prepare("") { open(it, drawer.tapped) }
        widgetPage.prepare()
    }

    // ---- the line at the top ----

    private val refresh = Runnable {
        phoneChanged()
        fillPanel()
    }

    private val phoneNews = Runnable { phoneChanged() }

    /** Signal strength can change many times a second, so read it at most a few times. */
    private fun phoneSoon() {
        ui.removeCallbacks(phoneNews)
        ui.postDelayed(phoneNews, 250)
    }

    private fun phoneChanged() {
        signal.check()
        val marks = ArrayList<String>()
        if (controls.isOn("airplane")) marks.add("airplane")
        if (controls.isOn("dnd")) marks.add("dnd")
        if (controls.vibrates) marks.add("vibrate") else if (controls.silent) marks.add("silent")
        if (controls.isOn("hotspot")) marks.add("hotspot")
        if (link.vpn) marks.add("key")
        if (link.headset) marks.add("headset") else if (controls.isOn("bluetooth")) marks.add("bluetooth")
        if (controls.isOn("alarm")) marks.add("alarm")
        if (controls.isOn("location")) marks.add("location")
        if (controls.isOn("nfc")) marks.add("nfc")
        status.state = PhoneState(
            wifi = link.wifiLevel, signal = signal.level, network = if (link.onMobile) signal.kind else "",
            battery = batteryLevel, charging = charging, saver = controls.isOn("saver"), marks = marks
        )
        status.apps = if (NoteService.isAllowed(this)) NoteService.shapes(this, (15 * unit).toInt()) else emptyList()
    }

    override fun onConfigurationChanged(now: Configuration) {
        super.onConfigurationChanged(now)
        // Dark mode or the language may be different now.
        text.invalidate()
        refresh.run()
    }

    private fun colorStatus() {
        val art = art ?: return
        val onPage = pages.any { it.share > 0.5f }
        status.style(art, if (art.theme.darkStatusIcons && !onPage) GlassArt.alpha(0x101418, 0.85f) else art.textColor)
    }

    override fun onBackdrop(soft: Bitmap, sharp: Bitmap) {
        ui.post {
            backdrop = soft
            sharpBackdrop = sharp
            pageGlass?.wallpaper(soft, sharp)
            if (LockWatch.isOn(this)) keepForLock()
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
                            tidy()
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

    // ---- wallpapers ----

    /** The picture you are trying as a wallpaper at the moment. */
    @Volatile private var trying: OwnPicture? = null

    private fun wallpaperPage() = work {
        val now = current?.stage?.theme ?: return@work
        val others = themes.ids().filter { it != now.id }.mapNotNull { id ->
            try { id to themes.read(themes.files(id)).name } catch (e: ThemeProblem) { null }
        }
        val small = if (wallpapers.hasOwn) wallpapers.thumbnail() else null
        ui.post {
            val art = art ?: return@post
            val choice = wallpapers.choice
            val rows = arrayListOf(
                Row(if (wallpapers.hasOwn) "Choose another picture" else "Choose a picture", "From your gallery", "gallery") { pickPicture() }
            )
            if (wallpapers.hasOwn) {
                val active = choice == Wallpapers.OWN
                rows.add(Row("Your picture", if (active) "" else "The one you used before", "gallery", icon = { small }, checked = active) {
                    if (!active) useWallpaper(Wallpapers.OWN)
                })
                rows.add(Row("Adjust your picture", "Move, zoom, blur or darken it", "pencil") { adjustPicture() })
            }
            val ready = arrayListOf(
                Row("${now.name}'s wallpaper", "Comes with this theme", "palette", checked = choice.isEmpty() || choice == now.id) {
                    useWallpaper("")
                }
            )
            for ((id, name) in others) {
                ready.add(Row("$name's wallpaper", "", "palette", checked = choice == id) { useWallpaper(id) })
            }
            openSheet(
                listOf(
                    HeaderBlock(art, "Wallpaper") { sheet.close() }, RowsBlock(art, rows, 0), RowsBlock(art, ready, 1), SpaceBlock(16f)
                ), true
            )
        }
    }

    private fun useWallpaper(choice: String) {
        wallpapers.choice = choice
        sheet.close()
        dressAgain()
    }

    /** Reads the theme again, with the wallpaper that is chosen now. */
    private fun dressAgain(then: (worked: Boolean) -> Unit = {}) = work {
        val id = current?.stage?.theme?.id ?: return@work
        val ready = try {
            prepare(themes.files(id))
        } catch (e: ThemeProblem) {
            ui.post {
                tell(e.message)
                then(false)
            }
            return@work
        }
        ui.post {
            show(ready) { problem ->
                tell(problem)
                then(problem == null)
            }
        }
    }

    /** Asks the phone for a picture. Droplet only ever sees the one you choose, so it needs no permission. */
    private fun pickPicture() {
        val ways = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 33) ways.add(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"))
        for (action in listOf(Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT)) {
            ways.add(Intent(action).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE))
        }
        for (way in ways) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(way, PICTURE)
                return
            } catch (e: RuntimeException) {
                // This phone has no such page, so ask in the next way.
            }
        }
        say("No app on this phone can show your pictures.")
    }

    /** A picture that was chosen while Droplet was not even running, because the phone needed its memory. */
    private var laterPicture: Uri? = null

    private fun tryPicture(uri: Uri) {
        if (current == null) {
            laterPicture = uri
            return
        }
        sheet.close(true)
        say("Opening your picture")
        work {
            val theme = current?.stage?.theme ?: return@work
            val picture = try {
                wallpapers.open(uri, Wallpapers.brightness(theme.textColor) > 0.5f, surface.width / surface.height.toFloat())
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            }
            ui.post { if (picture != null) edit(picture) else say("This picture could not be opened.") }
        }
    }

    private fun adjustPicture() = work {
        val picture = wallpapers.own()
        ui.post { if (picture != null) edit(picture) else say("Your picture is gone. Choose another one.") }
    }

    /** Puts a picture behind the home screen for now, and lets you move it until you like it. */
    private fun edit(picture: OwnPicture) {
        sheet.close()
        trying = picture
        renderer.trial = null
        renderer.trying = true
        dressAgain { worked ->
            val art = art
            if (trying !== picture) return@dressAgain
            if (!worked) {
                // The wallpaper before is still there, and the message says why.
                trying = null
                renderer.trying = false
                return@dressAgain
            }
            if (art == null || !onScreen) return@dressAgain stopTrying()
            whisper.hide()
            editor.open(picture, art) { look ->
                trying = null
                if (look == null) {
                    stopTrying()
                    return@open
                }
                work {
                    val kept = try {
                        wallpapers.keep(picture.with(look))
                        true
                    } catch (e: IOException) {
                        false
                    }
                    ui.post {
                        stopTrying()
                        if (!kept) say("The phone could not save the picture. Is its storage full?")
                    }
                }
            }
        }
    }

    /** Back to the wallpaper that is chosen now. */
    private fun stopTrying() {
        trying = null
        renderer.trying = false
        dressAgain { renderer.trial = null }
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
            val note = if (ready.stage.theme.isDressed) ", with the wallpaper you chose there" else ""
            return "${ready.stage.theme.name} is on the phone$note (${SystemClock.elapsedRealtime() - began} ms)"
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
            widgetPage.stale()
            layer.forget()
            showWidgets()
            appsChanged()
        }
    }

    /** Refreshes the list, and the home pages too if something on them is different now. */
    private fun appsChanged(then: () -> Unit = {}) {
        drawer.refresh()
        if (current == null) return
        work {
            // Read the very files that are on screen, which may not be the saved ones.
            val now = latest ?: return@work
            val fresh = prepare(now.files)
            if (fresh.look == now.look) {
                ui.post(then)
                return@work
            }
            latest = fresh
            ui.post {
                show(fresh) { problem ->
                    problem?.let { tell(it) }
                    then()
                }
            }
        }
    }

    private fun open(app: AppEntry, from: Rect?) {
        try {
            // It grows out of its droplet. Without one it comes up from the middle.
            val options = if (from != null) {
                ActivityOptions.makeClipRevealAnimation(surface, from.left, from.top, from.width(), from.height())
            } else {
                ActivityOptions.makeCustomAnimation(this, R.anim.app_enter, R.anim.home_stay)
            }
            getSystemService(LauncherApps::class.java)
                .startMainActivity(app.component, Process.myUserHandle(), from, options.toBundle())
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

    private fun openDrawer(withKeyboard: Boolean) = drawer.open("", withKeyboard) { open(it, drawer.tapped) }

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

    private fun home(): HomePage? = current?.stage?.pages?.getOrNull(pager.page)
    private fun scene(): Scene? = home()?.scene

    /** Places with nothing in them on a page, in the theme's order. */
    private fun freeSlots(page: Int = pager.aim): List<Slot> {
        val theme = current?.stage?.theme ?: return emptyList()
        // Until the apps are known, every place that holds one would look free.
        if (apps.all.isEmpty()) return emptyList()
        return board(theme, page).free
    }

    /** The page on screen first, then the ones after it, then the rest. */
    private fun pagesFromHere(): List<Int> = (pager.aim until pageCount) + (0 until pager.aim)

    /** Puts something in the first free place, on a new page if there is none. False if there is no room at all. */
    private fun putInFreePlace(content: Content, name: String): Boolean {
        if (current == null || apps.all.isEmpty()) return false
        for (page in pagesFromHere()) {
            val slot = freeSlots(page).firstOrNull() ?: continue
            put(slot.app, content)
            if (page != pager.aim) say("$name is on page ${page + 1}", "Show") { goTo(page) }
            return true
        }
        if (pageCount >= Pager.MOST) return false
        val page = pageCount
        setPages(page + 1)
        places.put(Home.name(page, 0), content)
        appsChanged { say("$name is on page ${page + 1}", "Show") { goTo(page) } }
        return true
    }

    private fun setPages(count: Int) {
        pageCount = count.coerceIn(1, Pager.MOST)
        settings.edit().putInt("pages", pageCount).apply()
    }

    /** Whether icons and widgets may lie anywhere, or only in the theme's places. */
    private var freely = true

    private fun hasLoose(page: Int) = places.loose(page).isNotEmpty()

    /** Moves everything on a page that lies between the theme's places into the nearest ones that are free. */
    private fun lineUp(page: Int) {
        val theme = current?.stage?.theme ?: return
        if (apps.all.isEmpty()) return
        val before = HashMap<String, Pair<Content, Spot?>>()
        val spots = places.loose(page).toMap()
        fun remember(name: String) { if (name !in before) before[name] = places.at(name) to spots[name] }
        var left = 0
        // Widgets need the most room, so they go first.
        val things = Board.loose(theme.home, page, places, theme.radius)
            .sortedWith(Comparator { a, b ->
                val wa = if (places.at(a.app) is Content.Widget) 0 else 1
                val wb = if (places.at(b.app) is Content.Widget) 0 else 1
                if (wa != wb) wa - wb else a.y.compareTo(b.y)
            })
        for (slot in things) {
            val content = places.at(slot.app)
            val board = board(theme, page)
            val own = board.slots.firstOrNull { it.app == slot.app }
            val to = if (content is Content.Widget) board.nearest(slot.x, slot.y, content.wide, content.tall, own)
            else board.placesWithout(own).filter { !it.dock }.minByOrNull { hypot(it.x - slot.x, it.y - slot.y) }
            if (to == null) {
                left++
                continue
            }
            remember(slot.app)
            remember(to.app)
            places.put(slot.app, Content.Empty)
            places.put(to.app, content)
        }
        appsChanged()
        val undo = {
            for ((name, was) in before) was.second?.let { places.place(name, was.first, it) } ?: places.put(name, was.first)
            appsChanged()
        }
        if (before.isEmpty()) say("There is no free place in the rows.")
        else say(if (left > 0) "Lined up what fits" else "Everything is in line", "Undo", undo)
    }

    private fun goTo(page: Int) {
        if (check.running) return
        whisper.hide()
        pager.go(page)
        follow()
        wake()
    }

    private fun addPage() {
        if (pageCount >= Pager.MOST) return
        val page = pageCount
        setPages(page + 1)
        appsChanged { goTo(page) }
    }

    private fun removePage(page: Int) {
        val theme = current?.stage?.theme ?: return
        val board = board(theme, page)
        val icons = board.slots.count { !it.dock && it !in board.free } - board.blocks.size
        fun go() {
            for (b in board.blocks) widgets.delete(b.id)
            places.removePage(page, pageCount)
            setPages(pageCount - 1)
            if (pager.aim >= pageCount) pager.go(pageCount - 1)
            follow()
            appsChanged()
        }
        if (board.empty) return go()
        popup(
            "Remove page ${page + 1}?",
            if (icons > 0) "Its icons leave the home screen. The apps stay on your phone." else "Its widgets go away with it.",
            buttons = listOf(Choice("Remove") { go() }, Choice("Cancel"))
        )
    }

    /** The page that was added while something was dragged past the last one. It goes away again if nothing stays there. */
    private var madePage = -1

    private fun trimPages() {
        val page = madePage
        madePage = -1
        val theme = current?.stage?.theme ?: return
        if (page <= 0 || page != pageCount - 1 || !board(theme, page).empty) return
        if (pager.aim == page) pager.go(page - 1)
        setPages(page)
        follow()
    }

    /** Themes can have fewer places on a page. Whatever does not fit goes to the next free place. */
    private fun tidy() {
        val theme = current?.stage?.theme ?: return
        if (apps.all.isEmpty()) return
        val size = theme.home.more.columns * theme.home.more.rows
        var changed = false
        for (page in 1 until Pager.MOST) for (i in size until Theme.MAX_ICONS) {
            val name = Home.name(page, i)
            val content = places.at(name)
            if (content == Content.Empty) continue
            changed = true
            var slot = (page until pageCount).firstNotNullOfOrNull {
                val board = board(theme, it)
                if (content is Content.Widget) board.room(content.wide, content.tall) else board.free.firstOrNull { s -> !s.dock }
            }?.app
            if (slot == null && pageCount < Pager.MOST) {
                slot = Home.name(pageCount, 0)
                setPages(pageCount + 1)
            }
            if (slot == null) break
            places.put(slot, content)
            places.put(name, Content.Empty)
        }
        if (changed) appsChanged()
    }

    private fun appMenu(app: AppEntry, x: Float, y: Float, radius: Float) = dropletMenu(
        app.label,
        listOf(
            Choice("Put on home screen", "home") {
                if (putInFreePlace(asContent(app), app.label)) drawer.close()
                else say("Your home pages are full. Remove an icon, or hold one icon over another to make a folder.")
            },
            Choice("App info", "info") { appDetails(app) },
            Choice("Uninstall", "trash") {
                startSafely(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.component.packageName}")))
            }
        ), x, y, radius
    )

    /** A menu for a droplet of the real glass. A sharp piece of it stays on top of the blur, so the held icon stands out. */
    private fun dropletMenu(title: String, choices: List<Choice>, x: Float, y: Float, radius: Float) {
        val turn = ++menuTurn
        val half = radius * 1.42f
        frost.piece((x * unit).toInt(), (y * unit).toInt(), (half * unit).toInt()) { piece ->
            if (turn != menuTurn) return@piece
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            popup(
                title, choices = choices, anchor = MenuCard.Anchor(x, y, radius),
                keep = piece?.let { b -> { c: Canvas -> c.drawBitmap(b, null, RectF(x - half, y - half, x + half, y + half), paint) } }
            )
        }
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
            folder.setBackdrop(picture ?: backdrop, tint, art?.theme)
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
            lateinit var line: TilesBlock
            line = TilesBlock(art, tiles, COLUMNS, r * COLUMNS, { i ->
                val app = row[i].second.app
                val at = line.middle(i).let { folder.spot(it[0], it[1]) }
                if (app != null) open(app, around(at[0], at[1], 28f, unit)) else say("${row[i].second.label} has no app on this phone.")
            }, { i, x, y ->
                val (index, item) = row[i]
                folderItemMenu(slot, index, item, tiles[i], folder.spot(x, y), r * COLUMNS + i)
                root.offer({ fx, fy ->
                    dropMenu()
                    folder.close()
                    val load = Carry.Load(
                        content.items[index], item.label, item.key, item.picture, item.rgb, null, slot
                    ) { places.takeOut(slot, index) }
                    carry.float(load, fx, fy)
                    follow()
                }, ::carryOn)
            })
            blocks.add(line)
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
        val choices = arrayListOf(Choice("Move to home screen", "home") {
            val taken = places.takeOut(slot, index)
            if (taken != null && !putInFreePlace(taken, item.label)) say("${item.label} is only in the list of apps now.")
            if (!fillFolder(slot)) folder.close()
            appsChanged()
        }, Choice("Remove from folder", "trash") {
            places.takeOut(slot, index)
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
        val stage = current?.stage ?: return
        val badges = stage.pages.map { page ->
            page.scene.droplets.associate { d -> d.index to d.icon.packages.sumOf { counts[it] ?: 0 } }.filterValues { it > 0 }
        }
        if (badges != text.badges) {
            text.badges = badges
            frontsSoon()
        }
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
        var placed = false
        for (item in spec.items) {
            when (item) {
                // All of these share one set of tiles, where the theme names the first of them.
                "controls", "brightness", "volume", "music" -> if (!placed) {
                    placed = true
                    addDeck(art, spec, if (allowed) music.song() else null, blocks)
                }
                "notifications" -> if (allowed) addNotes(art, blocks) else blocks.add(askForNotes(art))
            }
        }
        blocks.add(SpaceBlock(16f))
        panel.page.show(blocks, opening)
    }

    /** The tiles at the top. The same ones stay, so what is in them can fill, wobble and sway. */
    private fun addDeck(art: GlassArt, spec: PanelSpec, song: Song?, blocks: ArrayList<Block>) {
        val liquids = spec.items.mapNotNull { item ->
            when (item) {
                "brightness" -> levels.getOrPut(item) {
                    Level("sun", controls.brightness) { if (controls.canWrite()) controls.brightness = it else askToWrite() }
                }.also { it.update(controls.brightness) }
                "volume" -> levels.getOrPut(item) {
                    Level("volume", controls.volume) { controls.volume = it }
                }.also { it.update(controls.volume) }
                else -> null
            }
        }
        val top = deck ?: DeckBlock(
            art, liquids, "music" in spec.items, { pressControl(it) }, { controls.openPage(it.id) }, { s, action -> pressMusic(s, action) }
        ).also { deck = it }
        val all = if ("controls" in spec.items) controls.list(buttonOrder(spec)) else emptyList()
        top.update(all, song)
        blocks.add(top)
        if (all.size <= DeckBlock.FIRST) return
        val rest = switches
            ?: ControlsBlock(art, spec.columns, { pressControl(it) }, { controls.openPage(it.id) }, always = 0).also { switches = it }
        rest.update(all.drop(DeckBlock.FIRST))
        blocks.add(rest)
    }

    /** Your own first buttons, or else the theme's, and then all the others. */
    private fun buttonOrder(spec: PanelSpec): List<String> {
        val own = settings.getString("buttons", null)?.split(',')?.filter { it in Theme.CONTROLS }
        return ((own ?: spec.controls) + Theme.CONTROLS).distinct()
    }

    private fun addNotes(art: GlassArt, blocks: ArrayList<Block>) {
        val now = System.currentTimeMillis()
        val groups = NoteService.notes.groupBy { it.packageName }.values
        if (groups.isNotEmpty()) {
            val clear = if (NoteService.notes.any { it.isClearable }) "Clear" else null
            blocks.add(SectionBlock(art, art.theme.panel.title, clear) { NoteService.dismissAll() })
        }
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
        if (NoteService.notes.isEmpty()) {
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
            Controls.Answer.ALLOW_QUIET -> popup(
                "Allow Quiet?", "Quiet turns on Do Not Disturb. Android asks you to allow this once. Find Droplet on the next page.",
                buttons = listOf(Choice("Continue") { controls.askForQuiet() }, Choice("Not now"))
            )
            Controls.Answer.OPEN_APP -> {
                val app = apps.find(c.id)
                if (app == null) controls.openPage(c.id) else {
                    panel.close()
                    open(app, null)
                }
            }
            Controls.Answer.NEEDS_HELPER -> {
                if (SwitchHelper.tooOldFor(c.id)) explainHelper(c)
                else if (!settings.getBoolean("toldAboutHelper", false)) explainHelper(c)
                // Settings only opens when asked for.
                else say("${Controls.NAMES[c.id] ?: c.label} needs the helper from your computer.", "Settings") { controls.openPage(c.id) }
            }
            Controls.Answer.CHARGING -> say("Battery saver cannot turn on while the phone is charging.")
            Controls.Answer.NO_TORCH -> say("Droplet cannot reach this phone's torch.")
            Controls.Answer.CAMERA_BUSY -> say("The camera is in use, so the torch cannot turn on.")
            Controls.Answer.DO_NOT_DISTURB -> say("Do Not Disturb is on.", "Settings") { controls.openPage("sound") }
            Controls.Answer.REFUSED -> explainRefusal(c.id)
            Controls.Answer.NEEDS_COMPUTER -> {
                if (settings.getBoolean("toldAboutComputer", false)) controls.openPage(c.id) else explainComputer(c.id)
            }
        }
    }

    private fun explainHelper(c: Control) {
        val old = SwitchHelper.tooOldFor(c.id)
        settings.edit().putBoolean("toldAboutHelper", true).apply()
        val name = Controls.NAMES[c.id] ?: c.label
        popup(
            if (old) "Update the helper" else "$name needs the helper",
            (if (old) "The helper on this phone is from an older version and does not know $name yet."
            else "Android lets no app switch $name. The helper that a computer starts on your phone can do it.") +
                "\nConnect the phone to your computer and double-click \"Set up switches\" from the newest droplet-setup. " +
                "Until then this button can only open the phone's own page.",
            buttons = listOf(Choice("Open the page") { controls.openPage(c.id) }, Choice("Close"))
        )
    }

    private fun explainRefusal(id: String) {
        val name = Controls.NAMES[id] ?: "this switch"
        if (id in Controls.HELPED) {
            val why = if (controls.helperGone) " The helper on your phone has stopped." else ""
            say("$name did not switch.$why", "Settings") { controls.openPage(id) }
            return
        }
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
            "Location and battery saver need this once.\nMobile data, airplane mode, hotspot, dark mode and NFC need it after every " +
                "restart of the phone. So do Wi-Fi and Bluetooth, if your phone blocks them.\nOn Windows, open the " +
                "droplet-setup folder and double-click \"Set up switches\". It tells you what to do.",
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
    private var pulled: Overlay? = null

    /** The clock or another text under the finger, and whether it follows the finger already. */
    private var onText = -1
    private var textMoves = false

    /** This finger stopped pages that were moving, so it is no tap on anything. */
    private var caught = false

    private val rest = Runnable { touch.rested() }

    private val touch: HomeTouch = HomeTouch(object : HomeTouch.Host {
        override fun press(x: Float, y: Float): Boolean {
            val scene = scene() ?: return false
            caught = pager.moving
            touched = if (caught) null else synchronized(scene) { scene.touchDown(x, y) }
            textMoves = false
            onText = if (caught || touched != null) -1 else text.textAt(x, y)
            if (onText >= 0) text.grabText(onText, x, y)
            return touched != null || onText >= 0
        }

        override fun release() {
            if (carry.active) carry.cancel()
            text.letTextGo(false)
            textMoves = false
            scene()?.let { synchronized(it) { it.touchUp() } }
            wake()
        }

        override fun tap(x: Float, y: Float, onIcon: Boolean) {
            val scene = scene() ?: return
            val d = touched
            if (d != null) {
                surface.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                open(d)
            } else if (!caught && onSearch(scene, x, y)) {
                openDrawer(true)
            }
        }

        override fun hold(x: Float, y: Float, onIcon: Boolean) {
            if (pager.moving) return
            surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val d = touched
            if (d != null) iconMenu(d) else homeMenu(x, y)
        }

        override fun carry(x: Float, y: Float, first: Boolean) {
            if (onText >= 0) {
                if (first) {
                    dropMenu()
                    textMoves = true
                }
                text.dragText(x, y)
                return
            }
            if (first) {
                val d = touched ?: return
                val page = home() ?: return
                // The finger wants to move the icon, so its menu goes away again.
                dropMenu()
                val slot = d.icon.slot.app
                carry.lift(Carry.Load(places.at(slot), d.icon.label, d.icon.key, d.icon.picture, d.icon.rgb, slot), d, page, x, y)
                follow()
            }
            carry.move(x, y)
        }

        override fun drop() {
            if (textMoves) {
                textMoves = false
                text.letTextGo(true)
                frontsSoon()
                return
            }
            carry.drop()
            wake()
        }

        override fun pull(side: Side): Boolean {
            val page = when (side) {
                Side.TOP -> {
                    fillPanel(true)
                    panel
                }
                Side.BOTTOM -> {
                    drawer.prepare("") { open(it, drawer.tapped) }
                    drawer
                }
                Side.LEFT -> {
                    widgetPage.prepare()
                    widgetPage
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

        override fun turn(next: Boolean): Boolean {
            // To the left of the first page are the widgets.
            if (!next && pager.aim == 0 && !pager.moving) return false
            if (next && pageCount == 1) {
                say("This is your only page.", "Add a page") { addPage() }
                return false
            }
            whisper.hide()
            pager.grab(surface.height / unit / 2f)
            follow()
            return true
        }

        override fun turning(by: Float, y: Float) = pager.drag(by, y)

        override fun turned(speed: Float) = pager.letGo(speed)
    })

    private fun onHomeTouch(event: MotionEvent): Boolean {
        if (current == null || check.running) return true
        val x = event.x / unit
        val y = event.y / unit
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                renderer.light.press(x, y)
                touch.width = surface.width / unit
                touch.height = surface.height / unit
                touch.down(x, y)
                ui.removeCallbacks(rest)
                ui.postDelayed(rest, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(HomeTouch.HOLD))
            }
            MotionEvent.ACTION_MOVE -> {
                renderer.light.move(x, y)
                // While the phone is busy a whole swipe can arrive at once, so look at every point of it.
                for (i in 0 until event.historySize) {
                    touch.move(event.getHistoricalX(i) / unit, event.getHistoricalY(i) / unit, event.getHistoricalEventTime(i))
                }
                touch.move(x, y, event.eventTime)
            }
            MotionEvent.ACTION_UP -> touch.up(x, y, event.eventTime)
            MotionEvent.ACTION_CANCEL -> touch.cancel()
            // The first finger left while another one is still down.
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0) touch.cancel()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) renderer.light.letGo()
        if (!touch.waiting) ui.removeCallbacks(rest)
        wake()
        return true
    }

    private fun onSearch(scene: Scene, x: Float, y: Float): Boolean {
        val home = scene.theme.home
        val mark = home.search ?: return false
        return hypot(x - mark.x * scene.width / home.width, y - mark.y * scene.height / home.height) < 34f
    }

    // ---- moving pages ----

    private var following = false

    /** Runs for every picture on the screen while the pages move or something is being carried. */
    private val step: Runnable = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val moving = pager.moving
            if (moving) {
                text.moved(pager.at)
                layer.at = pager.at
            }
            val carrying = carry.tick(now) or carryWidget(now)
            text.keepDots = carrying
            if (moving || carrying) surface.postOnAnimation(this) else following = false
        }
    }

    private fun follow() {
        if (following) return
        following = true
        surface.postOnAnimation(step)
    }

    override fun onSlide(moving: Boolean) {
        ui.post { if (moving) departed() else arrived() }
    }

    private fun departed() {
        text.moving = true
        follow()
    }

    /** The pages came to rest. The still texts appear first, and then the moving picture of them goes. */
    private fun arrived() {
        if (pager.moving) return
        text.page = pager.page
        text.moving = false
        text.moved(pager.page.toFloat())
        layer.at = pager.page.toFloat()
        widgetEdge.arrived(SystemClock.uptimeMillis())
        text.postOnAnimation {
            text.postOnAnimation {
                renderer.rest()
                wake()
            }
        }
        frontsSoon()
    }

    /** What each page looked like when its texts were last made into a picture. */
    private val fronts = HashMap<HomePage, String>()

    private val paintFronts = Runnable { makeFronts() }

    private fun frontsSoon() {
        ui.removeCallbacks(paintFronts)
        ui.postDelayed(paintFronts, 120)
    }

    /** Makes pictures of the texts on this page and its neighbours, so they can move together with the glass. */
    private fun makeFronts() {
        val stage = current?.stage ?: return
        if (stage.pages.size < 2 || !onScreen) return
        fronts.keys.retainAll(stage.pages.toSet())
        var made = false
        for (i in pager.page - 1..pager.page + 1) {
            val page = stage.pages.getOrNull(i) ?: continue
            var hidden = 0
            for (d in page.scene.droplets) if (d.hidden) hidden = hidden or (1 shl d.index)
            val look = text.look(i, hidden)
            if (renderer.hasFront(page) && fronts[page] == look) continue
            renderer.front(page, text.picture(i, hidden) ?: continue)
            fronts[page] = look
            made = true
        }
        if (made) wake()
    }

    // ---- carrying icons over the pages ----

    private fun dropMenu(quickly: Boolean = false) {
        menuTurn++
        menu.close(quickly)
    }

    /** The rest of a touch that took something out of a list. */
    private fun carryOn(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> carry.move(e.x / unit, e.y / unit)
            MotionEvent.ACTION_UP -> carry.drop()
            MotionEvent.ACTION_CANCEL -> carry.cancel()
        }
        follow()
        wake()
    }

    private val carry: Carry = Carry(object : Carry.Host {
        override val pager get() = renderer.pager
        override val places get() = this@HomeActivity.places
        override fun stage() = current?.stage
        override fun board(page: Int) = board(current!!.stage.theme, page)
        override fun covered() = pages.any { it.share > 0.12f }

        override fun ghost(load: Carry.Load?, x: Float, y: Float) = if (load == null) ghost.hide() else ghost.show(load, x, y)

        override fun guest(page: HomePage, load: Carry.Load) {
            load.picture?.let { renderer.guest(page, IconSheet.cell(it)) }
        }

        override fun rings(slots: List<Slot>) {
            text.rings = slots
        }

        override val freely get() = this@HomeActivity.freely

        override fun addPage(then: () -> Unit): Boolean {
            if (pageCount >= Pager.MOST) return false
            madePage = pageCount
            setPages(pageCount + 1)
            appsChanged(then)
            return true
        }

        override fun namesChanged() = makeFronts()

        override fun changed() {
            trimPages()
            appsChanged()
        }

        override fun tell(words: String, undo: (() -> Unit)?) = say(words, if (undo == null) "" else "Undo") { undo?.invoke() }

        override fun buzz() {
            surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        override fun wake() {
            this@HomeActivity.wake()
            follow()
        }
    })

    // ---- Droplet's own widgets ----

    private val ownHost = object : OwnWidgets.Host {
        override val musicAllowed get() = NoteService.isAllowed(this@HomeActivity)
        override fun appeared() = playingSoon()

        override fun music(song: Song?, action: String) {
            when {
                song != null -> pressMusic(song, action)
                !musicAllowed -> openNoteAccess()
                else -> apps.find("music")?.let { open(it, null) } ?: say("No music app was found.")
            }
        }

        override fun play(track: Track) {
            if (music.play(track)) return
            // Its player is closed, so it has to open to find the song.
            val find = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(track.packageName)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
                .putExtra(MediaStore.EXTRA_MEDIA_TITLE, track.title)
                .putExtra(MediaStore.EXTRA_MEDIA_ARTIST, track.artist)
                .putExtra(SearchManager.QUERY, "${track.title} ${track.artist}".trim())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(find)
            } catch (e: RuntimeException) {
                apps.ofPackage(track.packageName)?.let { open(it, null) }
            }
        }

        override fun battery() = startSafely(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
    }

    /** Players send several changes at once, so the widgets wait for the last of them. */
    private fun playingSoon() {
        ui.removeCallbacks(nowPlaying)
        ui.postDelayed(nowPlaying, 90)
    }

    private val nowPlaying = Runnable {
        // While the home screen is away nothing is known, and the widgets keep what they show.
        if (!own.showsMusic) return@Runnable
        if (!music.on) {
            if (!ownHost.musicAllowed) own.playing(null, emptyList())
            return@Runnable
        }
        work {
            val song = music.song()
            SongLog.load(this)
            val next = music.next()
            // Songs you played come first, as you may want them again. What the player has next fills the rest.
            val known = SongLog.played.map { old ->
                val there = next.firstOrNull { SongLog.same(it, old.title, old.artist) } ?: return@map old
                Track(old.title, old.artist, old.picture ?: there.picture, old.packageName, there.mediaId ?: old.mediaId, there.queueId)
            }
            val list = (known + next.filter { n -> known.none { SongLog.same(it, n.title, n.artist) } })
                .filter { song == null || !SongLog.same(it, song.title, song.artist) }
            ui.post { if (music.on) own.playing(song, list) }
        }
    }

    // ---- widgets on the pages ----

    private var lifted: WidgetLayer.Item? = null
    private var liftedAt = 0f
    private var addingForWidget = false
    private val widgetEdge = EdgeHold()

    /** The size of the screen compared to the size the theme was made for. */
    private fun scales(): Pair<Float, Float>? {
        val home = current?.stage?.theme?.home ?: return null
        if (surface.width == 0) return null
        return surface.width / unit / home.width to surface.height / unit / home.height
    }

    private fun onScreen(box: Board.Box, by: Pair<Float, Float>) =
        RectF(box.left * by.first, box.top * by.second, box.right * by.first, box.bottom * by.second)

    private fun showWidgets() {
        val by = scales() ?: return
        val items = current!!.spots.map { WidgetLayer.Item(it.slot, it.page, it.id, onScreen(it.box, by)) }
        layer.at = if (pager.moving) pager.at else pager.page.toFloat()
        layer.show(items) { item ->
            PageView(this, 0f, 4f).apply {
                val why = widgets.problem(item.id) ?: "Android could not open it."
                // Small ones have no room for buttons, but a long press shows them.
                val wide = item.box.width() > 250f && item.box.height() > 150f
                page.show(listOf(MessageBlock(
                    art!!, "Widget is off", if (wide) why else "$why Hold for more.",
                    if (wide) listOf("Remove" to { removeWidget(item) }, "Try again" to { retryWidget(item.id) }) else emptyList()
                )))
            }
        }
    }

    private fun removeWidget(item: WidgetLayer.Item) {
        widgets.delete(item.id)
        put(item.slot, Content.Empty)
    }

    private fun retryWidget(id: Int) {
        widgets.retry(id)
        rebuildWidget(id)
    }

    private fun rebuildWidget(id: Int) {
        layer.drop(id)
        showWidgets()
        widgetPage.stale()
        if (widgetPage.isOpen) widgetPage.prepare()
    }

    private val widgetHost = object : WidgetLayer.Host {
        override fun pass(event: MotionEvent) {
            onHomeTouch(event)
        }

        override fun menu(item: WidgetLayer.Item) {
            layer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val name = widgets.name(item.id)
            val choices = ArrayList<Choice>()
            if (widgets.canRetry(item.id)) choices.add(Choice("Try again", "rotate") { retryWidget(item.id) })
            if (widgets.canDress(item.id)) {
                val dressed = widgets.isDressed(item.id)
                choices.add(Choice(if (dressed) "Its own look" else "Droplet's look", "palette") {
                    widgets.dress(item.id, !dressed)
                    rebuildWidget(item.id)
                })
            }
            choices.add(Choice("Change size", "resize") {
                layer.stretch(item)
                say("Pull a dot to change the size. Tap outside when you are done.")
            })
            choices.add(Choice("Remove", "trash") { removeWidget(item) })
            popup(name, choices = choices, anchor = MenuCard.Anchor(item.box.centerX(), item.box.centerY(), 4f))
        }

        override fun lifted(item: WidgetLayer.Item, x: Float, y: Float, first: Boolean) {
            if (first) {
                dropMenu()
                widgetEdge.reset()
            }
            lifted = item
            liftedAt = x
            follow()
        }

        override fun dropped(item: WidgetLayer.Item, left: Float, top: Float) {
            lifted = null
            val theme = current?.stage?.theme
            val by = scales()
            val spot = places.at(item.slot) as? Content.Widget
            if (theme == null || by == null || spot == null) return layer.settle(item)
            val page = pager.aim
            val board = board(theme, page)
            val block = board(theme, item.page).blocks.firstOrNull { it.slot.app == item.slot } ?: return layer.settle(item)
            val own = board.slots.firstOrNull { it.app == item.slot }
            val x = left / by.first
            val y = top / by.second
            val goal = if (freely) board.settle(x, y, block.wide, block.tall, own)
            else board.nearest(x, y, block.wide, block.tall, own)?.let { Board.Goal(it, it.x, it.y) }
            val to = goal?.slot
            // A widget that already lies loose on this page keeps its name.
            val name = if (goal == null || to != null) null
            else item.slot.takeIf { own?.loose == true } ?: places.newLoose(page)
            if (goal != null && name != null) {
                val home = theme.home
                val slot = Slot(name, null, null, Theme.CLEAR, goal.x, goal.y, false, group = Home.LOOSE)
                layer.settle(WidgetLayer.Item(name, page, item.id, onScreen(board.box(slot, block.wide, block.tall), by)))
                places.put(item.slot, Content.Empty)
                places.place(name, Content.Widget(item.id, block.wide, block.tall), Spot(goal.x / home.width, goal.y / home.height, 0))
            } else if (to == null) {
                layer.settle(item)
                if (page != item.page) {
                    say("There is no room for this widget here.")
                    goTo(item.page)
                }
            } else {
                layer.settle(WidgetLayer.Item(to.app, page, item.id, onScreen(board.box(to, block.wide, block.tall), by)))
                places.put(item.slot, Content.Empty)
                places.put(to.app, Content.Widget(item.id, block.wide, block.tall))
            }
            trimPages()
            appsChanged()
        }

        override fun stretch(item: WidgetLayer.Item, to: RectF): RectF? {
            val (board, slot, wide, tall) = fit(item, to) ?: return null
            return onScreen(board.box(slot, wide, tall), scales() ?: return null)
        }

        override fun stretched(item: WidgetLayer.Item, box: RectF) {
            val (_, slot, wide, tall) = fit(item, box) ?: return
            val widget = Content.Widget(item.id, wide, tall)
            places.put(item.slot, Content.Empty)
            val home = current?.stage?.theme?.home
            if (slot.loose && home != null) places.place(slot.app, widget, Spot(slot.x / home.width, slot.y / home.height, 0))
            else places.put(slot.app, widget)
            appsChanged()
        }
    }

    private data class Fit(val board: Board, val slot: Slot, val wide: Int, val tall: Int)

    /** The places that come closest to a rectangle, if they are free. */
    private fun fit(item: WidgetLayer.Item, want: RectF): Fit? {
        val theme = current?.stage?.theme ?: return null
        val by = scales() ?: return null
        val board = board(theme, item.page)
        val own = board.slots.firstOrNull { it.app == item.slot } ?: return null
        val at = board.stretch(own, want.left / by.first, want.top / by.second, want.right / by.first, want.bottom / by.second) ?: return null
        return Fit(board, at.slot, at.wide, at.tall)
    }

    /** Turns the page when a widget is held at the side. True while one is being carried. */
    private fun carryWidget(now: Long): Boolean {
        val item = lifted ?: return false
        if (pager.moving || addingForWidget) return true
        val side = widgetEdge.check(liftedAt, surface.width / unit, now)
        val to = pager.page + side
        val theme = current?.stage?.theme ?: return true
        when {
            side == 0 || to < 0 -> {}
            to < pageCount -> goTo(to)
            pageCount < Pager.MOST && !board(theme, pager.page).holdsOnly(item.slot) -> {
                addingForWidget = true
                madePage = pageCount
                setPages(pageCount + 1)
                appsChanged {
                    addingForWidget = false
                    goTo(to)
                }
            }
        }
        return true
    }

    /** Lets you pick a widget and puts it where it fits, on this page if possible. */
    private fun addWidget() = widgets.choose { id ->
        val theme = current?.stage?.theme
        val least = widgets.least(id)
        val by = scales()
        if (theme == null || least == null || by == null) {
            widgets.delete(id)
            return@choose
        }
        val (w, h) = least
        val here = board(theme, pager.aim)
        val (wide, tall) = here.size(w / by.first, h / by.second)
        for (page in pagesFromHere()) {
            val slot = board(theme, page).room(wide, tall) ?: continue
            put(slot.app, Content.Widget(id, wide, tall))
            if (page != pager.aim) goTo(page)
            return@choose
        }
        if (pageCount >= Pager.MOST) {
            widgets.delete(id)
            say("There is no room for this widget on your pages.")
            return@choose
        }
        val page = pageCount
        setPages(page + 1)
        places.put(Home.name(page, 0), Content.Widget(id, wide, tall))
        appsChanged { goTo(page) }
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
        if (places.isChanged(slot) && !slot.startsWith(Home.PAGE)) choices.add(Choice("Use the theme's app", "undo") { put(slot, Content.Role(slot)) })
        choices.add(Choice("Remove", "trash") { remove(slot, d.icon.label) })
        dropletMenu(d.icon.label, choices, d.homeX, d.homeY, d.radius)
    }

    private fun homeMenu(x: Float, y: Float) {
        val here = pager.aim
        val choices = arrayListOf(
            Choice("Add an app", "plus") {
                drawer.open("Choose an app", false) { app ->
                    drawer.close()
                    if (!putInFreePlace(asContent(app), app.label)) say("Your home pages are full.")
                }
            },
            Choice("Add a widget", "widgets") { addWidget() }
        )
        if (pageCount < Pager.MOST) choices.add(Choice("Add a page", "pages") { addPage() })
        if (here > 0) choices.add(Choice("Remove this page", "trash") { removePage(here) })
        if (hasLoose(here)) choices.add(Choice("Line up this page", "app") { lineUp(here) })
        if (here == 0 && text.textsMoved) choices.add(Choice("Put the clock back", "clock") {
            text.resetTexts()
            frontsSoon()
        })
        choices.add(Choice("Wallpaper", "gallery") { wallpaperPage() })
        choices.add(Choice("Change theme", "palette") { themePage() })
        choices.add(Choice("Droplet settings", "settings") { settingsPage() })
        popup("", choices = choices, anchor = MenuCard.Anchor(x, y, 4f))
    }

    // ---- pages with lists ----

    private var laterSheet: Runnable? = null

    /** Counts what the sheet has shown, so a list that is still being read does not replace a newer page. */
    private var sheetPage = 0
    private var pickPage = -1

    private fun openSheet(blocks: List<Block>, fresh: Boolean = false) {
        sheetPage++
        showSheet(blocks, fresh)
    }

    private fun showSheet(blocks: List<Block>, fresh: Boolean) {
        laterSheet?.let { ui.removeCallbacks(it) }
        if (sheet.isOpen && sheet.page.busy && !fresh) {
            // Do not pull the list away from under the finger.
            laterSheet = Runnable { if (sheet.isOpen) showSheet(blocks, false) }.also { ui.postDelayed(it, 200) }
            return
        }
        sheet.page.show(blocks, fresh || !sheet.isOpen)
        sheet.open()
    }

    private fun settingsPage(fresh: Boolean = true) {
        val art = art ?: return
        val look = listOf(
            Row("Theme", glyph = "palette", value = art.theme.name) { themePage() },
            Row("Wallpaper", glyph = "gallery", value = if (wallpapers.choice == Wallpapers.OWN) "Your picture" else "") { wallpaperPage() },
            Row("Glass", "How clear it is, and how its light moves", "drop", value = CLARITIES[renderer.clarity]) { glassPage() },
            Row(
                "Icons and widgets", if (freely) "Drop them anywhere" else "They stay in rows", "app", value = if (freely) "Anywhere" else "In rows"
            ) {
                freely = !freely
                settings.edit().putBoolean("freely", freely).apply()
                settingsPage(false)
            },
            Row("Lock screen", "Your wallpaper and Droplet's own page", "lock", value = if (LockWatch.isOn(this)) "Droplet" else "Phone") { lockPage() },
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
            Row("Panel buttons", "Choose which ones you see first", "widgets") { buttonsPage() },
            Row("Home app", glyph = "home", value = if (isHome()) "Droplet" else "Another app") { askToBeHome() },
            Row("Notifications", glyph = "bell", value = if (NoteService.isAllowed(this)) "On" else "Off") { openNoteAccess() },
            Row("Brightness and rotation", glyph = "sun", value = if (controls.canWrite()) "On" else "Off") { controls.askToWrite() },
            Row(
                "Setup with a computer", "For the switches Android guards", "switch",
                value = if (SwitchHelper.ready) "Helper on" else if (controls.hasComputerPermission()) "Allowed" else "Off"
            ) { explainComputer() }
        )
        val rest = arrayListOf(
            Row("Put all icons back", glyph = "undo") { confirmReset() },
            Row("Speed test", "Takes about 40 seconds", "speed") {
                sheet.close()
                check.start(::about)
            }
        )
        if (crashes.any) rest.add(Row("Last error", "To copy for whoever fixes Droplet", "info") { lastReport() })
        openSheet(
            listOf(
                HeaderBlock(art, "Settings") { sheet.close() }, RowsBlock(art, look, 0), RowsBlock(art, allowed, 1),
                RowsBlock(art, rest, 2), LineBlock(art, VERSION), SpaceBlock(16f)
            ), fresh
        )
    }

    // ---- the lock screen ----

    /** You were sent to Android's settings to allow the lock page. */
    private var wantsLock = false

    private fun lockPage(fresh: Boolean = true) {
        val art = art ?: return
        val on = LockWatch.isOn(this)
        val own = arrayListOf(
            Row("Droplet's lock page", "Time, notifications and music on glass", "lock", value = if (on) "On" else "Off") { switchLock(!on) }
        )
        if (on) {
            val texts = LockWatch.showsTexts(this)
            own.add(Row("Message text", if (texts) "Anyone can read it" else "Only the app and how many", "messages", value = if (texts) "Shown" else "Hidden") {
                LockWatch.showTexts(this, !texts)
                lockPage(false)
            })
            own.add(Row("Look at it now", "Swipe up to come back", "play") { startSafely(LockWatch.preview(this)) })
            own.add(Row("It does not appear?", "Your phone may have two more switches for it", "info") { explainLock() })
        }
        val picture = listOf(
            Row("Put this wallpaper there", "On the phone's own lock screen", "gallery") { wallpaperToLock() }
        )
        openSheet(
            listOf(
                HeaderBlock(art, "Lock screen") { sheet.close() }, RowsBlock(art, own, 0), RowsBlock(art, picture, 1), SpaceBlock(16f)
            ), fresh
        )
    }

    private fun switchLock(on: Boolean) {
        if (!on) {
            LockWatch.turn(this, false)
            lockPage(false)
            return
        }
        if (!LockWatch.mayOpen(this)) {
            popup(
                "One permission first",
                "The page has to open while another app is in front, and Android calls that \"Display over other apps\". " +
                    "Allow it for Droplet, then come back.",
                buttons = listOf(Choice("Open the page") {
                    wantsLock = true
                    startSafely(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }, Choice("Cancel"))
            )
            return
        }
        keepForLock { worked ->
            if (!worked) {
                say("The phone could not save the wallpaper for it.")
                return@keepForLock
            }
            LockWatch.turn(this, true)
            if (sheet.isOpen) lockPage(false)
            explainLock()
        }
    }

    private fun explainLock() = popup(
        "Droplet's lock page",
        "Turn the screen off and on to see it. It lies over the phone's own lock screen, so your PIN and fingerprint stay as they are.\n" +
            "If the usual lock screen still shows, open App info, then Permissions, and allow \"Display on lock screen\" and " +
            "\"Background pop-ups\". Vivo and Realme phones have such switches.",
        buttons = listOf(Choice("App info") { startSafely(ownDetails()) }, Choice("Done"))
    )

    /** Saves the wallpaper as it is on screen, for the lock page. */
    private fun keepForLock(then: (Boolean) -> Unit = {}) {
        renderer.copyWallpaper { picture ->
            work {
                val worked = try {
                    LockWatch.keep(this, picture)
                    true
                } catch (e: IOException) {
                    false
                }
                ui.post { then(worked) }
            }
        }
        wake()
    }

    private fun wallpaperToLock() {
        renderer.copyWallpaper { picture ->
            work {
                val worked = try {
                    WallpaperManager.getInstance(this).setBitmap(picture, null, true, WallpaperManager.FLAG_LOCK) != 0
                } catch (e: Exception) {
                    // Some phones keep their lock screen for their own themes.
                    false
                }
                ui.post { say(if (worked) "It is on your lock screen now." else "This phone does not let apps change its lock screen.") }
            }
        }
        wake()
    }

    /** Lets you pick the buttons of the first two rows, in the order you tap them. */
    private fun buttonsPage(fresh: Boolean = true) {
        val art = art ?: return
        val spec = art.theme.panel
        val most = DeckBlock.FIRST
        val order = buttonOrder(spec).filter { it in controls.available }
        val first = settings.getString("buttons", null)?.split(',')?.filter { it in order } ?: order.take(most)
        fun save(list: List<String>) {
            settings.edit().putString("buttons", list.joinToString(",")).apply()
            buttonsPage(false)
        }
        val rows = (first + (order - first.toSet())).map { id ->
            val at = first.indexOf(id)
            Row(Controls.NAMES[id] ?: id, glyph = id, value = if (at >= 0) "${at + 1}" else "", checked = at >= 0) {
                when {
                    at >= 0 -> save(first - id)
                    first.size < most -> save(first + id)
                    else -> say("The tiles are full. Tap one with a number to take it out.")
                }
            }
        }
        val blocks = arrayListOf(
            HeaderBlock(art, "Panel buttons") { sheet.close() },
            RowsBlock(art, rows, 0)
        )
        if (settings.contains("buttons")) blocks.add(ButtonsBlock(art, listOf("Use the theme's order" to {
            settings.edit().remove("buttons").apply()
            buttonsPage(false)
        })))
        blocks.add(SpaceBlock(16f))
        openSheet(blocks, fresh)
    }

    private fun glassPage(fresh: Boolean = true) {
        val art = art ?: return
        val look = (0..2).map { c ->
            Row(CLARITIES[c], CLARITY_NOTES[c], checked = renderer.clarity == c) {
                renderer.clarity = c
                settings.edit().putInt("clarity", c).apply()
                wake()
                glassPage(false)
            }
        }
        // Best first, stored as 2, 1, 0.
        val detail = listOf(2, 1, 0).map { q ->
            Row(QUALITIES[q], QUALITY_NOTES[q], checked = renderer.quality == q) {
                renderer.quality = q
                settings.edit().putInt("quality", q).apply()
                setPageGlass()
                if (LockWatch.isOn(this)) LockLook.prepare(this, true)
                wake()
                glassPage(false)
            }
        }
        val blocks = arrayListOf(HeaderBlock(art, "Glass") { sheet.close() }, RowsBlock(art, look, 0))
        if (tilt.works) blocks.add(RowsBlock(art, listOf(
            Row("Light follows the phone", "Tilt it, and the edges shine on another side", "rotate", value = if (followsPhone) "On" else "Off") {
                followsPhone = !followsPhone
                settings.edit().putBoolean("followsPhone", followsPhone).apply()
                if (followsPhone) tilt.start() else tilt.stop()
                glassPage(false)
            }
        ), 1))
        blocks.add(RowsBlock(art, detail, 2))
        blocks.add(SpaceBlock(16f))
        openSheet(blocks, fresh)
    }

    private fun confirmReset() = popup(
        "Put all icons back?", "Your first page goes back to the way the theme has it. Your other pages stay as they are.",
        buttons = listOf(Choice("Put back") {
            for (slot in current?.stage?.theme?.home?.slots.orEmpty()) {
                (places.at(slot.app) as? Content.Widget)?.let { widgets.delete(it.id) }
                places.put(slot.app, Content.Role(slot.app))
            }
            for ((name, _) in places.loose(0)) {
                (places.at(name) as? Content.Widget)?.let { widgets.delete(it.id) }
                places.place(name, Content.Empty, Spot(0f, 0f, 0))
            }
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
        buttons = listOf(Choice("Copy results") { copy("Results", results) }, Choice("Close"))
    )

    private fun copy(what: String, words: String) {
        val board = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        board.setPrimaryClip(ClipData.newPlainText(what, words))
        say("$what copied")
    }

    // ---- when something went wrong ----

    /** Widgets that were turned off at this start, because they stopped Droplet. */
    private var turnedOff: Set<Int> = emptySet()

    private fun explainCrash() {
        val off = when (turnedOff.size) {
            0 -> ""
            1 -> "A widget caused it, so that widget is turned off now. "
            else -> "New widgets caused it, so they are turned off now. "
        }
        work {
            val report = crashes.report()
            ui.post {
                popup(
                    "Droplet stopped and restarted",
                    off + if (report == null) "Your phone did not say why."
                    else "The report says why. Copy it and send it to whoever fixes Droplet. Nothing is sent by itself.",
                    buttons = if (report == null) listOf(Choice("Close"))
                    else listOf(Choice("Copy report") { copy("Report", report) }, Choice("Close"))
                )
            }
        }
    }

    private fun lastReport() = work {
        val report = crashes.report() ?: return@work
        ui.post {
            popup(
                "Last error", report.lines().take(7).joinToString("\n") { it.trim().take(90) },
                buttons = listOf(Choice("Copy report") { copy("Report", report) }, Choice("Close"))
            )
        }
    }

    private fun welcome() {
        if (settings.getBoolean("welcomed", false)) return
        settings.edit().putBoolean("welcomed", true).apply()
        if (isHome()) return
        popup(
            "Welcome to Droplet",
            "Swipe up for all apps, down for notifications, left for your next page, and right for widgets.\n" +
                "Hold an icon for its menu, or hold and drag it. Hold an empty spot to add things.\n" +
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
                frontsSoon()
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
            own.battery(percent, charging)
            text.battery = if (charging) "Charging, $percent%" else "Battery $percent%"
            frontsSoon()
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
        rates = display.supportedModes.map { it.refreshRate }.distinct()
    }

    @Suppress("DEPRECATION")
    private fun readRefreshRate() {
        renderer.refreshHz = windowManager.defaultDisplay.refreshRate
    }

    private fun about() = String.format(
        Locale.US, "%s\n%d x %d at %.0f Hz, $VERSION\nPages: %s", gpu, surface.width, surface.height, renderer.refreshHz,
        if (Where.glass != null) "live glass" else if (renderer.quality == 0) "flat, as set" else "flat. $pageProblem"
    ) + "\nList: ${renderer.rowReport()}\nNetwork: ${signal.report()}" + LockWatch.times.report().let { if (it.isEmpty()) "" else "\n$it" }

    /** Why the pages have no live glass, for the speed test's report. */
    private var pageProblem = "It needs Android 13"

    // ---- drawing ----

    /** Draw only while something moves, so a still home screen costs no battery. */
    private fun wake() {
        if (drawer.leads) return drawer.nudge()
        if (surface.renderMode != GLSurfaceView.RENDERMODE_CONTINUOUSLY) {
            surface.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        surface.requestRender()
    }

    override fun onGpu(name: String) {
        gpu = name
        ui.post { frontsSoon() }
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
            val scene = scene()
            val still = scene == null || synchronized(scene) { !scene.active }
            if (still && !renderer.waiting && !renderer.light.waiting && !renderer.busy && !pager.moving && !check.running) {
                surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
        }
    }

    private fun work(job: () -> Unit) {
        try {
            worker.execute {
                try {
                    job()
                } catch (e: Exception) {
                    // A home screen must never close by itself, so show the problem and carry on.
                    crashes.note("Background work", e)
                    ui.post { tell(e.message ?: e.toString()) }
                } catch (e: Throwable) {
                    // This is a mistake in Droplet itself, so the report matters more than the words.
                    crashes.note("Background work", e)
                    ui.post { tell("Something went wrong. Droplet settings has the report, under Last error.") }
                }
            }
        } catch (e: RejectedExecutionException) {
            // The home screen is closing.
        }
    }

    companion object {
        private const val VERSION = "Droplet 0.12.0"
        private const val COLUMNS = 4

        /** Tells the answer with a picture from the answers for widgets. */
        private const val PICTURE = 73
        /** The theme of a fresh start. */
        const val FIRST = "monsoon"
        private const val FIRST_NAME = "Monsoon"
        private val CLARITIES = arrayOf("Clear", "Theme", "Frosted")
        private val CLARITY_NOTES = arrayOf("More of the wallpaper shows", "The way the theme has it", "Softer, and easier to read on")
        private val QUALITIES = arrayOf("Flat", "Lite", "Full")
        private val QUALITY_NOTES = arrayOf("No bending, for slow phones", "It bends what is behind it", "With rainbow edges as well")
    }
}

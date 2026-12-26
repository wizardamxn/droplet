package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.DateFormat
import android.view.View
import android.view.WindowInsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Droplet's own page over Android's lock screen. It shows the time, your notifications and your music, and leaves
 * unlocking to Android: a swipe up asks it to check your fingerprint or PIN, and only then does anything open.
 */
class LockActivity : Activity() {

    /** What the page is drawn with. */
    private class Look(val art: GlassArt, val wall: Bitmap, val soft: Bitmap, val sharp: Bitmap, val apps: Apps)

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var page: LockPage
    private lateinit var controls: Controls
    private lateinit var music: MusicWatch
    private lateinit var tilt: TiltWatch
    private var glass: LiveGlass? = null
    private var look: Look? = null
    private var clock: ClockBlock? = null
    private var foot: LockFootBlock? = null
    private var battery = ""
    private val expanded = HashSet<String>()
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }

    private val news = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) readBattery(intent)
            fill()
        }
    }

    /** The phone was seen locked since the screen went dark. That can take a few seconds, if you set it so. */
    private var wasLocked = false

    /** Android has let you in, for example with a fingerprint while the screen was still dark. */
    private val present = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A phone without any lock says this each time it wakes up, and then the page should stay until you swipe.
            if (wasLocked || keyguard?.isKeyguardSecure == true) leave()
        }
    }

    @SuppressLint("SourceLockedOrientationActivity")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LockWatch.begins(this)
        setShowWhenLocked(true)
        registerReceiver(present, IntentFilter(Intent.ACTION_USER_PRESENT))
        behindBars()
        page = LockPage(this) { unlock() }
        page.onSeen = { LockWatch.works(this) }
        setContentView(page)
        page.setOnApplyWindowInsetsListener { _, insets ->
            fit(insets)
            insets
        }
        controls = Controls(this, ui, { foot?.update(controls.isOn("torch")); page.footChanged() }, {})
        music = MusicWatch(this) { fill() }
        tilt = TiltWatch(this, ui) { x, y ->
            glass?.light?.tilt(x, y)
            page.relight()
        }
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        val quality = settings.getInt("quality", 2)
        if (Build.VERSION.SDK_INT >= 33 && quality > 0) glass = try {
            LiveGlass(assets.open("engine/pane.agsl").bufferedReader().use { it.readText() }).also {
                it.density = resources.displayMetrics.density
                it.full = quality == 2
            }
        } catch (e: RuntimeException) {
            // Then it is the flat glass of older phones.
            null
        }
        worker.execute {
            val made = try { make(settings.getString("theme", null)) } catch (e: Exception) { null }
            ui.post {
                if (isDestroyed) return@post
                if (made == null) {
                    leave()
                } else {
                    show(made)
                }
            }
        }
    }

    private fun make(id: String?): Look? {
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        val wall = LockWatch.wallpaper(this) ?: return null
        val themes = ThemeStore(this)
        val theme = Wallpapers(this, settings, themes).dress(themes.read(themes.files(id ?: HomeActivity.FIRST)), null)
        val fonts = Fonts(this, theme)
        val wide = 135
        val soft = Bitmap.createScaledBitmap(
            Bitmap.createScaledBitmap(wall, wide * 4, wide * 4 * wall.height / wall.width, true),
            wide, wide * wall.height / wall.width, true
        )
        val pixels = IntArray(soft.width * soft.height)
        soft.getPixels(pixels, 0, soft.width, 0, 0, soft.width, soft.height)
        repeat(3) { Blur.soften(pixels, soft.width, soft.height, 4) }
        val blurred = Bitmap.createBitmap(soft.width, soft.height, Bitmap.Config.ARGB_8888)
        blurred.setPixels(pixels, 0, soft.width, 0, 0, soft.width, soft.height)
        val less = if (theme.glass.blur > 1.5f) 4 else 2
        val sharp = Bitmap.createScaledBitmap(wall, wall.width / less, wall.height / less, true)
        val apps = Apps.last ?: Apps(applicationContext)
        if (apps.all.isEmpty()) apps.load()
        return Look(GlassArt(theme, resources.displayMetrics.density) { fonts.weight(it) }, wall, blurred, sharp, apps)
    }

    private fun show(made: Look) {
        look = made
        glass?.wallpaper(made.soft, made.sharp)
        clock = ClockBlock(made.art)
        val secure = keyguard?.isKeyguardSecure == true
        val below = LockFootBlock(made.art, "torch" in controls.available, if (secure) "Swipe up to unlock" else "Swipe up to open") { id ->
            if (id == "torch") controls.press("torch") else openCamera()
        }
        foot = below
        below.update(controls.isOn("torch"))
        page.style(made.art, made.wall, made.soft, below)
        fill()
        greet()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The screen went dark again while this page was still there.
        expanded.clear()
        wasLocked = keyguard?.isKeyguardLocked == true
        page.settle(quickly = true)
        fill(fromTop = true)
    }

    override fun onStart() {
        super.onStart()
        Where.glass = glass
        glass?.moves = TiltWatch.movesAllowed(this)
        registerReceiver(news, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        NoteService.watch(this) { fill() }
        NoteService.wake(this)
        controls.start()
        music.start()
        page.settle(quickly = true)
        fill()
    }

    override fun onResume() {
        super.onResume()
        if (keyguard?.isKeyguardLocked == true) {
            wasLocked = true
        } else if (wasLocked) {
            // It was unlocked while this page was out of sight.
            leave()
            return
        }
        behindBars()
        tilt.start()
        if (look != null) greet()
    }

    override fun onPause() {
        tilt.stop()
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(news)
        NoteService.stopWatching(this)
        controls.stop()
        music.stop()
        // The launcher may have its own glass there by now.
        if (Where.glass === glass) Where.glass = null
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(present)
        ui.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // A locked phone has nothing to go back to.
        if (keyguard?.isKeyguardLocked != true) leave()
    }

    private fun greet() {
        glass?.arrive()
        page.relight()
    }

    // ---- what is on it ----

    private fun fill(fromTop: Boolean = false) {
        val look = look ?: return
        val clock = clock ?: return
        val art = look.art
        val now = Date()
        val pattern = if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm"
        clock.update(
            SimpleDateFormat(pattern, Locale.getDefault()).format(now),
            SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now), battery
        )
        if (!fromTop && page.page.busy) {
            // Do not pull a card away from under the finger.
            ui.removeCallbacks(later)
            ui.postDelayed(later, 250)
            return
        }
        val blocks = ArrayList<Block>()
        blocks.add(clock)
        if (NoteService.isAllowed(this)) {
            music.song()?.let { song ->
                blocks.add(MusicBlock(art, song) { if (it == "open") openApp(song.packageName) else music.press(it) })
            }
            addNotes(look, blocks)
        }
        blocks.add(SpaceBlock(8f))
        page.page.show(blocks, fromTop)
    }

    private val later = Runnable { fill() }

    private fun addNotes(look: Look, blocks: ArrayList<Block>) {
        val texts = LockWatch.showsTexts(this)
        val now = System.currentTimeMillis()
        // An app can mark something as not for the lock screen, and running things such as a hotspot are no news.
        val seen = NoteService.notes.filter { it.isClearable && it.notification.visibility != Notification.VISIBILITY_SECRET }
        for ((i, group) in seen.groupBy { it.packageName }.values.withIndex()) {
            val name = group[0].packageName
            val app = look.apps.ofPackage(name)
            val all = group.map { NoteService.describe(it, app, app?.label ?: appName(name), look.apps) }
                .filter { it.title.isNotEmpty() || it.text.isNotEmpty() }
            if (all.isEmpty()) continue
            val open = texts || group.all { it.notification.visibility == Notification.VISIBILITY_PUBLIC }
            blocks.add(NotesBlock(art = look.art, notes = if (open) all else listOf(covered(all)), kind = i, now = now, expanded = name in expanded, host = host) {
                if (!expanded.remove(name)) expanded.add(name)
                fill()
            })
        }
    }

    /** Only which app it is and how many there are. */
    private fun covered(all: List<Note>): Note {
        val first = all[0]
        val words = if (all.size == 1) "1 notification" else "${all.size} notifications"
        return Note(first.key, first.packageName, first.app, first.app, words, first.time, first.icon, all.any { it.canDismiss }, emptyList())
    }

    private val host = object : NoteHost {
        override fun open(note: Note) = unlock {
            if (!NoteService.open(this@LockActivity, note.key)) launch(note.packageName)
        }

        override fun dismiss(notes: List<Note>) {
            // A covered card stands for all of its app's notifications.
            val packages = notes.map { it.packageName }.toSet()
            NoteService.dismiss(NoteService.notes.filter { it.packageName in packages && it.isClearable }.map { it.key })
        }

        override fun act(note: Note, action: NoteAction) = unlock {
            // Writing an answer needs the app itself.
            val done = !action.asksForText && NoteService.act(this@LockActivity, note.key, action.index)
            if (!done && !NoteService.open(this@LockActivity, note.key)) launch(note.packageName)
        }
    }

    private fun appName(packageName: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        packageName.substringAfterLast('.')
    }

    private fun readBattery(now: Intent) {
        val level = now.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = now.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val share = level * 100 / scale
        val plugged = now.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val full = now.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_FULL
        battery = when {
            plugged && full -> "Charged"
            plugged -> "Charging, $share%"
            share <= 20 -> "Battery $share%"
            else -> ""
        }
    }

    // ---- leaving ----

    private fun openApp(packageName: String) = unlock { launch(packageName) }

    private fun launch(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        try {
            startActivity(intent)
        } catch (e: RuntimeException) {
            // It was removed a moment ago.
        }
    }

    /** The phone's camera has a form that opens without unlocking and shows none of your older pictures. */
    private fun openCamera() {
        val locked = keyguard?.isKeyguardLocked == true
        try {
            startActivity(Intent(if (locked) MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            if (!locked) leave()
        } catch (e: RuntimeException) {
            // This phone has no such form, so unlock first.
            unlock {
                try {
                    startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                } catch (e: RuntimeException) {
                    // There is no camera app either.
                }
            }
        }
    }

    /** Asks Android to check that it is you. [then] runs only after it said yes. */
    private fun unlock(then: () -> Unit = {}) {
        val guard = keyguard
        if (guard == null || !guard.isKeyguardLocked) {
            then()
            leave()
            return
        }
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                then()
                leave()
            }

            override fun onDismissCancelled() = page.settle()
            override fun onDismissError() = page.settle()
        })
    }

    private fun leave() {
        if (isFinishing) return
        LockWatch.works(this)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    // ---- the window ----

    @Suppress("DEPRECATION")
    private fun behindBars() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // Without the navigation bar, a swipe from the bottom edge reaches this page before it means "home".
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }

    private fun fit(insets: WindowInsets) {
        @Suppress("DEPRECATION")
        val top = maxOf(insets.systemWindowInsetTop, insets.displayCutout?.safeInsetTop ?: 0)
        page.setPadding(0, top, 0, (8 * resources.displayMetrics.density).toInt())
    }
}

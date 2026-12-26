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
import android.graphics.Color
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.text.format.DateFormat
import android.view.View
import android.view.WindowInsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Droplet's own page over Android's lock screen. It shows the time, your notifications and your music, and leaves
 * unlocking to Android: a swipe up asks it to check your fingerprint or PIN, and only then does anything open.
 */
class LockActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var page: LockPage
    private lateinit var controls: Controls
    private lateinit var music: MusicWatch
    private lateinit var tilt: TiltWatch
    private var look: LockLook? = null
    private var clock: ClockBlock? = null
    private var foot: LockFootBlock? = null
    private var battery = ""
    private val expanded = HashSet<String>()
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val state = LockState()

    private val news = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                state.present()
                return check()
            }
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) readBattery(intent)
            fill()
        }
    }

    // ---- start and stop ----

    @SuppressLint("SourceLockedOrientationActivity")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state.trying = LockWatch.isPreview(intent)
        if (answer() == LockState.Answer.LEAVE) {
            // Android took so long to open this page that you are in already.
            finish()
            return
        }
        LockWatch.begins(this)
        setShowWhenLocked(true)
        behindBars()
        page = LockPage(this) { unlock() }
        page.onSeen = { LockWatch.works(this) }
        page.onDrawn = { if (LockWatch.times.waiting && !state.trying && isLit()) LockWatch.times.seen() }
        setContentView(page)
        page.setOnApplyWindowInsetsListener { _, insets ->
            fit(insets)
            insets
        }
        controls = Controls(this, ui, { foot?.update(controls.isOn("torch")); page.footChanged() }, {})
        music = MusicWatch(this) { fill() }
        tilt = TiltWatch(this, ui) { x, y ->
            look?.glass?.light?.tilt(x, y)
            page.relight()
        }
        made = true
        current = this
        // All of this goes on while the screen is dark, so the page shows the latest from the first moment on.
        registerReceiver(news, IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        })
        NoteService.watch(this) { fill() }
        NoteService.wake(this)
        music.start()
        val ready = LockLook.ready
        if (ready != null) show(ready) else LockLook.prepare(this) { late ->
            ui.post {
                if (isDestroyed || isFinishing) return@post
                if (late == null) leave() else show(late)
            }
        }
    }

    /** False if this page closed again before it had anything on it. */
    private var made = false

    private fun show(ready: LockLook) {
        look = ready
        clock = ClockBlock(ready.art)
        val secure = keyguard?.isKeyguardSecure == true
        val below = LockFootBlock(ready.art, "torch" in controls.available, if (secure) "Swipe up to unlock" else "Swipe up to open") { id ->
            if (id == "torch") controls.press("torch") else openCamera()
        }
        foot = below
        below.update(controls.isOn("torch"))
        page.style(ready.art, ready.wall, ready.soft, below)
        if (visible) useGlass()
        fill()
        LockWatch.times.made()
        // A moment for Android to lay everything out.
        ui.postDelayed({ LockWatch.rest() }, 400)
    }

    private fun useGlass() {
        Where.glass = look?.glass
        look?.glass?.moves = TiltWatch.movesAllowed(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (LockWatch.isCall(intent)) return
        setIntent(intent)
        state.trying = LockWatch.isPreview(intent)
        if (!made || state.trying) return
        // The screen went dark again while this page was still there.
        state.restart()
        expanded.clear()
        page.settle(quickly = true)
        LockLook.ready?.takeIf { it !== look }?.let { show(it) }
        fill(fromTop = true)
        LockWatch.times.made()
        ui.postDelayed({ LockWatch.rest() }, 400)
    }

    private var visible = false

    override fun onStart() {
        super.onStart()
        if (!made) return
        visible = true
        LockWatch.times.opened()
        useGlass()
        page.settle(quickly = true)
        // Only the time, because everything else is up to date, and the first picture should not have to wait.
        clock?.let { setTime(it) }
        page.page.arrange()
        page.relight()
        ui.post(watch)
        ui.postDelayed(rest, 200)
    }

    /** What can wait until the page is on screen. */
    private val rest = Runnable {
        controls.start()
        listening = true
        foot?.update(controls.isOn("torch"))
        if (resumed) tilt.start()
    }

    private var listening = false
    private var resumed = false

    override fun onResume() {
        super.onResume()
        if (!made) return
        resumed = true
        check()
        if (isFinishing) return
        behindBars()
        if (listening) tilt.start()
        look?.glass?.arrive()
        page.relight()
    }

    override fun onPause() {
        resumed = false
        if (made) tilt.stop()
        super.onPause()
    }

    override fun onStop() {
        if (made) {
            visible = false
            ui.removeCallbacks(watch)
            ui.removeCallbacks(rest)
            if (listening) controls.stop()
            listening = false
            // The launcher may have its own glass there by now.
            if (Where.glass === look?.glass) Where.glass = null
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (current === this) current = null
        if (made) {
            unregisterReceiver(news)
            NoteService.stopWatching(this)
            music.stop()
        }
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---- is it still needed? ----

    private fun isLit() = power?.isInteractive != false

    private fun answer(): LockState.Answer {
        val guard = keyguard ?: return LockState.Answer.STAY
        return state.ask(isLit(), guard.isKeyguardSecure, guard.isKeyguardLocked, guard.isDeviceLocked)
    }

    /** It is on screen, as far as Android tells. */
    val isSeen: Boolean get() = visible && resumed

    fun check() {
        if (isFinishing || !made) return
        when (answer()) {
            LockState.Answer.STAY -> {}
            LockState.Answer.LEAVE -> goOn()
            // What you tapped before still opens after that.
            LockState.Answer.ASK -> unlock(next ?: {})
        }
    }

    /** Not every phone tells an app at once that a finger has unlocked it, so this looks again and again while it is seen. */
    private val watch = object : Runnable {
        override fun run() {
            check()
            if (visible && !isFinishing) ui.postDelayed(this, 100)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // A locked phone has nothing to go back to.
        if (keyguard?.isKeyguardLocked != true) leave()
    }

    // ---- what is on it ----

    private fun fill(fromTop: Boolean = false) {
        val look = look ?: return
        val clock = clock ?: return
        val art = look.art
        setTime(clock)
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

    private fun setTime(clock: ClockBlock) {
        val now = Date()
        val pattern = if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm"
        clock.update(
            SimpleDateFormat(pattern, Locale.getDefault()).format(now),
            SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now), battery
        )
    }

    private val later = Runnable { fill() }

    private fun addNotes(look: LockLook, blocks: ArrayList<Block>) {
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

    /** What you tapped, for as soon as the phone is open. */
    private var next: (() -> Unit)? = null

    /** Asks Android to check that it is you. [then] runs only after it said yes. */
    private fun unlock(then: () -> Unit = {}) {
        next = then
        val guard = keyguard
        if (guard == null || !guard.isKeyguardLocked) return goOn()
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = goOn()
            override fun onDismissCancelled() = stay()
            override fun onDismissError() = stay()
        })
    }

    /** The phone is open. */
    private fun goOn() {
        val then = next
        next = null
        then?.invoke()
        leave()
    }

    private fun stay() {
        next = null
        page.settle()
    }

    private fun leave() {
        if (isFinishing) return
        LockWatch.works(this)
        LockWatch.times.stop()
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, if (isLit()) android.R.anim.fade_out else 0)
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

    companion object {
        /** The page, from the moment it is made until it is gone. */
        var current: LockActivity? = null
            private set
    }
}

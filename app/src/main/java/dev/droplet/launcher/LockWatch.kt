package dev.droplet.launcher

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.io.IOException

/**
 * Opens Droplet's lock page each time the screen goes dark, if you turned it on. The page lies over Android's own lock
 * screen, which stays in charge: only your fingerprint or PIN gets past it.
 */
object LockWatch {
    private const val ON = "lockPage"
    private const val TEXTS = "lockTexts"
    private const val TRIES = "lockTries"
    private const val FAILED = "lockFailed"

    private var listening = false

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return screenOff(context)
            times.lit()
            call(context, 0)
        }
    }

    /** How quick the page was lately, for the speed test's report. */
    val times = LockTimes { SystemClock.elapsedRealtime() }

    private fun settings(context: Context): SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun isOn(context: Context) = settings(context).getBoolean(ON, false)

    fun turn(context: Context, on: Boolean) {
        settings(context).edit().putBoolean(ON, on).putInt(TRIES, 0).putBoolean(FAILED, false).apply()
        if (on) LockLook.prepare(context, true) else LockLook.forget()
    }

    /** Whether the lock page shows what a notification says. Until you choose, the phone's own setting counts. */
    fun showsTexts(context: Context): Boolean {
        val own = settings(context)
        if (own.contains(TEXTS)) return own.getBoolean(TEXTS, false)
        return try {
            Settings.Secure.getInt(context.contentResolver, "lock_screen_allow_private_notifications", 0) == 1
        } catch (e: RuntimeException) {
            // Not every phone lets an app read that. Then nothing is shown that you did not ask for.
            false
        }
    }

    fun showTexts(context: Context, on: Boolean) = settings(context).edit().putBoolean(TEXTS, on).apply()

    /** Android lets an app open something while another one is in front only with this permission. */
    fun mayOpen(context: Context) = Settings.canDrawOverlays(context)

    /** Listens for as long as Droplet runs. It may be called more than once. */
    fun start(context: Context) {
        if (isOn(context)) LockLook.prepare(context)
        if (listening) return
        listening = true
        val news = IntentFilter(Intent.ACTION_SCREEN_OFF)
        news.addAction(Intent.ACTION_SCREEN_ON)
        // Android tells one app after the other. This is the highest place that an app can ask for.
        news.priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
        context.applicationContext.registerReceiver(screen, news)
    }

    /**
     * The page is ready, but some phones show it only seconds after the screen went on. Asking for it again brings it to
     * the front at once. [turn] counts how often that was done.
     */
    private fun call(context: Context, turn: Int) {
        if (!isOn(context)) return
        val page = LockActivity.current ?: return
        page.check()
        if (page.isFinishing || page.isSeen || turn == CALLS.size) return
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            times.called()
            try {
                context.startActivity(intent(context).putExtra(CALL, true))
            } catch (e: RuntimeException) {
                return
            }
        }
        Handler(Looper.getMainLooper()).postDelayed({ call(context, turn + 1) }, CALLS[turn])
    }

    /** Milliseconds until it is asked again. */
    private val CALLS = longArrayOf(200, 400, 800)
    private const val CALL = "call"

    /** The page is there already and only has to come to the front. */
    fun isCall(intent: Intent?) = intent?.getBooleanExtra(CALL, false) == true

    private var awake: PowerManager.WakeLock? = null

    /** Without this the phone falls asleep right after the screen, and the page is only half made when you come back. */
    private fun stayAwake(context: Context) {
        try {
            val lock = awake ?: context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "droplet:lockpage").also {
                    it.setReferenceCounted(false)
                    awake = it
                }
            lock.acquire(3000)
        } catch (e: RuntimeException) {
            // Then it takes a little longer.
        }
    }

    /** The page is ready, so the phone may sleep. */
    fun rest() {
        try {
            awake?.release()
        } catch (e: RuntimeException) {
            // Its time was up a moment ago.
        }
    }

    private fun screenOff(context: Context) {
        if (!isOn(context) || !picture(context).exists()) return
        // The screen also goes dark at your ear, and nothing may lie over a call.
        if (context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return
        if (settings(context).getInt(TRIES, 0) >= 3) {
            // Three times in a row it never got to its first picture, so do not try that again.
            settings(context).edit().putBoolean(ON, false).putInt(TRIES, 0).putBoolean(FAILED, true).apply()
            return
        }
        stayAwake(context)
        times.dark()
        try {
            context.startActivity(intent(context))
        } catch (e: RuntimeException) {
            // The phone said no. Its own lock screen is there anyway.
        }
    }

    fun intent(context: Context): Intent = Intent(context, LockActivity::class.java).addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
    )

    private const val LOOK = "look"

    /** For looking at the page while the phone is open. */
    fun preview(context: Context): Intent = intent(context).putExtra(LOOK, true)

    fun isPreview(intent: Intent?) = intent?.getBooleanExtra(LOOK, false) == true

    /** Written to disk at once, because the next moment may be the last one. */
    fun begins(context: Context) {
        val s = settings(context)
        s.edit().putInt(TRIES, s.getInt(TRIES, 0) + 1).commit()
    }

    fun works(context: Context) = settings(context).edit().putInt(TRIES, 0).apply()

    /** True once after the page was turned off because it did not start. */
    fun failed(context: Context): Boolean {
        val s = settings(context)
        if (!s.getBoolean(FAILED, false)) return false
        s.edit().putBoolean(FAILED, false).apply()
        return true
    }

    // ---- its picture ----

    /** The wallpaper as the home screen shows it, because the lock page has no graphics engine of its own. */
    private fun picture(context: Context) = File(context.filesDir, "lock.jpg")

    /** Slow, so not for the main thread. */
    fun keep(context: Context, wallpaper: Bitmap) {
        val fresh = File(context.filesDir, "lock.new")
        fresh.outputStream().use { wallpaper.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        if (!fresh.renameTo(picture(context))) throw IOException("The phone could not save the picture")
        if (isOn(context)) LockLook.prepare(context, true)
    }

    fun hasPicture(context: Context) = picture(context).exists()
    fun wallpaper(context: Context): Bitmap? = BitmapFactory.decodeFile(picture(context).path)
}

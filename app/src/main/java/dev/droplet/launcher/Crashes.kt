package dev.droplet.launcher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Remembers why Droplet stopped, so that it can be fixed. Everything stays on the phone until you copy it. */
class Crashes(private val context: Context, private val version: String) {

    private val store = context.getSharedPreferences("crashes", Context.MODE_PRIVATE)

    val suspects = Suspects(object : Suspects.Store {
        override fun get(name: String) = store.getString(name, "").orEmpty()
        override fun put(name: String, value: String) {
            store.edit().putString(name, value).commit()
        }
    })

    /** True if the last run ended with an error. */
    val stopped: Boolean

    private var ended = ""

    init {
        // The app itself wrote this down, or Android did.
        val own = store.getBoolean("unread", false)
        val told = if (Build.VERSION.SDK_INT >= 30) askAndroid() else false
        stopped = own || told
        if (own) store.edit().putBoolean("unread", false).commit() else if (told) store.edit().remove("report").commit()
        if (store.getString("version", "") != version) {
            // Errors of an older version are of no use any more, except the one that just happened.
            if (!stopped) store.edit().remove("report").commit()
            store.edit().putString("version", version).commit()
        }
        watch()
    }

    private fun askAndroid(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            val seen = store.getLong("seen", 0L)
            val last = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return false
            store.edit().putLong("seen", last.timestamp).apply()
            val kind = when (last.reason) {
                ApplicationExitInfo.REASON_CRASH -> "an error in the app"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "an error in the graphics or system code"
                ApplicationExitInfo.REASON_ANR -> "it did not answer for too long"
                else -> return false
            }
            if (last.timestamp <= seen) return false
            ended = "${time(last.timestamp)}, $kind. ${last.description.orEmpty()}"
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    private fun watch() {
        if (watching) return
        watching = true
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                store.edit().putString("report", describe("Stopped in ${thread.name}", e)).putBoolean("unread", true).commit()
            } catch (again: Throwable) {
                // Nothing more can be done here.
            }
            before?.uncaughtException(thread, e)
        }
    }

    /** An error that did not stop Droplet, such as one in a widget. */
    fun note(what: String, e: Throwable) = store.edit().putString("report", describe(what, e)).apply()

    private fun describe(what: String, e: Throwable): String {
        val lines = e.stackTraceToString().lines()
        // The first lines say what happened, and the causes come after them.
        val causes = lines.withIndex().filter { it.index > 28 && it.value.startsWith("Caused by") }
            .flatMap { lines.subList(it.index, minOf(it.index + 9, lines.size)) }
        return "$what, $version, ${time(System.currentTimeMillis())}\n" + (lines.take(28) + causes).joinToString("\n")
    }

    /** What there is to say about the last error, or null if there was none. Slow, so not for the main thread. */
    fun report(): String? {
        val text = store.getString("report", null) ?: fromLog() ?: ended.ifEmpty { return null }
        return "Now running $version on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
            (if (ended.isEmpty() || text == ended) "" else "$ended\n") + text
    }

    /** Android lets every app read its own lines in the phone's list of errors, including those of an older version. */
    private fun fromLog(): String? = try {
        val job = ProcessBuilder("logcat", "-d", "-b", "crash", "-v", "time", "-t", "400").redirectErrorStream(true).start()
        val lines = job.inputStream.bufferedReader().use { it.readLines() }
        job.waitFor(2, TimeUnit.SECONDS)
        val from = lines.indexOfLast { "FATAL EXCEPTION" in it || "Fatal signal" in it }
        if (from < 0) null else lines.drop(from).take(48).joinToString("\n").also { store.edit().putString("report", it).apply() }
    } catch (e: Exception) {
        null
    }

    val any: Boolean get() = store.contains("report")

    private fun time(at: Long) = SimpleDateFormat("d MMM HH:mm:ss", Locale.US).format(Date(at))

    private companion object {
        var watching = false
    }
}

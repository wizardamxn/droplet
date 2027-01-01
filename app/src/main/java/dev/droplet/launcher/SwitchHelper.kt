package dev.droplet.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle

/**
 * Hands requests such as "wifi-on" to a small script that a computer started on this phone.
 *
 * Some phones refuse to let any app switch Wi-Fi, but a script started over USB debugging may do it.
 * The script asks for the next request and waits here until there is one, so it costs nothing while it waits.
 */
object SwitchHelper {

    private class Wish(val word: String, val time: Long)

    private val lock = Object()
    private val wishes = ArrayDeque<Wish>()
    private var turn = 0
    private var waiting = false
    private var seen = Long.MIN_VALUE / 2

    /** When the script last came for a request. */
    private var came = Long.MIN_VALUE / 2

    /** The clock, in milliseconds. Tests replace it. */
    var now: () -> Long = { System.nanoTime() / 1_000_000 }

    /** What the script on the phone can do. Version 1 knows Wi-Fi and Bluetooth only, and version 2 all but the hotspot. */
    var version = 0
        private set

    fun canDo(id: String) = ready && version >= when (id) {
        "wifi", "bluetooth" -> 1
        "hotspot" -> 3
        else -> 2
    }

    /** A script is there, but it is too old for this switch. */
    fun tooOldFor(id: String) = ready && !canDo(id)

    /** True while the script waits for a request, or is just carrying one out. */
    val ready: Boolean get() = synchronized(lock) { waiting || now() - seen < BUSY }

    /** Returns the time of the request, for [missing]. */
    fun ask(word: String): Long = synchronized(lock) {
        val time = now()
        wishes.addLast(Wish(word, time))
        lock.notifyAll()
        time
    }

    /**
     * Nothing came of the request from this [time]. A script that came back for more since then has carried it out, so the
     * phone had its own reasons. Otherwise the script is gone, and does not count until it shows up again.
     */
    fun missing(time: Long): Boolean = synchronized(lock) {
        if (came > time) return false
        wishes.clear()
        waiting = false
        seen = Long.MIN_VALUE / 2
        true
    }

    /** Waits for the next request, at most [most] milliseconds. Called by the script, never on the main thread. */
    fun next(most: Long = PATIENCE, version: Int = 1): String = synchronized(lock) {
        this.version = version
        // Only the newest caller counts. An older one may belong to a script that is gone.
        val mine = ++turn
        lock.notifyAll()
        waiting = true
        seen = now()
        came = seen
        val end = now() + most
        while (true) {
            if (mine != turn) return NONE
            // Someone who pressed a switch long ago does not expect it to change now.
            while (wishes.isNotEmpty() && now() - wishes.first().time > FRESH) wishes.removeFirst()
            val wish = wishes.removeFirstOrNull()
            val left = end - now()
            if (wish != null || left <= 0) {
                waiting = false
                seen = now()
                return wish?.word ?: NONE
            }
            lock.wait(left)
        }
        @Suppress("UNREACHABLE_CODE")
        NONE
    }

    const val NONE = "none"
    private const val PATIENCE = 10 * 60_000L
    private const val FRESH = 5_000L
    private const val BUSY = 12_000L
}

/** The door for [SwitchHelper]. It opens only for a computer connected over USB debugging, not for other apps. */
class HelperProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = Binder.getCallingUid()
        if (caller != SHELL && caller != ROOT) throw SecurityException("Only a computer can use this")
        return Bundle().apply {
            when (method) {
                "next" -> putString("wish", SwitchHelper.next(version = arg?.toIntOrNull() ?: 1))
                "state" -> putString("helper", if (SwitchHelper.ready) "ready" else "away")
            }
        }
    }

    override fun query(uri: Uri, a: Array<String>?, b: String?, c: Array<String>?, d: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, a: String?, b: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, a: String?, b: Array<String>?) = 0

    private companion object {
        const val ROOT = 0
        const val SHELL = 2000
    }
}

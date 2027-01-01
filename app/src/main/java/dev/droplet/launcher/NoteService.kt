package dev.droplet.launcher

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.session.MediaSession
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Receives the phone's notifications once you allow it. They stay in memory on the phone:
 * Droplet does not save them, and it has no internet permission to send them anywhere.
 */
class NoteService : NotificationListenerService() {

    private val ui = Handler(Looper.getMainLooper())
    private val read = Runnable { readAll() }

    override fun onListenerConnected() {
        current = this
        // Android keeps this service running, so the lock page works even if the launcher itself was closed.
        LockWatch.start(this)
        readAll()
    }

    override fun onListenerDisconnected() {
        if (current === this) current = null
        publish(emptyList())
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = soon()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = soon()
    override fun onNotificationRankingUpdate(rankingMap: RankingMap?) = soon()

    /** Several changes often come together, so read them once. */
    private fun soon() {
        ui.removeCallbacks(read)
        ui.postDelayed(read, 80)
    }

    private fun readAll() {
        val all = try {
            activeNotifications?.toList() ?: return
        } catch (e: RuntimeException) {
            // The connection was cut a moment ago.
            return
        }
        for (sbn in all) {
            @Suppress("DEPRECATION")
            val player = sbn.notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) ?: continue
            SongLog.hear(this, player)
        }
        val order = currentRanking?.orderedKeys?.withIndex()?.associate { it.value to it.index } ?: emptyMap()
        val groups = all.filter { !isSummary(it) }.map { it.packageName + it.groupKey }.toSet()
        publish(
            all.filter { sbn -> !isSummary(sbn) || (sbn.packageName + sbn.groupKey) !in groups }
                // The music card already shows what is playing.
                .filter { !it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }
                .sortedBy { order[it.key] ?: Int.MAX_VALUE }
        )
    }

    private fun isSummary(sbn: StatusBarNotification) =
        sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    companion object {
        private var current: NoteService? = null

        /** The latest notifications, most important first. */
        @Volatile var notes: List<StatusBarNotification> = emptyList()
            private set

        private val watching = LinkedHashMap<Any, () -> Unit>()

        /** From now on, calls [then] on the main thread after every change, until [who] stops it. */
        fun watch(who: Any, then: () -> Unit) {
            watching[who] = then
        }

        fun stopWatching(who: Any) {
            watching.remove(who)
        }

        private fun publish(list: List<StatusBarNotification>) {
            notes = list
            for (then in watching.values.toList()) then()
        }

        fun component(context: Context) = ComponentName(context, NoteService::class.java)

        fun isAllowed(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))

        /** Asks Android to connect again if it dropped the service, which can happen after an update. */
        fun wake(context: Context) {
            if (current == null && isAllowed(context)) requestRebind(component(context))
        }

        /** Turns a notification into what the panel shows. */
        fun describe(sbn: StatusBarNotification, app: AppEntry?, name: String, icons: Apps): Note {
            val n = sbn.notification
            val x = n.extras
            val title = (x.getCharSequence(Notification.EXTRA_TITLE_BIG) ?: x.getCharSequence(Notification.EXTRA_TITLE))
            val text = messages(x) ?: x.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: x.getCharSequence(Notification.EXTRA_TEXT)
                ?: x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n")
                ?: x.getCharSequence(Notification.EXTRA_SUB_TEXT)
            val actions = n.actions?.mapIndexedNotNull { i, a ->
                val label = a.title?.toString()?.trim().orEmpty()
                if (label.isEmpty() || a.actionIntent == null) null
                else NoteAction(i, label, a.remoteInputs?.any { it.allowFreeFormInput } == true)
            } ?: emptyList()
            return Note(
                key = sbn.key,
                packageName = sbn.packageName,
                app = app?.label ?: name,
                title = title?.toString()?.trim().orEmpty(),
                text = text?.toString()?.trim().orEmpty(),
                time = if (n.`when` > 0) n.`when` else sbn.postTime,
                icon = app?.let { icons.icon(it) },
                canDismiss = sbn.isClearable,
                actions = actions
            )
        }

        /** Chat apps list the last few messages. Show them with the newest last. */
        private fun messages(x: Bundle): String? {
            @Suppress("DEPRECATION")
            val list = x.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
            val group = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
            return list.toList().takeLast(4).mapNotNull { it as? Bundle }.mapNotNull { m ->
                val text = m.getCharSequence("text")?.toString()?.trim()
                val sender = m.getCharSequence("sender")?.toString()
                if (text.isNullOrEmpty()) null else if (group && sender != null) "$sender: $text" else text
            }.joinToString("\n").ifEmpty { null }
        }

        fun dismiss(keys: List<String>) {
            for (key in keys) current?.cancelNotification(key)
        }

        fun dismissAll() {
            current?.cancelAllNotifications()
        }

        private val shapes = HashMap<String, Bitmap?>()

        /** The small one-colour pictures of the apps with notifications, for the status bar. One for each app. */
        fun shapes(context: Context, size: Int): List<Bitmap> = notes.distinctBy { it.packageName }.mapNotNull { sbn ->
            val icon = sbn.notification.smallIcon ?: return@mapNotNull null
            // Drawing one takes a moment, so keep them. The same picture has the same description.
            shapes.getOrPut("${sbn.packageName} $icon $size") {
                try {
                    icon.loadDrawable(context)?.let { d ->
                        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                            d.setBounds(0, 0, size, size)
                            d.draw(Canvas(it))
                        }
                    }
                } catch (e: RuntimeException) {
                    // The app was removed or changed a moment ago.
                    null
                }
            }
        }.also { if (shapes.size > 60) shapes.clear() }

        private fun find(key: String) = notes.firstOrNull { it.key == key }

        /** Opens what the notification is about. False if it no longer can. */
        fun open(context: Context, key: String): Boolean {
            val sbn = find(key) ?: return false
            val intent = sbn.notification.contentIntent ?: return false
            if (!send(context, intent, null)) return false
            if (sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) dismiss(listOf(key))
            return true
        }

        fun act(context: Context, key: String, action: Int): Boolean {
            val a = find(key)?.notification?.actions?.getOrNull(action) ?: return false
            return send(context, a.actionIntent, null)
        }

        fun reply(context: Context, key: String, action: Int, words: String): Boolean {
            val a = find(key)?.notification?.actions?.getOrNull(action) ?: return false
            val inputs = a.remoteInputs ?: return false
            val answers = Bundle()
            for (input in inputs) if (input.allowFreeFormInput) answers.putCharSequence(input.resultKey, words)
            val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            RemoteInput.addResultsToIntent(inputs, intent, answers)
            return send(context, a.actionIntent, intent)
        }

        private fun send(context: Context, intent: PendingIntent, extra: Intent?): Boolean = try {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                // From Android 14, an app has to say that it is fine to open something on its behalf.
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                null
            }
            intent.send(context, 0, extra, null, null, null, options)
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        }
    }
}

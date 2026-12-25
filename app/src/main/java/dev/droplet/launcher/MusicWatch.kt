package dev.droplet.launcher

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/** Follows whatever is playing on the phone. Android allows this only together with notification access. */
class MusicWatch(private val context: Context, private val changed: () -> Unit) {

    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private var watched: List<MediaController> = emptyList()
    private var started = false

    private val follow = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = changed()
        override fun onMetadataChanged(metadata: MediaMetadata?) = changed()
        override fun onSessionDestroyed() = changed()
    }

    private val list = MediaSessionManager.OnActiveSessionsChangedListener { watch(it ?: emptyList()) }

    fun start() {
        if (started || !NoteService.isAllowed(context)) return
        try {
            val me = NoteService.component(context)
            sessions.addOnActiveSessionsChangedListener(list, me, ui)
            started = true
            watch(sessions.getActiveSessions(me))
        } catch (e: SecurityException) {
            // The access was switched off a moment ago.
        }
    }

    fun stop() {
        if (!started) return
        started = false
        sessions.removeOnActiveSessionsChangedListener(list)
        watch(emptyList())
    }

    private fun watch(now: List<MediaController>) {
        for (c in watched) c.unregisterCallback(follow)
        watched = now
        for (c in now) c.registerCallback(follow, ui)
        changed()
    }

    private fun isPlaying(c: MediaController) = c.playbackState?.state.let {
        it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
    }

    /** The app that is playing, or else the one that played last. */
    private fun main(): MediaController? {
        val usable = watched.filter { title(it) != null }
        return usable.firstOrNull { isPlaying(it) } ?: usable.firstOrNull()
    }

    private fun title(c: MediaController) = c.metadata?.let {
        it.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: it.getText(MediaMetadata.METADATA_KEY_TITLE)
    }?.toString()?.ifBlank { null }

    fun song(): Song? {
        val c = main() ?: return null
        val m = c.metadata ?: return null
        val artist = m.getText(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: m.getText(MediaMetadata.METADATA_KEY_ALBUM)
        val picture = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        return Song(title(c) ?: return null, artist?.toString().orEmpty(), picture, isPlaying(c), c.packageName)
    }

    fun press(action: String) {
        val c = main() ?: return
        when (action) {
            "next" -> c.transportControls.skipToNext()
            "prev" -> c.transportControls.skipToPrevious()
            "toggle" -> if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
        }
    }
}

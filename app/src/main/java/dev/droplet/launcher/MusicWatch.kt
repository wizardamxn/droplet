package dev.droplet.launcher

import android.content.Context
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSession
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

    /** False while the home screen is away, when nothing is known about the music. */
    val on: Boolean get() = started

    private val follow = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = changed()
        override fun onMetadataChanged(metadata: MediaMetadata?) = changed()
        override fun onSessionDestroyed() = changed()
        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = changed()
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
        return Song(title(c) ?: return null, artist?.toString().orEmpty(), picture, isPlaying(c), c.packageName, liked(c, m))
    }

    /** The player's own button for liking a song. Its name changes once the song is liked. */
    private fun likes(c: MediaController) = c.playbackState?.customActions?.firstOrNull {
        val name = it.name.toString()
        name.contains("like", true) && !name.contains("dislike", true)
    }

    private fun canRate(c: MediaController) = (c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SET_RATING != 0L &&
        (c.ratingType == Rating.RATING_THUMB_UP_DOWN || c.ratingType == Rating.RATING_HEART)

    private fun liked(c: MediaController, m: MediaMetadata): Boolean? {
        val rating = m.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
        if (rating != null && rating.isRated) return rating.isThumbUp || rating.hasHeart()
        val name = likes(c)?.name?.toString() ?: return if (canRate(c)) false else null
        return name.equals("liked", true) || listOf("un", "remove").any { name.startsWith(it, true) }
    }

    private fun like(c: MediaController) {
        val own = likes(c)
        if (own != null) {
            c.transportControls.sendCustomAction(own, own.extras)
            return
        }
        val now = c.metadata?.let { liked(c, it) } ?: return
        c.transportControls.setRating(
            if (c.ratingType == Rating.RATING_HEART) Rating.newHeartRating(!now)
            else if (now) Rating.newUnratedRating(Rating.RATING_THUMB_UP_DOWN) else Rating.newThumbRating(true)
        )
    }

    /** What the player has next, if it tells. This takes a moment, so call it in the background. */
    fun next(): List<Track> {
        val c = main() ?: return emptyList()
        val queue = try { c.queue } catch (e: RuntimeException) { null } ?: return emptyList()
        val now = title(c)
        val active = c.playbackState?.activeQueueItemId ?: -1L
        val at = queue.indexOfFirst { it.queueId == active }.takeIf { it >= 0 }
            ?: queue.indexOfFirst { it.description.title?.toString() == now }
        return queue.drop(at + 1).take(MOST).mapNotNull { item ->
            val d = item.description
            val title = d.title?.toString()?.ifBlank { null } ?: return@mapNotNull null
            val artist = d.subtitle?.toString().orEmpty()
            Track(title, artist, SongLog.cover(context, title, artist, d.iconBitmap, d.iconUri), c.packageName, d.mediaId, item.queueId)
        }
    }

    /** Counts what was asked for, so that an older wish does not come back later. */
    private var wish = 0

    /** Plays a song of the list. False if its player is not running. */
    fun play(track: Track): Boolean {
        val c = watched.firstOrNull { it.packageName == track.packageName } ?: return false
        val can = c.transportControls
        val ways = ArrayList<() -> Unit>()
        if (track.queueId >= 0) ways.add { can.skipToQueueItem(track.queueId) }
        if (track.mediaId != null) ways.add { can.playFromMediaId(track.mediaId, null) }
        ways.add { can.playFromSearch("${track.title} ${track.artist}".trim(), null) }
        attempt(c, ways, title(c), ++wish)
        return true
    }

    /** Players do not say if they understood, so try the next way while the old song goes on. */
    private fun attempt(c: MediaController, ways: List<() -> Unit>, before: String?, turn: Int) {
        ways[0]()
        if (ways.size > 1) ui.postDelayed({
            if (turn == wish && started && title(c) == before) attempt(c, ways.drop(1), before, turn)
        }, 2500)
    }

    fun press(action: String) {
        val c = main() ?: return
        wish++
        when (action) {
            "like" -> like(c)
            "next" -> c.transportControls.skipToNext()
            "prev" -> c.transportControls.skipToPrevious()
            "toggle" -> if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
        }
    }

    private companion object {
        const val MOST = 24
    }
}

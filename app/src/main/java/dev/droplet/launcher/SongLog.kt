package dev.droplet.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** A song that can be played. [queueId] is its number in the player's own list, or -1 if it is not from there. */
class Track(
    val title: String, val artist: String, val picture: Bitmap?, val packageName: String, val mediaId: String?, val queueId: Long = -1L
)

/**
 * The songs that were played lately, newest first, with small covers. They are kept in Droplet's own folder on the phone,
 * so they are still there after a restart. Nothing else of a notification is saved.
 */
object SongLog {

    @Volatile var played: List<Track> = emptyList()
        private set

    private const val MOST = 24
    private const val SIDE = 200
    private val reader = Executors.newSingleThreadExecutor()
    private val pictures = HashMap<String, Bitmap?>()

    private var loaded = false

    /** Reads what was kept the last time. This takes a moment, so call it in the background. */
    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val folder = File(context.filesDir, "songs")
            val list = JSONArray(File(folder, "list.json").takeIf { it.exists() }?.readText() ?: return)
            played = played + List(list.length()) { i ->
                val o = list.getJSONObject(i)
                val title = o.getString("title")
                val artist = o.getString("artist")
                Track(
                    title, artist, BitmapFactory.decodeFile(File(folder, file(title, artist)).path),
                    o.getString("app"), o.optString("id").ifEmpty { null }
                )
            }
        } catch (e: Exception) {
            // The list is only a help, so it starts again if it cannot be read.
        }
    }

    private fun file(title: String, artist: String) = Integer.toHexString("$title|$artist".hashCode()) + ".jpg"

    private fun save(context: Context) {
        try {
            val folder = File(context.filesDir, "songs")
            folder.mkdirs()
            val list = JSONArray()
            val files = hashSetOf("list.json")
            for (t in played) {
                list.put(JSONObject().put("title", t.title).put("artist", t.artist).put("app", t.packageName).put("id", t.mediaId.orEmpty()))
                val name = file(t.title, t.artist)
                files.add(name)
                val place = File(folder, name)
                if (t.picture != null && !place.exists()) place.outputStream().use { t.picture.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            }
            File(folder, "list.json").writeText(list.toString())
            folder.listFiles()?.forEach { if (it.name !in files) it.delete() }
        } catch (e: Exception) {
            // The phone is full, for example. The songs are still in memory.
        }
    }

    /** Remembers what this player plays now. It is called for every change, also while another app is open. */
    fun hear(context: Context, token: MediaSession.Token) {
        val app = context.applicationContext
        reader.execute {
            try {
                val player = MediaController(app, token)
                if (player.playbackState?.state != PlaybackState.STATE_PLAYING) return@execute
                player.metadata?.let { of(it, player.packageName) }?.let {
                    load(app)
                    add(it, app)
                }
            } catch (e: RuntimeException) {
                // The player closed a moment ago.
            }
        }
    }

    private fun of(m: MediaMetadata, from: String): Track? {
        val title = (m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: m.getText(MediaMetadata.METADATA_KEY_TITLE))?.toString()
        if (title.isNullOrBlank()) return null
        val artist = m.getText(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val picture = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        return Track(
            title, artist?.toString().orEmpty(), picture?.let { small(it) }, from,
            m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.ifBlank { null }
        )
    }

    private fun add(track: Track, context: Context) {
        val first = played.firstOrNull()
        // Pausing and seeking say the same song again.
        if (first != null && same(first, track.title, track.artist) && (first.picture != null || track.picture == null)) return
        val old = played.firstOrNull { same(it, track.title, track.artist) }
        // The cover often arrives a little after the title, so one that is known already is kept.
        val whole = if (track.picture != null || old?.picture == null) track
        else Track(track.title, track.artist, old.picture, track.packageName, track.mediaId ?: old.mediaId)
        played = (listOf(whole) + played.filter { it !== old }).take(MOST)
        save(context)
    }

    /** Lists write the artist in other ways than the song does, for example with the album behind it. */
    fun same(track: Track, title: String, artist: String): Boolean = track.title.equals(title, true) &&
        (track.artist.isEmpty() || artist.isEmpty() || track.artist.contains(artist, true) || artist.contains(track.artist, true))

    /** A cover for a song of the player's list. Droplet has no internet, so it can only use what is on the phone. */
    fun cover(context: Context, title: String, artist: String, icon: Bitmap?, place: Uri?): Bitmap? {
        played.firstOrNull { it.picture != null && same(it, title, artist) }?.let { return it.picture }
        if (icon != null) return small(icon)
        if (place == null || place.scheme !in listOf("content", "android.resource")) return null
        synchronized(pictures) {
            if (pictures.size > 60) pictures.clear()
            return pictures.getOrPut(place.toString()) {
                try {
                    context.contentResolver.openInputStream(place)?.use { BitmapFactory.decodeStream(it) }?.let { small(it) }
                } catch (e: Exception) {
                    // The player keeps its covers to itself.
                    null
                }
            }
        }
    }

    private fun small(b: Bitmap): Bitmap {
        val soft = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        val scale = SIDE / minOf(soft.width, soft.height).toFloat()
        if (scale >= 1f) return soft
        return Bitmap.createScaledBitmap(
            soft, (soft.width * scale).toInt().coerceAtLeast(1), (soft.height * scale).toInt().coerceAtLeast(1), true
        )
    }
}

package dev.droplet.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Droplet's own widgets. They are made of the theme's material, so they match the rest of the home screen.
 * Android does not know them. Their numbers are below zero, and the last digit tells which kind it is.
 */
class OwnWidgets(private val context: Context, private val host: Host) {

    /** [wide] and [tall] are the size in dp that a new one has at least. [cells] is how many places that usually takes. */
    enum class Kind(val digit: Int, val title: String, val glyph: String, val cells: String, val wide: Float, val tall: Float) {
        MUSIC(1, "Music", "music", "4 × 3", 300f, 240f),
        BATTERY(2, "Battery", "bolt", "2 × 1", 130f, 76f)
    }

    interface Host {
        /** Whether Droplet may see what is playing. */
        val musicAllowed: Boolean

        /** One of them came on screen and wants to know what is playing. */
        fun appeared()
        fun music(song: Song?, action: String)
        fun play(track: Track)
        fun battery()
    }

    private val saved = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    private val views = ArrayList<OwnWidget>()

    var art: GlassArt? = null
        set(value) {
            field = value
            refresh()
        }
    private var song: Song? = null
    private var tracks: List<Track> = emptyList()
    private var percent = -1
    private var charging = false

    fun kind(id: Int): Kind? = if (id >= 0) null else Kind.entries.firstOrNull { it.digit == -id % 10 }

    /** A number for a new widget. None is used twice, so there can be several of each kind. */
    fun make(kind: Kind): Int {
        val next = saved.getInt("own", 0) + 1
        saved.edit().putInt("own", next).apply()
        return -(next * 10 + kind.digit)
    }

    fun view(kind: Kind): View = OwnWidget(context, kind, this)

    val showsMusic: Boolean get() = views.any { it.kind == Kind.MUSIC }

    /** [tracks] are the songs to choose from. */
    fun playing(song: Song?, tracks: List<Track>) {
        this.song = song
        this.tracks = tracks
        refresh()
    }

    fun battery(percent: Int, charging: Boolean) {
        this.percent = percent
        this.charging = charging
        refresh()
    }

    fun refresh() {
        for (v in views) v.refresh()
    }

    /** The light or what lies behind them has changed. */
    fun relight() {
        for (v in views) v.fresh()
    }

    fun came(view: OwnWidget) {
        views.add(view)
        view.refresh()
        host.appeared()
    }

    fun went(view: OwnWidget) {
        views.remove(view)
    }

    fun block(kind: Kind, art: GlassArt, room: () -> Float): Block = when (kind) {
        Kind.MUSIC -> MusicWidget(art, room, context.resources.displayMetrics.density, { host.play(it) }) { s, action -> host.music(s, action) }
        Kind.BATTERY -> BatteryWidget(art, room) { host.battery() }
    }

    fun music(song: Song?, action: String) = host.music(song, action)

    /** What this app plays, if it is the one that plays now. */
    fun nowFrom(app: String): Song? = song?.takeIf { it.packageName == app }

    fun fill(block: Block) {
        when (block) {
            is MusicWidget -> block.update(song, host.musicAllowed, tracks)
            is BatteryWidget -> block.update(percent, charging)
        }
    }
}

/** One of Droplet's own widgets on screen. It lies on no page, so it knows by itself what is behind its glass. */
@SuppressLint("ViewConstructor")
open class OwnWidget(context: Context, val kind: OwnWidgets.Kind, private val all: OwnWidgets) : FrameLayout(context), Backing {

    private val unit = resources.displayMetrics.density
    protected val sheet = PageView(context, 0f, 0f)
    private var art: GlassArt? = null
    private var block: Block? = null

    init {
        // Its shadow reaches a little further than the glass.
        clipChildren = false
        addView(sheet, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    protected open fun make(art: GlassArt, room: () -> Float): Block = all.block(kind, art, room)
    protected open fun fill(block: Block) = all.fill(block)

    fun refresh() {
        val now = all.art ?: return
        if (now !== art) {
            art = now
            block = make(now) { sheet.page.height }.also {
                fill(it)
                sheet.page.show(listOf(it))
            }
        } else {
            block?.let { fill(it) }
        }
        fresh()
    }

    /** Draws it again, for example because it has moved over the wallpaper. */
    fun fresh() = sheet.invalidate()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        all.came(this)
    }

    override fun onDetachedFromWindow() {
        all.went(this)
        super.onDetachedFromWindow()
    }

    override fun watch(piece: View) {}

    override fun glassOn(canvas: Canvas): LiveGlass? =
        Where.glass?.takeIf { canvas.isHardwareAccelerated && it.plain != null && art != null }

    override fun begin(glass: LiveGlass, x: Float, y: Float): Boolean {
        val theme = art!!.theme
        val screen = rootView
        return glass.alone(theme, GlassArt.alpha(theme.panelColor, 0.34f), screen.width / unit, screen.height / unit, x, y)
    }
}

/**
 * YouTube Music's own widget in the look of the theme. The real one stays underneath and cannot be seen. Its songs, covers
 * and texts are drawn by Droplet, and a tap is passed on to the button that belongs there. So everything still comes from
 * YouTube Music, and Droplet needs neither the internet nor an account. If the widget is built in a way that is not known,
 * for example after an update, it shows up as it is.
 */
@SuppressLint("ViewConstructor")
class DressedWidget(context: Context, val source: SafeWidget, private val all: OwnWidgets) : OwnWidget(context, OwnWidgets.Kind.MUSIC, all) {

    private class Parts(val cover: ImageView?, val title: String, val artist: String, val like: View?, val toggle: View, val songs: List<ImageView>)

    private var parts: Parts? = null
    private val drawn = WeakHashMap<Drawable, Bitmap>()
    private val again = Runnable { refresh() }

    init {
        source.alpha = 0f
        addView(source, 0, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Its covers often arrive one after the other.
        source.changed = {
            removeCallbacks(again)
            postDelayed(again, 60)
        }
    }

    override fun make(art: GlassArt, room: () -> Float): Block =
        MusicWidget(art, room, resources.displayMetrics.density, { press(parts?.songs?.getOrNull(it.queueId.toInt())) }) { song, action ->
            when (action) {
                "like" -> press(parts?.like)
                "toggle" -> press(parts?.toggle)
                "open" -> if (!press(parts?.cover)) all.music(song, action)
                else -> all.music(song, action)
            }
        }

    override fun fill(block: Block) {
        val now = read()
        parts = now
        source.alpha = if (now == null) 1f else 0f
        sheet.visibility = if (now == null) View.GONE else View.VISIBLE
        if (now == null) return
        // The player knows best if it plays. Without it the widget's own button tells.
        val player = all.nowFrom(PLAYER)
        val playing = player?.playing ?: now.toggle.contentDescription?.contains("pause", true) ?: false
        val song = if (now.title.isEmpty()) null else Song(
            now.title, now.artist, now.cover?.let { picture(it) }, playing, PLAYER, if (now.like == null) null else player?.liked ?: false
        )
        (block as MusicWidget).update(song, true, now.songs.mapIndexed { i, v ->
            Track(v.contentDescription?.toString().orEmpty(), "", picture(v), PLAYER, null, i.toLong())
        })
    }

    private fun press(button: View?): Boolean = try {
        button?.performClick() ?: false
    } catch (e: RuntimeException) {
        false
    }

    private fun read(): Parts? {
        val found = HashMap<String, ArrayList<View>>()
        collect(source, found)
        val toggle = found["play_pause_button"]?.firstOrNull() ?: return null
        val title = found["trackname"]?.firstOrNull() as? TextView ?: return null
        return Parts(
            found["album_art"]?.firstOrNull() as? ImageView, title.text?.toString().orEmpty(),
            (found["byline"]?.firstOrNull() as? TextView)?.text?.toString().orEmpty(), found["like_button"]?.firstOrNull(), toggle,
            found["widget_icon"].orEmpty().filterIsInstance<ImageView>().filter { it.drawable != null }
        )
    }

    /** Everything in the widget that can be seen, by the name that its app gave it. */
    private fun collect(view: View, found: HashMap<String, ArrayList<View>>) {
        if (view.visibility != View.VISIBLE) return
        if (view.id != View.NO_ID) try {
            found.getOrPut(view.resources.getResourceEntryName(view.id)) { ArrayList() }.add(view)
        } catch (e: Resources.NotFoundException) {
            // Not every number has a name.
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), found)
    }

    private fun picture(view: ImageView): Bitmap? {
        val d = view.drawable ?: return null
        (d as? BitmapDrawable)?.bitmap?.let { return it }
        return drawn.getOrPut(d) {
            val before = d.copyBounds()
            Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).also {
                d.setBounds(0, 0, 200, 200)
                d.draw(Canvas(it))
                d.bounds = before
            }
        }
    }

    companion object {
        const val PLAYER = "com.google.android.apps.youtube.music"
    }
}

/**
 * What is playing, with its cover, a like button and a play button, and below it the covers of songs to choose from.
 * Flat ones show only the song with its buttons. Tall ones that are too narrow for covers show one large cover.
 */
class MusicWidget(
    private val art: GlassArt,
    private val room: () -> Float,
    private val density: Float,
    private val play: (Track) -> Unit,
    private val press: (Song?, String) -> Unit
) : Block() {

    private class Button(val action: String, val glyph: String, val x: Float, val y: Float, val size: Float)

    /** The place of one cover. */
    private class Tile(val track: Track, val x: Float, val y: Float)

    private var song: Song? = null
    private var allowed = true
    private var tracks: List<Track> = emptyList()
    private var wide = 0f
    private var lit = -1
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val shape = Path()

    /** Covers are made of lamps in themes that write their clock with lamps too. They are finer, so a cover can be read. */
    private val ofLamps = art.theme.home.texts.any { it.dots }
    private val lamps = HashMap<Pair<Bitmap, Int>, Bitmap>()

    fun update(song: Song?, allowed: Boolean, tracks: List<Track>) {
        this.song = song
        this.allowed = allowed
        this.tracks = tracks
    }

    override fun height(width: Float): Float {
        wide = width
        return room()
    }

    private val large: Boolean get() = tall >= 160f && wide >= 200f
    private val upright: Boolean get() = tall >= 150f && !large
    private val tiny: Boolean get() = tall < 150f && wide < 150f

    private fun buttons(): List<Button> {
        val s = song ?: return emptyList()
        val play = if (s.playing) "pause" else "play"
        if (tiny) return emptyList()
        if (large) {
            val y = HEAD / 2f
            val big = Button("toggle", play, wide - SIDE - 30f, y, 30f)
            // Without one the player has no way to like a song.
            return if (s.liked == null) listOf(big) else listOf(Button("like", "heart", wide - SIDE - 90f, y, 25f), big)
        }
        if (upright) {
            val y = tall - 30f
            val step = minOf(wide * 0.29f, 74f)
            return listOf(
                Button("prev", "prev", wide / 2f - step, y, 23f),
                Button("toggle", play, wide / 2f, y, 30f),
                Button("next", "next", wide / 2f + step, y, 23f)
            )
        }
        val y = tall / 2f
        if (wide < 250f) return listOf(Button("toggle", play, wide - 32f, y, 28f))
        return listOf(
            Button("prev", "prev", wide - 120f, y, 23f),
            Button("toggle", play, wide - 75f, y, 29f),
            Button("next", "next", wide - 30f, y, 23f)
        )
    }

    // ---- the covers below ----

    private var side = 60f

    /** As many covers as fit. They share the room that is left. */
    private fun tiles(): List<Tile> {
        if (!large) return emptyList()
        val space = tall - HEAD - SIDE + GAP
        fun size(across: Int) = (wide - 2 * SIDE - GAP * (across - 1)) / across
        fun rows(across: Int) = (space / (size(across) + GAP)).toInt().coerceAtLeast(1)
        // Few songs get larger covers, as long as all of them fit.
        val most = ((wide - 2 * SIDE + GAP) / 66f).roundToInt().coerceAtLeast(3)
        val across = (3..most).maxByOrNull { minOf(tracks.size, it * rows(it)) }!!
        side = size(across)
        val seen = tracks.take(across * rows(across))
        val down = ((seen.size + across - 1) / across).coerceAtLeast(1)
        val step = minOf(space / down, side + 18f)
        val top = HEAD + (space - step * down) / 2f
        return seen.mapIndexed { i, t -> Tile(t, SIDE + i % across * (side + GAP), top + i / across * step) }
    }

    override fun draw(c: Canvas, width: Float) {
        art.card(c, 0f, 0f, width, tall, 1)
        val s = song
        val title = s?.title ?: if (allowed) "Nothing playing" else "Music is off"
        val below = s?.artist ?: if (allowed) "Tap to open your music app" else "Tap to allow it"
        val soft = GlassArt.alpha(art.textColor, 0.78f)
        when {
            tiny -> {
                val r = (minOf(width, tall) / 2f - 9f).coerceAtLeast(12f)
                cover(c, s?.picture, width / 2f - r, tall / 2f - r, r * 2f)
                return
            }
            upright -> {
                val r = minOf((width - 32f) / 2f, (tall - 122f) / 2f).coerceAtLeast(14f)
                cover(c, s?.picture, width / 2f - r, (tall - 92f) / 2f - r, r * 2f)
                art.text(c, title, width / 2f, tall - 73f, 15f, 600, width - 28f, Paint.Align.CENTER)
                art.text(c, below, width / 2f, tall - 55f, 13f, 400, width - 28f, Paint.Align.CENTER, soft)
            }
            else -> {
                val middle = if (large) HEAD / 2f else tall / 2f
                val size = if (large) 60f else minOf(tall - 20f, 68f)
                val left = if (large) SIDE else 12f
                cover(c, s?.picture, left, middle - size / 2f, size)
                val x = left + size + 14f
                val first = buttons().firstOrNull()
                val end = if (first == null) width - 16f else first.x - if (first.action == "toggle" && large) 38f else 22f
                art.text(c, title, x, middle - 3f, 16f, 600, end - x)
                art.text(c, below, x, middle + 17f, 13f, 400, end - x, color = soft)
            }
        }
        for (b in buttons()) button(c, b)
        if (!large) return
        val all = tiles()
        if (all.isEmpty()) {
            art.text(c, "Songs you play show up here", width / 2f, (HEAD + tall) / 2f, 13f, 500, width - 32f, Paint.Align.CENTER, soft)
        }
        for ((i, t) in all.withIndex()) {
            val inset = if (i == lit) 2.5f else 0f
            cover(c, t.track.picture, t.x + inset, t.y + inset, side - 2 * inset, t.track.title)
        }
    }

    private fun button(c: Canvas, b: Button) {
        if (b.action == "toggle" && large) {
            // The one that is used most stands out, like a switch that is on.
            val on = art.theme.panel.onColor
            art.droplet(c, b.x, b.y, 28f, 3, if (on != null) rgb(on) else WHITE, 0.90f)
            art.glyph(c, b.glyph, b.x, b.y, b.size, if (on == null) art.inkColor else art.textColor, 2.4f)
            return
        }
        val liked = b.action == "like" && song?.liked == true
        art.glyph(c, b.glyph, b.x, b.y, b.size, if (liked) LIKED else art.textColor, if (liked) 3f else if (b.action == "toggle") 2.3f else 1.8f)
    }

    private fun rgb(color: Int) =
        floatArrayOf((color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f)

    /** A cover with round corners. A song without one shows its name instead, or a note if it has none either. */
    private fun cover(c: Canvas, b: Bitmap?, left: Float, top: Float, size: Float, name: String? = null) {
        val corner = size * 0.24f
        box.set(left, top, left + size, top + size)
        if (b == null) {
            art.pill(c, left, top, left + size, top + size, GlassArt.alpha(art.textColor, 0.12f), corner)
            if (name == null) {
                art.glyph(c, "music", left + size / 2f, top + size / 2f, size * 0.45f)
                return
            }
            val words = art.lines(name, 10.5f, 500, size - 10f, 3)
            var y = top + size / 2f - words.size * 6.5f + 10f
            for (w in words) {
                art.text(c, w, left + size / 2f, y, 10.5f, 500, size - 8f, Paint.Align.CENTER)
                y += 13f
            }
            return
        }
        if (ofLamps) {
            if (lamps.size > 60) lamps.clear()
            c.drawBitmap(lamps.getOrPut(b to size.toInt()) { light(b, size) }, null, box, smooth)
            return
        }
        c.save()
        shape.reset()
        shape.addRoundRect(box, corner, corner, Path.Direction.CW)
        c.clipPath(shape)
        val scale = size / minOf(b.width, b.height)
        val w = b.width * scale / 2f
        val h = b.height * scale / 2f
        box.set(left + size / 2f - w, top + size / 2f - h, left + size / 2f + w, top + size / 2f + h)
        c.drawBitmap(b, null, box, smooth)
        c.restore()
        // A thin light edge, as on the other pieces of glass.
        line.color = GlassArt.white(0.30f)
        line.strokeWidth = 1f
        c.drawPath(shape, line)
    }

    /** One lamp for each point of a small copy, drawn point by point because there are many. */
    private fun light(picture: Bitmap, size: Float): Bitmap {
        val lamp = (1.4f * density).roundToInt().coerceAtLeast(3)
        val many = (size * density / lamp).roundToInt().coerceIn(4, 120)
        var small = if (picture.config == Bitmap.Config.ARGB_8888) picture else picture.copy(Bitmap.Config.ARGB_8888, false)
        val short = minOf(small.width, small.height)
        small = Bitmap.createBitmap(small, (small.width - short) / 2, (small.height - short) / 2, short, short)
        // Half by half, so that every point of the picture counts.
        while (small.width >= many * 2) small = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
        val points = IntArray(many * many)
        Bitmap.createScaledBitmap(small, many, many, true).getPixels(points, 0, many, 0, 0, many, many)
        val full = many * lamp
        val out = IntArray(full * full)
        val round = many * 0.24f
        val half = many / 2f
        for (row in 0 until many) for (column in 0 until many) {
            val dx = (abs(column + 0.5f - half) - half + round).coerceAtLeast(0f)
            val dy = (abs(row + 0.5f - half) - half + round).coerceAtLeast(0f)
            if (dx * dx + dy * dy > round * round) continue
            val color = points[row * many + column]
            val r = color shr 16 and 255
            val g = color shr 8 and 255
            val b = color and 255
            val reach = lamp * (0.28f + 0.26f * sqrt(maxOf(r, g, b) / 255f)) + 0.5f
            for (y in 0 until lamp) for (x in 0 until lamp) {
                val much = (reach - hypot(x + 0.5f - lamp / 2f, y + 0.5f - lamp / 2f)).coerceIn(0f, 1f)
                out[(row * lamp + y) * full + column * lamp + x] =
                    (255 shl 24) or ((r * much).toInt() shl 16) or ((g * much).toInt() shl 8) or (b * much).toInt()
            }
        }
        return Bitmap.createBitmap(out, full, full, Bitmap.Config.ARGB_8888)
    }

    // ---- touch ----

    private fun tileAt(x: Float, y: Float): Int =
        tiles().indexOfFirst { x >= it.x && x < it.x + side && y >= it.y && y < it.y + side }

    override fun touch(x: Float, y: Float) { lit = tileAt(x, y) }
    override fun untouch() { lit = -1 }

    override fun tap(x: Float, y: Float): Boolean {
        if (large && y >= HEAD) {
            tiles().getOrNull(tileAt(x, y))?.let { play(it.track) }
            return true
        }
        val hit = buttons().minByOrNull { hypot(x - it.x, y - it.y) }?.takeIf { hypot(x - it.x, y - it.y) < 30f }
        press(song, hit?.action ?: "open")
        return true
    }

    private companion object {
        const val HEAD = 92f
        const val SIDE = 16f
        const val GAP = 6f
        const val LIKED = 0xFFFF3A20.toInt()
        val WHITE = floatArrayOf(1f, 1f, 1f)
    }
}

/** The battery as a liquid. It lies in flat ones and stands in upright ones, and it sways when something happens. */
class BatteryWidget(private val art: GlassArt, private val room: () -> Float, private val open: () -> Unit) : Block() {

    private var percent = -1
    private var charging = false
    private val level = Spring(50f, 1f)
    private val sway = Spring(120f, 0.14f)
    private var wide = 0f

    fun update(percent: Int, charging: Boolean) {
        if (percent < 0) return
        if (this.percent < 0) level.jump(percent / 100f)
        else if (charging != this.charging) sway.speed += 110f
        level.goal = percent / 100f
        this.percent = percent
        this.charging = charging
    }

    override fun height(width: Float): Float {
        wide = width
        return room()
    }

    override fun advance(ms: Float): Boolean {
        val a = level.advance(ms, 0.001f)
        val b = sway.advance(ms, 0.04f)
        return a || b
    }

    override fun draw(c: Canvas, width: Float) {
        val own = if (charging) GREEN else if (percent in 0..20) RED else null
        val full = level.value.coerceIn(0f, 1f)
        val lean = sway.value.coerceIn(-12f, 12f)
        val words = if (percent < 0) "–" else "$percent%"
        val dry = own != null || art.theme.panel.onColor != null
        if (width > tall * 1.2f) {
            // Lying down, filled from the left.
            art.slider(c, 0f, 0f, width, tall, full, "bolt", lean, own)
            val x = tall / 2f + 20f
            val note = if (charging) "Charging" else "Battery"
            val both = tall >= 64f
            split(c, 0f, 0f, width * full, tall, width, tall, dry) { ink ->
                art.text(c, words, x, tall / 2f + if (both) 2f else 8f, 23f, 600, width - x - 10f, color = ink)
                if (both) art.text(c, note, x, tall / 2f + 20f, 12f, 500, width - x - 10f, color = GlassArt.alpha(ink, 0.80f))
            }
        } else {
            art.column(c, 0f, 0f, width, tall, full, "bolt", lean, 1, own)
            val size = minOf(width * 0.27f, 34f)
            split(c, 0f, tall * (1f - full), width, tall, width, tall, dry) { ink ->
                art.text(c, words, width / 2f, minOf(tall * 0.42f, 16f + size), size, 600, width - 8f, Paint.Align.CENTER, ink)
            }
        }
    }

    /** Writes light above the liquid and dark inside it. Coloured liquids are dark enough for light letters. */
    private inline fun split(
        c: Canvas, left: Float, top: Float, right: Float, bottom: Float, w: Float, h: Float, dry: Boolean, write: (Int) -> Unit
    ) {
        if (dry) return write(art.textColor)
        c.save()
        if (top > 0f) c.clipRect(0f, 0f, w, top) else c.clipRect(right, 0f, maxOf(w, right), h)
        // A standing liquid that is full, or a lying one that is, leaves nothing above it.
        write(art.textColor)
        c.restore()
        c.save()
        c.clipRect(left, top, right, bottom)
        write(art.inkColor)
        c.restore()
    }

    override fun tap(x: Float, y: Float): Boolean {
        sway.speed += 110f
        open()
        return true
    }

    private companion object {
        const val GREEN = 0xFF2FB65A.toInt()
        const val RED = 0xFFFF3A20.toInt()
    }
}

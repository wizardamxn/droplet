package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One app in the list: the picture in its droplet, the colour of the glass, and what is written around it. */
class ShelfIcon(val key: String, val label: String, val rgb: FloatArray, val badge: Int, val picture: () -> Any?) {
    val look: String get() = "$key|$label|$badge"
}

/**
 * All apps as rows of droplets. They have the size and the distances of the theme's home pages, and [GlassRenderer]
 * draws them with the same glass. Lengths are in the design's own units.
 */
class Shelf(val theme: Theme, val icons: List<ShelfIcon>, val words: ShelfWords) {
    private val grid = theme.home.more
    val columns: Int = grid.columns
    val rows: Int = (icons.size + columns - 1) / columns

    /** Enough for a droplet with its shadow and its name, even if the theme's rows are closer together. */
    val rowHeight: Float = maxOf(grid.rowHeight, theme.radius * 2.2f + 26f)
    val middle: Float = theme.radius * 1.11f + 8f

    /** A row by itself is a small home page without a dock. */
    private val home = Home(theme.home.width, rowHeight, emptyList(), emptyList(), null, null, emptyList(), grid, rowHeight)

    fun row(number: Int): List<ShelfIcon> = icons.subList(number * columns, minOf((number + 1) * columns, icons.size))

    /** Tells whether a row would look any different from another version of it. */
    fun look(number: Int): String = row(number).joinToString("\n") { it.look }

    /** The droplets of a row. Their pictures are on the icon sheet from [cell] on. */
    fun scene(number: Int, cell: Int): Scene = Scene(theme, row(number).mapIndexed { i, icon ->
        val slot = Slot(
            app = icon.key, icon = null, label = null, rgb = icon.rgb,
            x = grid.x + grid.cell * (i + 0.5f), y = middle, showLabel = true, column = i, row = number
        )
        HomeIcon(slot, icon.label, cell + i, icon.rgb, key = icon.key)
    }, home)
}

/** Writes the names and badges of a row, the way the home pages have them. Used by one thread in the background only. */
class ShelfWords(private val art: GlassArt, face: Typeface, private val density: Float) {
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = art.textColor
        typeface = face
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        setShadowLayer(5f * density, 0f, density, art.theme.shadowColor)
    }

    fun write(onto: Bitmap, row: List<ShelfIcon>, scene: Scene, top: Int) {
        val canvas = Canvas(onto)
        canvas.translate(0f, -top.toFloat())
        val room = scene.width / 4.2f * density
        for (d in scene.droplets) {
            canvas.drawText(shorten(d.icon.label, room), d.homeX * density, (d.homeY + d.radius + 18f) * density, label)
        }
        canvas.save()
        canvas.scale(density, density)
        for ((i, d) in scene.droplets.withIndex()) {
            val count = row[i].badge
            if (count > 0) art.badge(canvas, count, d.homeX + d.radius * 0.72f, d.homeY - d.radius * 0.72f)
        }
        canvas.restore()
    }

    private fun shorten(text: String, room: Float): String {
        if (label.measureText(text) <= room) return text
        val fits = label.breakText(text, true, room - label.measureText("…"), null)
        return text.take(fits).trimEnd() + "…"
    }
}

/**
 * Everything about one row that the processor draws: its [icons], each in several sizes, and its [words], which begin
 * [top] pixels below the start of the row.
 */
class RowPictures private constructor(
    val scene: Scene, val icons: List<List<Bitmap>>, val words: Bitmap, val top: Int, val badged: Boolean
) {
    fun recycle() {
        for (sizes in icons) for (b in sizes) b.recycle()
        words.recycle()
    }

    companion object {
        /** The full size, and three that are each half as large as the one before. */
        const val SIZES = 4

        /**
         * Draws a row. [cell] is where its icons go on the sheet, [wide] and [high] are its size in dp. With [whole],
         * the words cover the row from its top on, because something written there has to go.
         */
        fun draw(shelf: Shelf, number: Int, cell: Int, wide: Float, high: Float, density: Float, whole: Boolean): RowPictures {
            val scene = shelf.scene(number, cell)
            scene.resize(wide, high)
            val row = shelf.row(number)
            val icons = row.map { icon ->
                val picture = try {
                    icon.picture()
                } catch (e: RuntimeException) {
                    // The app was removed a moment ago.
                    null
                }
                val sizes = arrayListOf(IconSheet.cell(picture))
                // The smaller ones are for the soft shadows.
                while (sizes.size < SIZES) sizes.add(IconSheet.CELL.shr(sizes.size).let { Bitmap.createScaledBitmap(sizes.last(), it, it, true) })
                sizes
            }
            val badged = row.any { it.badge > 0 }
            val first = scene.droplets.first()
            // Names have a shadow of 5 dp, and only badges are higher up than the lower edge of a droplet.
            val top = if (badged || whole) 0 else ((first.homeY + first.radius - 2f) * density).toInt()
            val words = Bitmap.createBitmap((wide * density).roundToInt(), (high * density).roundToInt() - top, Bitmap.Config.ARGB_8888)
            shelf.words.write(words, row, scene, top)
            return RowPictures(scene, icons, words, top, badged)
        }
    }
}

/** Where the page with all apps is at the moment. The page writes this, and the next picture shows it. */
class Sheet {
    /** How far it is pulled out, in dp, and that as a share of the whole way. */
    @Volatile var out = 0f
    @Volatile var share = 0f

    /** How far its edge bulges, and where along the edge from 0 to 1. */
    @Volatile var bulge = 0f
    @Volatile var across = 0.5f

    /** Where the list begins on the screen, in pixels, and how far it has scrolled, in dp. */
    @Volatile var top = 0
    @Volatile var scroll = 0f
}

/** One row of the list for the finger. The glass engine draws it, so this only knows where its apps are. */
class ShelfBlock(
    private val shelf: Shelf,
    private val number: Int,
    /** Pixels of a row, and pixels per dp. */
    rowPixels: Int,
    density: Float,
    private val scene: () -> Scene?,
    private val open: (Int) -> Unit,
    /** An app was held: its number in the list, its droplet, and how far its middle is from the start of the list. */
    private val menu: (Int, Droplet, Float) -> Unit
) : Block() {
    private val high = rowPixels / density
    private var wide = 1f

    override fun height(width: Float): Float {
        wide = width
        return high
    }

    override fun draw(c: Canvas, width: Float) {}

    private fun at(x: Float): Int? {
        val grid = shelf.theme.home.more
        val i = floor((x / wide * shelf.theme.home.width - grid.x) / grid.cell).toInt()
        return i.takeIf { it in 0 until shelf.columns && number * shelf.columns + it < shelf.icons.size }
    }

    override fun touch(x: Float, y: Float) {
        val i = at(x) ?: return
        val s = scene() ?: return
        synchronized(s) {
            val d = s.droplets.getOrNull(i) ?: return
            // A finger on the name counts as well.
            if (hypot(x - d.x, y - d.y) < d.radius) s.touchDown(x, y) else s.touchDown(d.x, d.y)
        }
    }

    override fun untouch() {
        scene()?.let { synchronized(it) { it.touchUp() } }
    }

    override fun tap(x: Float, y: Float): Boolean {
        open(number * shelf.columns + (at(x) ?: return false))
        return true
    }

    override fun hold(x: Float, y: Float): Boolean {
        val i = at(x) ?: return false
        val s = scene() ?: return false
        val d = s.droplets.getOrNull(i) ?: return false
        menu(number * shelf.columns + i, d, top + d.homeY)
        return true
    }

    companion object {
        /** Whole pixels, so that names stay sharp wherever the list stops. */
        fun rowPixels(shelf: Shelf, screenHeight: Int): Int =
            (shelf.rowHeight * screenHeight / shelf.theme.home.height).roundToInt().coerceAtLeast(1)
    }
}

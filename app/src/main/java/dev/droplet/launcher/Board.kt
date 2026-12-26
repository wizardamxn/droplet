package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * One home page: which of the theme's places are taken, what lies between them, and where there is room.
 * It knows nothing about Android, so it can be tested alone. Lengths are in the design's own units.
 * [loose] are the things that were put somewhere by hand, and [radius] is the size of a droplet.
 */
class Board(
    private val home: Home, val page: Int, private val at: (Slot) -> Content, loose: List<Slot> = emptyList(),
    private val radius: Float = 34f, private val taken: (Slot) -> Boolean
) {

    /** Something that covers more than one place. */
    class Block(val slot: Slot, val id: Int, val wide: Int, val tall: Int)

    /** A rectangle on the page. */
    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun meets(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
        fun moved(x: Float, y: Float) = Box(left + x, top + y, right + x, bottom + y)
    }

    /** Where something ends up: in a place of the theme, or at a point of its own. */
    class Goal(val slot: Slot?, val x: Float, val y: Float)

    /** The theme's places come first, and then what lies between them. */
    val slots: List<Slot> = home.slots(page) + loose
    private val byPlace = slots.filter { !it.dock && !it.loose }.associateBy { Triple(it.group, it.column, it.row) }

    /** The widgets, as large as they were left, or smaller where icons need the room. */
    val blocks: List<Block>

    /** The place of the widget that covers each place. */
    private val covered = HashMap<Slot, Slot>()

    init {
        val found = ArrayList<Block>()
        for (slot in slots) {
            val w = at(slot) as? Content.Widget ?: continue
            if (slot.dock || slot in covered) continue
            if (slot.loose) {
                val g = main()
                found.add(Block(slot, w.id, w.wide.coerceIn(1, g.columns), w.tall.coerceIn(1, g.rows)))
                continue
            }
            val (wide, tall) = largest(slot, w.wide, w.tall)
            found.add(Block(slot, w.id, wide, tall))
            for (s in area(slot, wide, tall)!!) covered[s] = slot
        }
        blocks = found
    }

    /** What lies between the theme's places, and the room it takes. */
    private val between: List<Pair<Slot, Box>> =
        blocks.filter { it.slot.loose }.map { it.slot to box(it.slot, it.wide, it.tall) } +
            loose.filter { at(it) !is Content.Widget && taken(it) }.map { it to around(it.x, it.y, it.showLabel) }

    private val icons = slots.count { at(it) !is Content.Widget && it !in covered && taken(it) }

    /** Places that something new can go to. */
    val free: List<Slot> = freeFor(null)

    /** The free places if what lies at [but] were not there. */
    fun placesWithout(but: Slot?): List<Slot> = freeFor(but)

    private fun freeFor(but: Slot?): List<Slot> =
        if (icons >= Theme.MAX_ICONS && but == null) emptyList() else slots.filter { !it.loose && isFree(it, but) }

    /** True if nobody put anything on this page. The dock does not count. */
    val empty: Boolean get() = slots.none { !it.dock && !isFree(it, null) }

    /** True if there is nothing on this page besides what is at the place called [name]. */
    fun holdsOnly(name: String?): Boolean {
        val own = slots.firstOrNull { it.app == name }
        return slots.none { !it.dock && it !== own && !isFree(it, own) }
    }

    private fun isFree(slot: Slot, but: Slot?): Boolean {
        val by = covered[slot]
        if (by != null) return by === but
        if (slot === but) return true
        if (at(slot) is Content.Widget || taken(slot)) return false
        if (slot.loose || slot.dock) return true
        val room = around(slot.x, slot.y, slot.showLabel)
        // Touching a little is fine, because glass likes to join.
        val core = Box(room.left + 5f, room.top + 5f, room.right - 5f, room.bottom - 5f)
        return between.none { it.first !== but && it.second.meets(core) }
    }

    /** The room that an icon takes, with its name. */
    private fun around(x: Float, y: Float, label: Boolean) =
        Box(x - radius - 2f, y - radius - 2f, x + radius + 2f, y + radius + if (label) 23f else 2f)

    private fun area(from: Slot, wide: Int, tall: Int): List<Slot>? {
        val out = ArrayList<Slot>(wide * tall)
        for (r in 0 until tall) for (c in 0 until wide) {
            out.add(byPlace[Triple(from.group, from.column + c, from.row + r)] ?: return null)
        }
        return out
    }

    /** True if something this large fits at [from]. What lies there now as [but] does not count. */
    fun fits(from: Slot, wide: Int, tall: Int, but: Slot? = null): Boolean =
        !from.dock && !from.loose && area(from, wide, tall)?.all { it === but || isFree(it, but) } == true &&
            box(from, wide, tall).let { b -> between.none { it.first !== but && it.second.meets(b) } }

    private fun largest(from: Slot, wide: Int, tall: Int): Pair<Int, Int> {
        var best = 1 to 1
        for (w in 1..wide) for (t in 1..tall) {
            val here = area(from, w, t) ?: continue
            if (w * t > best.first * best.second && here.all { it === from || it !in covered && at(it) !is Content.Widget && !taken(it) }) {
                best = w to t
            }
        }
        return best
    }

    /** The first place, from the top, where something this large fits. */
    fun room(wide: Int, tall: Int, but: Slot? = null): Slot? = slots.firstOrNull { fits(it, wide, tall, but) }

    /** The place nearest to where the upper left corner of a widget was let go. */
    fun nearest(left: Float, top: Float, wide: Int, tall: Int, but: Slot? = null): Slot? = slots
        .filter { fits(it, wide, tall, but) }
        .minByOrNull { s -> box(s, wide, tall).let { abs(it.left - left) + abs(it.top - top) } }

    /** The places nearest to a rectangle, for the widget that is at [own] now. Null if something else is there. */
    fun stretch(own: Slot, left: Float, top: Float, right: Float, bottom: Float): Block? {
        if (own.loose) return stretchLoose(own, left, top, right, bottom)
        val g = home.grid(own)
        val first = slots.filter { it.group == own.group }.minByOrNull { box(it, 1, 1).let { b -> abs(b.left - left) + abs(b.top - top) } } ?: return null
        val wide = ((right - box(first, 1, 1).left + 2 * SIDE) / g.cell).roundToInt().coerceAtLeast(1)
        val tall = ((bottom - box(first, 1, 1).top + 2 * ABOVE) / g.rowHeight).roundToInt().coerceAtLeast(1)
        return if (fits(first, wide, tall, own)) Block(first, 0, wide, tall) else null
    }

    private fun stretchLoose(own: Slot, left: Float, top: Float, right: Float, bottom: Float): Block? {
        val block = blocks.firstOrNull { it.slot === own } ?: return null
        val now = box(own, block.wide, block.tall)
        val g = main()
        val wide = ((right - left + 2 * SIDE) / g.cell).roundToInt().coerceIn(1, g.columns)
        val tall = ((bottom - top + 2 * ABOVE) / g.rowHeight).roundToInt().coerceIn(1, g.rows)
        // The side that is not pulled stays where it is.
        val x = if (abs(left - now.left) > abs(right - now.right)) now.right - (g.cell * wide - 2 * SIDE) else now.left
        val y = if (abs(top - now.top) > abs(bottom - now.bottom)) now.bottom - (g.rowHeight * tall - 2 * ABOVE) else now.top
        val slot = Slot(own.app, null, null, own.rgb, x, y, false, group = Home.LOOSE)
        val to = box(slot, wide, tall)
        return if (inside(to) && isRoom(to, own)) Block(slot, block.id, wide, tall) else null
    }

    // ---- anywhere on the page ----

    /** The lowest point for something that moves with the page. Below it are the dock and its water. */
    private val bottom = minOf(home.split, home.height - 24f)

    private fun inside(b: Box) = b.left >= EDGE - 0.5f && b.right <= home.width - EDGE + 0.5f && b.top >= TOP - 0.5f && b.bottom <= bottom + 0.5f

    /** True if nothing else is there. The dock is below every page, so it does not count. */
    private fun isRoom(b: Box, but: Slot?): Boolean {
        if (between.any { it.first !== but && it.second.meets(b) }) return false
        return home.slots(page).none { s ->
            if (s.dock || s === but) return@none false
            val by = covered[s]
            if (by != null) return@none false
            at(s) !is Content.Widget && taken(s) && around(s.x, s.y, s.showLabel).meets(b)
        } && blocks.none { !it.slot.loose && it.slot !== but && box(it.slot, it.wide, it.tall).meets(b) }
    }

    /**
     * Where an icon goes that is let go at [x], [y]: into one of the theme's places if it is right beside it, and
     * otherwise to that very point, or as close to it as there is room. Null if the page is full.
     * [but] is where the icon comes from, if that is on this page.
     */
    fun settle(x: Float, y: Float, but: Slot?): Goal? {
        val open = freeFor(but)
        val near = open.minByOrNull { hypot(it.x - x, it.y - y) }
        if (near != null) {
            val far = hypot(near.x - x, near.y - y)
            if (far < if (near.dock) radius * 1.3f else MAGNET) return Goal(near, near.x, near.y)
        }
        if (icons >= Theme.MAX_ICONS && but == null) return null
        val shape = around(0f, 0f, home.more.labels)
        val at = room(shape, line(x, true, but), line(y, false, but), but) ?: return near?.let { Goal(it, it.x, it.y) }
        return Goal(null, at.first, at.second)
    }

    /** The same for a widget, by its upper left corner. */
    fun settle(left: Float, top: Float, wide: Int, tall: Int, but: Slot?): Goal? {
        val near = nearest(left, top, wide, tall, but)
        if (near != null) {
            val b = box(near, wide, tall)
            if (abs(b.left - left) < MAGNET && abs(b.top - top) < MAGNET) return Goal(near, b.left, b.top)
        }
        val g = main()
        val shape = Box(0f, 0f, g.cell * wide - 2 * SIDE, g.rowHeight * tall - 2 * ABOVE)
        val at = room(shape, left, top, but) ?: return near?.let { s -> box(s, wide, tall).let { Goal(s, it.left, it.top) } }
        return Goal(null, at.first, at.second)
    }

    /** Lines an icon up with others that are almost level with it, so that rows look straight without any effort. */
    private fun line(value: Float, across: Boolean, but: Slot?): Float = slots
        .filter { it !== but && !it.dock && at(it) !is Content.Widget && (!it.loose || taken(it)) }
        .map { if (across) it.x else it.y }.minByOrNull { abs(it - value) }?.takeIf { abs(it - value) < LEVEL } ?: value

    /** The point nearest to [x], [y] where something of this shape has room, or null if there is none near. */
    private fun room(shape: Box, x: Float, y: Float, but: Slot?): Pair<Float, Float>? {
        val lowX = EDGE - shape.left
        val highX = home.width - EDGE - shape.right
        val lowY = TOP - shape.top
        val highY = bottom - shape.bottom
        if (highX < lowX || highY < lowY) return null
        val x0 = x.coerceIn(lowX, highX)
        val y0 = y.coerceIn(lowY, highY)
        if (isRoom(shape.moved(x0, y0), but)) return x0 to y0
        var step = STEP
        while (step < home.height) {
            var best: Pair<Float, Float>? = null
            var least = Float.MAX_VALUE
            for (i in 0 until TURNS) {
                val a = i * 2.0 * Math.PI / TURNS
                val px = (x0 + step * cos(a).toFloat()).coerceIn(lowX, highX)
                val py = (y0 + step * sin(a).toFloat()).coerceIn(lowY, highY)
                val far = hypot(px - x, py - y)
                if (far < least && isRoom(shape.moved(px, py), but)) {
                    best = px to py
                    least = far
                }
            }
            if (best != null) return best
            step += STEP
        }
        return null
    }

    fun box(slot: Slot, wide: Int, tall: Int): Box {
        if (slot.loose) {
            val g = main()
            return Box(slot.x, slot.y, slot.x + g.cell * wide - 2 * SIDE, slot.y + g.rowHeight * tall - 2 * ABOVE)
        }
        val g = home.grid(slot)
        // An icon and its name fill the cell together, and the icon is above the middle.
        val left = g.x + g.cell * slot.column
        val top = slot.y + (if (g.labels) 11f else 0f) - g.rowHeight / 2f
        return Box(left + SIDE, top + ABOVE, left + g.cell * wide - SIDE, top + g.rowHeight * tall - ABOVE)
    }

    /** How many places something needs that wants to be this large, on the biggest block of places here. */
    fun size(width: Float, height: Float): Pair<Int, Int> {
        val g = main()
        return ceil((width + 2 * SIDE) / g.cell).toInt().coerceIn(1, g.columns) to
            ceil((height + 2 * ABOVE) / g.rowHeight).toInt().coerceIn(1, g.rows)
    }

    private fun main(): Grid = home.slots(page).filter { !it.dock }.map { home.grid(it) }.distinct().maxByOrNull { it.columns * it.rows } ?: home.more

    companion object {
        const val SIDE = 6f
        const val ABOVE = 5f

        /** Free space to the sides and to the status bar. */
        private const val EDGE = 3f
        private const val TOP = 34f

        /** This close to one of the theme's places, something goes right into it. */
        private const val MAGNET = 13f
        private const val LEVEL = 5f
        private const val STEP = 4f
        private const val TURNS = 48

        /** Everything on a page that was put somewhere by hand, as places. It never reaches past the edges of this theme's pages. */
        fun loose(home: Home, page: Int, places: Places, radius: Float): List<Slot> = places.loose(page).map { (name, spot) ->
            val content = places.at(name)
            val low = minOf(home.split, home.height - 24f)
            var x = spot.x * home.width
            var y = spot.y * home.height
            if (content !is Content.Widget) {
                x = x.coerceIn(radius, home.width - radius)
                y = y.coerceIn(radius, maxOf(radius, low - radius - 23f))
            } else {
                y = y.coerceIn(0f, maxOf(0f, low - 40f))
            }
            Slot(
                app = name, icon = null, label = null, rgb = Theme.CLEAR, x = x, y = y, showLabel = home.more.labels,
                group = Home.LOOSE, outline = spot.outline
            )
        }
    }
}

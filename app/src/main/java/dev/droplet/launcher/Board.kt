package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * One home page as rows and columns: which places are taken and which are free.
 * It knows nothing about Android, so it can be tested alone. Lengths are in the design's own units.
 */
class Board(private val home: Home, val page: Int, private val at: (Slot) -> Content, private val taken: (Slot) -> Boolean) {

    /** Something that covers more than one place. */
    class Block(val slot: Slot, val id: Int, val wide: Int, val tall: Int)

    /** A rectangle on the page. */
    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    val slots: List<Slot> = home.slots(page)
    private val byPlace = slots.filter { !it.dock }.associateBy { Triple(it.group, it.column, it.row) }

    /** The widgets, as large as they were left, or smaller where icons need the room. */
    val blocks: List<Block>

    /** The place of the widget that covers each place. */
    private val covered = HashMap<Slot, Slot>()

    init {
        val found = ArrayList<Block>()
        for (slot in slots) {
            val w = at(slot) as? Content.Widget ?: continue
            if (slot.dock || slot in covered) continue
            val (wide, tall) = largest(slot, w.wide, w.tall)
            found.add(Block(slot, w.id, wide, tall))
            for (s in area(slot, wide, tall)!!) covered[s] = slot
        }
        blocks = found
    }

    /** Places that something new can go to. */
    val free: List<Slot> = slots.filter { isFree(it, null) }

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
        return at(slot) !is Content.Widget && !taken(slot)
    }

    private fun area(from: Slot, wide: Int, tall: Int): List<Slot>? {
        val out = ArrayList<Slot>(wide * tall)
        for (r in 0 until tall) for (c in 0 until wide) {
            out.add(byPlace[Triple(from.group, from.column + c, from.row + r)] ?: return null)
        }
        return out
    }

    /** True if something this large fits at [from]. What lies there now as [but] does not count. */
    fun fits(from: Slot, wide: Int, tall: Int, but: Slot? = null): Boolean =
        !from.dock && area(from, wide, tall)?.all { it === but || isFree(it, but) } == true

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
        val g = home.grid(own)
        val first = slots.filter { it.group == own.group }.minByOrNull { box(it, 1, 1).let { b -> abs(b.left - left) + abs(b.top - top) } } ?: return null
        val wide = ((right - box(first, 1, 1).left + 2 * SIDE) / g.cell).roundToInt().coerceAtLeast(1)
        val tall = ((bottom - box(first, 1, 1).top + 2 * ABOVE) / g.rowHeight).roundToInt().coerceAtLeast(1)
        return if (fits(first, wide, tall, own)) Block(first, 0, wide, tall) else null
    }

    fun box(slot: Slot, wide: Int, tall: Int): Box {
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

    private fun main(): Grid = slots.filter { !it.dock }.map { home.grid(it) }.distinct().maxByOrNull { it.columns * it.rows } ?: home.more

    companion object {
        const val SIDE = 6f
        const val ABOVE = 5f
    }
}

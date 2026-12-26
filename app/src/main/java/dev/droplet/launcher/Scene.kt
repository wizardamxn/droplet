package dev.droplet.launcher

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An icon ready to show: its place in the theme, its name, its picture's place on the icon sheet,
 * its colour, the apps whose notifications it counts, and the picture itself with a name that tells it from others.
 */
class HomeIcon(
    val slot: Slot,
    val label: String,
    val cell: Int,
    val rgb: FloatArray = slot.rgb,
    val packages: Set<String> = emptySet(),
    val key: String = "",
    val picture: Any? = null
)

/** One liquid icon and the springs that move it. */
class Droplet(val icon: HomeIcon, val index: Int, val shape: FloatArray) {
    var homeX = 0f
    var homeY = 0f
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f
    var radius = 0f

    // Stretch, stored as a direction-free pair: positive ex is wide, negative is tall, ey is diagonal.
    var ex = 0f
    var ey = 0f
    var evx = 0f
    var evy = 0f

    var press = 0f
    var pressV = 0f
    var held = false
    var pullX = 0f
    var pullY = 0f

    // The area this droplet and its shadow can touch: left, top, right, bottom.
    val box = FloatArray(4)
    var reach = 0f

    /** Not on this page at the moment, because it is being carried over another one. */
    var hidden = false

    val awayFromHome: Boolean
        get() = held || hidden || (x - homeX) * (x - homeX) + (y - homeY) * (y - homeY) > 49f
}

/**
 * Layout, touch and motion. It knows nothing about Android or OpenGL,
 * so it can run and be tested on its own. All lengths are in dp. [home] has the places and the pool.
 */
class Scene(val theme: Theme, icons: List<HomeIcon>, private val home: Home = theme.home) {

    companion object {
        /** One more than the theme's places: a droplet that visits from another page or from the app list. */
        const val MAX = Theme.MAX_ICONS + 1

        /** The visitor's picture has the last place on the icon sheet. */
        const val GUEST_CELL = 63
        const val TILE = 32f
        const val PER_TILE = 8
        const val FLOATS_PER_VERTEX = 11
        private const val LONGEST_STEP = 1f / 170f
        private const val WOBBLE_DAMPING = 8.6f
        private const val MAX_SWAY = 11f

        /** The surface can rise this far above its place. */
        private const val SPLASH = 40f
    }

    var width = 0f
        private set
    var height = 0f
        private set

    val droplets: List<Droplet> = icons.mapIndexed { i, icon ->
        Droplet(icon, i, theme.outlines[(number(icon.slot) * 2) % theme.outlines.size])
    }

    /** The outline depends on the place, so the dock looks the same on every page. */
    private fun number(slot: Slot): Int {
        if (slot.outline >= 0) return slot.outline
        val i = home.slots.indexOf(slot)
        return if (i >= 0) i else slot.row * home.more.columns + slot.column
    }

    /** A number that gives something else the same outline as this droplet. */
    fun outline(d: Droplet): Int {
        val n = theme.outlines.size
        return (0 until n).firstOrNull { theme.outlines[it * 2 % n] === d.shape } ?: 0
    }

    /** A droplet that is carried over this page and has no place on it yet. */
    @Volatile var guest: Droplet? = null
        private set

    /** The droplets of the page and the guest. */
    private var crowd: List<Droplet> = droplets

    /** Lets a droplet from somewhere else follow the finger on this page. Its picture has to be on the sheet already. */
    fun invite(key: String, rgb: FloatArray, x: Float, y: Float): Droplet {
        dismiss()
        val slot = Slot("", null, null, rgb, 0f, 0f, false)
        val d = Droplet(HomeIcon(slot, "", GUEST_CELL, rgb, key = key), droplets.size, theme.outlines[(droplets.size * 2) % theme.outlines.size])
        d.radius = theme.radius * min(width / home.width, height / home.height)
        d.x = x
        d.y = y
        d.homeX = x
        d.homeY = y
        d.pullX = x
        d.pullY = y
        d.held = true
        d.press = 1f
        // Whatever the last guest left behind does not count.
        blob.fill(Float.NaN, d.index * 4, d.index * 4 + 4)
        guest = d
        crowd = droplets + d
        grabbed = d
        fingerDX = 0f
        fingerDY = 0f
        active = true
        return d
    }

    fun dismiss() {
        val d = guest ?: return
        if (grabbed === d) grabbed = null
        guest = null
        crowd = droplets
        // Draw the place it leaves once more.
        repaint(d.box)
        active = true
    }

    /** An area that has to be drawn again although nothing in it moves. */
    private var waiting: FloatArray? = null

    private fun repaint(box: FloatArray) {
        val w = waiting
        waiting = if (w == null) box.copyOf()
        else floatArrayOf(min(w[0], box[0]), min(w[1], box[1]), max(w[2], box[2]), max(w[3], box[3]))
    }

    /** Takes a droplet off the page, or brings it back under the finger. */
    fun hide(d: Droplet, away: Boolean) {
        d.hidden = away
        if (away) {
            if (grabbed === d) grabbed = null
            d.held = false
            repaint(d.box)
        }
        active = true
    }

    fun carryOn(d: Droplet, x: Float, y: Float) {
        d.hidden = false
        d.held = true
        d.x = x
        d.y = y
        d.vx = 0f
        d.vy = 0f
        d.pullX = x
        d.pullY = y
        grabbed = d
        fingerDX = 0f
        fingerDY = 0f
        active = true
    }

    /** Lets go of a droplet, which from now on lives somewhere else on the page. */
    fun moveHome(d: Droplet, x: Float, y: Float) {
        d.homeX = x
        d.homeY = y
        d.held = false
        if (grabbed === d) grabbed = null
        target = null
        active = true
    }

    /** Takes over where the droplets of the page before were, so that they flow to their new places. */
    fun continueFrom(old: Scene) {
        val from = ArrayList(old.crowd.filter { !it.hidden && it.icon.key.isNotEmpty() })
        for (d in droplets) {
            val o = from.filter { it.icon.key == d.icon.key }.minByOrNull { length(it.x - d.homeX, it.y - d.homeY) } ?: continue
            from.remove(o)
            d.x = o.x
            d.y = o.y
            d.vx = o.vx
            d.vy = o.vy
            d.ex = o.ex
            d.ey = o.ey
            d.press = o.press
        }
        active = true
    }

    /** How far past its edge a droplet can change the picture: its shadow, plus the pull of joining. */
    private val reach = 22f + theme.glass.merge * 0.1f

    // Ready to hand to the shader.
    val blob = FloatArray(MAX * 4)
    val warp = FloatArray(MAX * 4)
    val shape = FloatArray(MAX * 4)
    val color = FloatArray(MAX * 4)
    val pool = FloatArray(4)
    val wave = FloatArray(4)
    var vertices = FloatArray(0)
        private set
    /** All changed tiles, and how many of those come first and cannot show the pool. */
    var vertexCount = 0
        private set
    var plainVertices = 0
        private set

    // The rectangle around every changed tile.
    var dirtyLeft = 0f
        private set
    var dirtyTop = 0f
        private set
    var dirtyRight = 0f
        private set
    var dirtyBottom = 0f
        private set

    /** Share of the screen drawn again in this frame, from 0 to 1. */
    var redrawn = 0f
        private set

    private var grabbed: Droplet? = null
    private var fingerDX = 0f
    private var fingerDY = 0f
    // Water that was hit: how strongly, how high the rings are, and how far they have run.
    private var waveSource = 0f
    private var waveHeight = 0f
    private var wavePhase = 0f

    /** How far the water leans to one side: up on the right by this much, and down on the left. */
    var sway = 0f
        private set
    private var swayV = 0f
    private var swayGoal = 0f

    /** Tips the water, because the phone or the pages move. Zero is level. */
    fun tip(goal: Float) {
        if (abs(goal - swayGoal) < 0.05f && (goal != 0f || swayGoal == 0f)) return
        swayGoal = goal.coerceIn(-MAX_SWAY, MAX_SWAY)
        if (pool[1] > 0f || pool[0] < height) active = true
    }

    /** The water in the dock is the same on every page, so it keeps moving when the page changes. */
    fun takeWater(old: Scene) {
        if (old === this) return
        wave[0] = old.wave[0]
        waveSource = old.waveSource
        waveHeight = old.waveHeight
        wavePhase = old.wavePhase
        sway = old.sway
        swayV = old.swayV
        swayGoal = old.swayGoal
        active = true
    }

    /** How much higher the water is than at rest. */
    private fun lift(x: Float): Float {
        var up = sway * (x * 2f / width - 1f)
        if (waveHeight != 0f) {
            val from = x - wave[0]
            up += waveHeight * exp(-abs(from) / wave[3]) * cos(sqrt(from * from + 324f) * 0.075f - wavePhase)
        }
        return up
    }
    private var demoTime = -1f
    private var demoDroplets = 3

    private var cols = 0
    private var rows = 0
    private var dirty = BooleanArray(0)
    private var everything = true
    private var cursor = 0
    private val waveBox = FloatArray(4)
    private var shownSway = 0f
    private val near = FloatArray(PER_TILE)
    private val gap = FloatArray(PER_TILE)
    private val held = IntArray(MAX)
    private var heldCount = 0

    var active = true
        private set
    val demoRunning: Boolean get() = demoTime >= 0f

    fun resize(w: Float, h: Float) {
        dismiss()
        width = w
        height = h
        val sx = w / home.width
        val sy = h / home.height
        val scale = min(sx, sy)
        for (d in droplets) {
            d.radius = theme.radius * scale
            d.homeX = d.icon.slot.x * sx
            d.homeY = d.icon.slot.y * sy
            d.x = d.homeX
            d.y = d.homeY
            d.vx = 0f
            d.vy = 0f
        }
        val p = home.pool
        // Without a pool, its surface sits far below the screen.
        pool[0] = if (p != null) p.y * sy else h + 1000f
        pool[1] = if (p != null) p.bump * scale else 0f
        pool[2] = if (p != null) p.bumpX * sx else 0f
        pool[3] = if (p != null) p.bumpWidth * scale else 40f
        wave[0] = w / 2f
        wave[3] = 90f
        cols = ceil(w / TILE).toInt()
        rows = ceil(h / TILE).toInt()
        dirty = BooleanArray(cols * rows)
        repaintAll()
        pack()
        repaintAll()
    }

    // ---- touch ----

    /** A droplet that lights up because another one is being held over it. */
    var target: Droplet? = null
        set(value) {
            field = value
            active = true
        }

    /** The other droplet whose place is under the held one, if any. */
    fun droppedOn(d: Droplet): Droplet? = droplets
        .filter { it !== d && !it.hidden }
        .minByOrNull { length(it.homeX - d.x, it.homeY - d.y) }
        ?.takeIf { length(it.homeX - d.x, it.homeY - d.y) < it.radius * 0.8f }

    /** Picks up the droplet under the finger and returns it, or null if there is none. */
    fun touchDown(x: Float, y: Float): Droplet? {
        if (demoRunning) return null
        val d = droplets.filter { !it.hidden }.minByOrNull { length(it.x - x, it.y - y) }
        if (d != null && length(d.x - x, d.y - y) < d.radius + 8f) {
            grabbed = d
            d.held = true
            fingerDX = d.x - x
            fingerDY = d.y - y
            d.pullX = d.x
            d.pullY = d.y
            // Glass gives way at once, before anything else happens.
            d.evx += 2.6f
            d.evy += (if (x > d.x == y > d.y) 1.2f else -1.2f)
            active = true
            return d
        }
        if (y > pool[0] - 10f) splash(x, 9f)
        return null
    }

    fun touchMove(x: Float, y: Float) {
        val d = grabbed ?: return
        d.pullX = x + fingerDX
        d.pullY = y + fingerDY
        active = true
    }

    fun touchUp() {
        val d = grabbed ?: return
        grabbed = null
        target = null
        d.held = false
        if (!d.awayFromHome) {
            // A tap: give it a jelly kick.
            d.evx += 5.5f
            d.evy += 2.0f
        }
        if (d.y > pool[0] - 20f) splash(d.x, 11f)
        active = true
    }

    private fun splash(x: Float, size: Float) {
        wave[0] = x
        waveSource = size
        waveHeight = 0f
        wavePhase = 0f
        active = true
    }

    // ---- speed test: droplets sweep through the rest without stopping ----

    fun startDemo(count: Int) {
        touchUp()
        for (d in droplets) d.held = false
        demoDroplets = count
        demoTime = 0f
        active = true
    }

    fun stopDemo() {
        demoTime = -1f
        for (d in droplets) d.held = false
        active = true
    }

    private fun moveDemo(dt: Float) {
        demoTime += dt
        for (j in 0 until demoDroplets) {
            if (droplets.isEmpty()) return
            val d = droplets[(j * 7 + 5) % droplets.size]
            d.held = true
            d.pullX = width * (0.5f + 0.38f * sin(demoTime * (1.9f + 0.3f * j) + j * 2.1f))
            d.pullY = height * (0.56f + 0.27f * cos(demoTime * (1.5f - 0.2f * j) + j * 1.4f))
        }
        if (demoDroplets > 1 && abs(sin(demoTime * 1.3f)) < 0.02f) splash(width * 0.5f, 10f)
    }

    // ---- motion ----

    fun advance(seconds: Float) {
        vertexCount = 0
        plainVertices = 0
        redrawn = 0f
        if (!active || width == 0f) return
        // Equal steps that add up to exactly this frame, so motion never stutters.
        val time = min(seconds, 0.05f)
        val steps = ceil(time / LONGEST_STEP).toInt().coerceAtLeast(1)
        for (i in 0 until steps) step(time / steps)
        pack()
    }

    private fun step(dt: Float) {
        if (demoRunning) moveDemo(dt)
        var energy = 0f
        heldCount = 0
        for (i in crowd.indices) if (crowd[i].held) held[heldCount++] = i
        for (i in crowd.indices) {
            val d = crowd[i]
            if (d.hidden) {
                // It waits at home, so it is there when it comes back.
                d.x = d.homeX; d.y = d.homeY; d.vx = 0f; d.vy = 0f
                continue
            }
            var tx = d.homeX
            var ty = d.homeY
            // The icons in the dock float.
            if (d.icon.slot.dock && (sway != 0f || waveHeight != 0f)) ty -= 0.42f * lift(d.homeX)
            var k = 190f
            var damping = 0.50f
            if (d.held) {
                tx = d.pullX
                ty = d.pullY
                k = 1100f
                damping = 0.82f
            } else {
                // Surface tension: droplets lean towards one passing close by.
                for (h in 0 until heldCount) {
                    val o = crowd[held[h]]
                    val dx = o.x - d.homeX
                    val dy = o.y - d.homeY
                    val square = dx * dx + dy * dy
                    if (square > 1f && square < 12100f) {
                        val dist = sqrt(square)
                        val lean = 9f * (1f - dist / 110f)
                        tx += dx / dist * lean
                        ty += dy / dist * lean
                    }
                }
                if (d !== target && resting(d, tx, ty)) {
                    d.x = tx; d.y = ty; d.vx = 0f; d.vy = 0f
                    d.ex = 0f; d.ey = 0f; d.evx = 0f; d.evy = 0f; d.press = 0f; d.pressV = 0f
                    continue
                }
            }
            val c = 2f * sqrt(k) * damping
            d.vx += (k * (tx - d.x) - c * d.vx) * dt
            d.vy += (k * (ty - d.y) - c * d.vy) * dt
            d.x += d.vx * dt
            d.y += d.vy * dt

            val speed = length(d.vx, d.vy)
            val stretch = min(speed / 3200f, 0.27f)
            var gx = 0f
            var gy = 0f
            if (speed > 1f) {
                val ux = d.vx / speed
                val uy = d.vy / speed
                gx = stretch * (ux * ux - uy * uy)
                gy = stretch * 2f * ux * uy
            }
            d.evx += (460f * (gx - d.ex) - WOBBLE_DAMPING * d.evx) * dt
            d.evy += (460f * (gy - d.ey) - WOBBLE_DAMPING * d.evy) * dt
            d.ex = (d.ex + d.evx * dt).coerceIn(-0.36f, 0.36f)
            d.ey = (d.ey + d.evy * dt).coerceIn(-0.36f, 0.36f)

            val goal = if (d.held || d === target) 1f else 0f
            d.pressV += (520f * (goal - d.press) - 26f * d.pressV) * dt
            d.press += d.pressV * dt
            energy = 10f
        }
        if (waveSource > 0f || waveHeight != 0f) {
            waveSource -= waveSource * 2.7f * dt
            waveHeight += (waveSource - waveHeight) * 16f * dt
            wavePhase += 15f * dt
            if (waveSource < 0.3f) {
                waveSource = 0f
                waveHeight = 0f
            }
            energy = 10f
        }
        if (sway != swayGoal || swayV != 0f) {
            swayV += (105f * (swayGoal - sway) - 2.9f * swayV) * dt
            sway += swayV * dt
            if (abs(swayGoal - sway) < 0.12f && abs(swayV) < 1.2f) {
                sway = swayGoal
                swayV = 0f
            }
            energy = 10f
        }
        if (energy == 0f && !demoRunning && grabbed == null) active = false
    }

    /** Slow and close enough to its place that stopping cannot be seen. */
    private fun resting(d: Droplet, tx: Float, ty: Float): Boolean =
        abs(tx - d.x) + abs(ty - d.y) < 0.15f &&
            abs(d.vx) + abs(d.vy) < 1.5f &&
            abs(d.ex) + abs(d.ey) < 0.004f &&
            abs(d.evx) + abs(d.evy) < 0.05f &&
            abs(d.press) < 0.004f && abs(d.pressV) < 0.12f

    // ---- packing for the shader ----

    /** Call when everything must be drawn again, for example after a quality change. */
    fun repaintAll() {
        everything = true
        active = true
    }

    /**
     * Lists only the tiles whose picture changed. The renderer keeps the rest from the frame before,
     * so dragging one droplet costs a small patch of the screen instead of all of it.
     */
    private fun pack() {
        val all = everything
        everything = false
        if (all) dirty.fill(true, 0, cols * rows) else dirty.fill(false, 0, cols * rows)

        waiting?.let { markBox(it) }
        waiting = null
        for (d in crowd) {
            val o = d.index * 4
            val det = 1f / (1f - d.ex * d.ex - d.ey * d.ey)
            val changed = put(blob, o, d.x) or
                put(blob, o + 1, d.y) or
                put(blob, o + 2, d.radius * (1f + 0.10f * d.press)) or
                put(warp, o, (1f - d.ex) * det) or
                put(warp, o + 1, -d.ey * det) or
                put(warp, o + 2, -d.ey * det) or
                put(warp, o + 3, (1f + d.ex) * det) or
                put(color, o + 3, d.press.coerceIn(0f, 1f))
            if (!changed && !all) continue
            blob[o + 3] = d.icon.cell.toFloat()
            d.shape.copyInto(shape, o)
            d.icon.rgb.copyInto(color, o)
            markBox(d.box)
            val size = blob[o + 2] * 1.11f * (1f + length(d.ex, d.ey))
            d.reach = size
            d.box[0] = d.x - size - reach
            d.box[1] = d.y - size - reach
            d.box[2] = d.x + size + reach
            d.box[3] = d.y + size + reach
            markBox(d.box)
        }

        val leans = shownSway != sway
        val moved = wave[1] != waveHeight || waveHeight != 0f && wave[2] != wavePhase
        shownSway = sway
        wave[1] = waveHeight
        wave[2] = wavePhase
        if (moved || leans) {
            markBox(waveBox)
            // Leaning moves the whole surface, and rings only reach so far.
            val far = if (leans) width else 4.5f * wave[3]
            waveBox[0] = wave[0] - far
            waveBox[1] = pool[0] - pool[1] - SPLASH
            waveBox[2] = wave[0] + far
            waveBox[3] = pool[0] + 62f
            markBox(waveBox)
        }
        writeTiles()
    }

    private fun put(into: FloatArray, at: Int, value: Float): Boolean {
        if (into[at] == value) return false
        into[at] = value
        return true
    }

    private fun markBox(box: FloatArray) {
        val c0 = max((box[0] / TILE).toInt(), 0)
        val r0 = max((box[1] / TILE).toInt(), 0)
        val c1 = min((box[2] / TILE).toInt(), cols - 1)
        val r1 = min((box[3] / TILE).toInt(), rows - 1)
        if (box[2] < 0f || box[3] < 0f) return
        for (r in r0..r1) for (c in c0..c1) dirty[r * cols + c] = true
    }

    /** Writes the changed tiles: first those that cannot show the pool, then those that can. */
    private fun writeTiles() {
        val need = cols * rows * 6 * FLOATS_PER_VERTEX
        if (vertices.size != need) vertices = FloatArray(need)
        cursor = 0
        dirtyLeft = width
        dirtyTop = height
        dirtyRight = 0f
        dirtyBottom = 0f
        for (pass in 0..1) {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (dirty[r * cols + c] && poolTile(c, r) == (pass == 1)) writeTile(c, r)
                }
            }
            if (pass == 0) plainVertices = cursor / FLOATS_PER_VERTEX
        }
        vertexCount = cursor / FLOATS_PER_VERTEX
        redrawn = vertexCount / 6f / (cols * rows)
    }

    private var areas = FloatArray(0)

    /**
     * Splits the screen into what can show glass or a shadow and what is only wallpaper, as rectangles of
     * left, top, right, bottom. First come [glassAreas] rectangles with glass, then [plainAreas] without.
     */
    fun split(): FloatArray {
        if (areas.size != cols * rows * 4) areas = FloatArray(cols * rows * 4)
        var at = 0
        for (glassy in booleanArrayOf(true, false)) {
            for (r in 0 until rows) {
                var c = 0
                while (c < cols) {
                    if (glassy(c, r) != glassy) {
                        c++
                        continue
                    }
                    val first = c
                    while (c < cols && glassy(c, r) == glassy) c++
                    areas[at++] = first * TILE
                    areas[at++] = r * TILE
                    areas[at++] = min(c * TILE, width)
                    areas[at++] = min((r + 1) * TILE, height)
                }
            }
            if (glassy) glassAreas = at / 4
        }
        plainAreas = at / 4 - glassAreas
        return areas
    }

    var glassAreas = 0
        private set
    var plainAreas = 0
        private set

    private fun glassy(c: Int, r: Int): Boolean {
        if (poolTile(c, r)) return true
        val x0 = c * TILE
        val y0 = r * TILE
        for (d in crowd) {
            if (!d.hidden && d.box[0] <= x0 + TILE && d.box[2] >= x0 && d.box[1] <= y0 + TILE && d.box[3] >= y0) return true
        }
        return false
    }

    private fun poolTile(c: Int, r: Int): Boolean {
        val bottom = (r + 1) * TILE
        if (bottom > pool[0] - SPLASH) return true
        val x0 = c * TILE
        val nearBump = x0 < pool[2] + 2f * pool[3] && x0 + TILE > pool[2] - 2f * pool[3]
        return nearBump && bottom > pool[0] - pool[1] - SPLASH
    }

    private fun writeTile(c: Int, r: Int) {
        val x0 = c * TILE
        val y0 = r * TILE
        val x1 = min(x0 + TILE, width)
        val y1 = min(y0 + TILE, height)
        dirtyLeft = min(dirtyLeft, x0)
        dirtyTop = min(dirtyTop, y0)
        dirtyRight = max(dirtyRight, x1)
        dirtyBottom = max(dirtyBottom, y1)
        var n = 0
        for (i in crowd.indices) {
            val d = crowd[i]
            if (d.hidden) continue
            if (d.box[0] > x1 || d.box[2] < x0 || d.box[1] > y1 || d.box[3] < y0) continue
            val dx = max(max(x0 - d.x, d.x - x1), 0f)
            val dy = max(max(y0 - d.y, d.y - y1), 0f)
            val g = length(dx, dy) - d.reach
            if (g >= reach) continue
            if (n < PER_TILE) {
                near[n] = i.toFloat()
                gap[n] = g
                n++
            } else {
                // Full: drop the farthest one, keeping the rest in order.
                var far = 0
                for (k in 1 until PER_TILE) if (gap[k] > gap[far]) far = k
                if (g < gap[far]) {
                    for (k in far until PER_TILE - 1) { near[k] = near[k + 1]; gap[k] = gap[k + 1] }
                    near[PER_TILE - 1] = i.toFloat()
                    gap[PER_TILE - 1] = g
                }
            }
        }
        var v = cursor
        for (corner in 0 until 6) {
            vertices[v++] = if (corner == 0 || corner == 2 || corner == 3) x0 else x1
            vertices[v++] = if (corner == 0 || corner == 1 || corner == 4) y0 else y1
            for (k in 0 until PER_TILE) vertices[v++] = if (k < n) near[k] else 0f
            vertices[v++] = n.toFloat()
        }
        cursor = v
    }

    private fun length(x: Float, y: Float): Float = sqrt(x * x + y * y)
}

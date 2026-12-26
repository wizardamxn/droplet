package dev.droplet.launcher

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Light under a finger. It starts small, spreads while the finger stays, and runs out when it leaves. In dp. */
class Glow {
    var x = 0f
        private set
    var y = 0f
        private set
    private val spread = Spring(70f, 1f)
    private val rising = Spring(420f, 1f)
    private val fading = Spring(46f, 1f)
    private var held = false
    private var shownX = 0f
    private var shownY = 0f

    /** How far it reaches. */
    val reach: Float get() = spread.value

    /** From 0 to 1. */
    var strength = 0f
        private set

    fun press(x: Float, y: Float) {
        this.x = x
        this.y = y
        held = true
        spread.jump(16f)
        spread.goal = REACH
        rising.jump(strength)
        rising.goal = 1f
    }

    fun move(x: Float, y: Float) {
        if (!held) return
        this.x = x
        this.y = y
    }

    fun letGo() {
        if (!held) return
        held = false
        spread.goal = REACH * 2.1f
        // Even the shortest tap is seen.
        fading.jump(maxOf(strength, 0.5f))
        fading.goal = 0f
    }

    /** Moves on. Returns true while the picture still changes. */
    fun advance(ms: Float): Boolean {
        if (!held && strength == 0f && fading.value == 0f) return false
        var busy = spread.advance(ms, 0.4f)
        if (held) {
            if (rising.advance(ms, 0.01f)) busy = true
            strength = rising.value.coerceIn(0f, 1f)
        } else {
            fading.advance(ms, 0.012f)
            strength = fading.value.coerceIn(0f, 1f)
            busy = true
        }
        if (x != shownX || y != shownY) busy = true
        shownX = x
        shownY = y
        return busy
    }

    private companion object {
        const val REACH = 105f
    }
}

/**
 * The light that falls on the glass, and how the view inside the glass leans. All of it changes without drawing any
 * droplet again. It knows nothing about Android, so it can be tested alone. Lengths are in dp.
 *
 * The finger and the sensor are on one thread and the drawing on another, so every step is locked.
 */
class Light {

    private val glows = arrayOf(Glow(), Glow())
    private var newest = 0

    /** How much of the glass has formed: 0 is plain wallpaper, 1 is glass. It overshoots a little. */
    private val formed = Spring(150f, 0.56f).apply { jump(1f) }
    private val leanX = Spring(88f, 0.24f)
    private val leanY = Spring(88f, 0.30f)
    private val turnX = Spring(120f, 1f)
    private val turnY = Spring(120f, 1f)

    /** Milliseconds since the light began its way around the glass, or -1. */
    private var round = -1f
    private var pages = 0f
    private var tiltX = 0f
    private var tiltY = 0f

    /** Direction towards the light, its strength, and how much of the glass has formed. */
    val look = FloatArray(4)

    /** How far the view inside the glass is pushed aside. */
    val lean = FloatArray(2)

    /** For each of two glows: x, y, reach and strength. */
    val touch = FloatArray(8)

    /** True if something happened that no picture shows yet. */
    @Volatile var waiting = false
        private set

    /** How far the water in the dock should lean. */
    @Volatile var sway = 0f
        private set

    init {
        write()
    }

    @Synchronized fun press(x: Float, y: Float) {
        // The one before may still be running out.
        newest = 1 - newest
        glows[newest].press(x, y)
        waiting = true
    }

    @Synchronized fun move(x: Float, y: Float) {
        glows[newest].move(x, y)
        waiting = true
    }

    @Synchronized fun letGo() {
        glows[newest].letGo()
        waiting = true
    }

    /** You are back on the home screen: the light travels around all the glass once. [from] is how much glass is there already. */
    @Synchronized fun arrive(from: Float) {
        round = 0f
        formed.value = from
        formed.speed = 0f
        formed.goal = 1f
        waiting = true
    }

    /** The phone is held differently. Both go from -1 to 1, and 0 is how it is usually held. */
    @Synchronized fun tilt(x: Float, y: Float) {
        tiltX = x.coerceIn(-1f, 1f)
        tiltY = y.coerceIn(-1f, 1f)
        waiting = true
    }

    /** The home pages move, and their ends are this far behind. */
    @Synchronized fun push(by: Float) {
        pages = by
    }

    /** Moves on. Returns true while the picture still changes. */
    @Synchronized fun advance(ms: Float): Boolean {
        waiting = false
        var busy = false
        for (g in glows) if (g.advance(ms)) busy = true
        if (formed.advance(ms, 0.002f)) busy = true
        leanX.goal = tiltX * 9f - pages * 0.42f
        leanY.goal = tiltY * 7f
        turnX.goal = tiltX
        turnY.goal = tiltY
        for (s in arrayOf(leanX, leanY)) if (s.advance(ms, 0.05f)) busy = true
        for (s in arrayOf(turnX, turnY)) if (s.advance(ms, 0.004f)) busy = true
        sway = tiltX * 7f + pages * 0.40f
        if (round >= 0f) {
            round += ms
            if (round >= ROUND) round = -1f
            busy = true
        }
        write()
        return busy
    }

    private fun write() {
        var x = -0.45f + turnX.value * 1.25f
        var y = -0.893f + turnY.value * 0.9f
        var strength = 1f
        if (round >= 0f) {
            // Quick at first, and slower as it reaches its usual place.
            val part = 1f - round / ROUND
            val angle = -2f * PI.toFloat() * part * part * part
            val c = cos(angle)
            val s = sin(angle)
            val turned = x * c - y * s
            y = x * s + y * c
            x = turned
            strength += 0.85f * sin(PI.toFloat() * (1f - part))
        }
        val length = sqrt(x * x + y * y).coerceAtLeast(0.2f)
        look[0] = x / length
        look[1] = y / length
        look[2] = strength
        look[3] = formed.value.coerceAtLeast(0f)
        lean[0] = leanX.value
        lean[1] = leanY.value
        for ((i, g) in glows.withIndex()) {
            touch[i * 4] = g.x
            touch[i * 4 + 1] = g.y
            touch[i * 4 + 2] = g.reach
            touch[i * 4 + 3] = g.strength
        }
    }

    private companion object {
        const val ROUND = 950f
    }
}

/**
 * Turns the pull of gravity into a tilt. However you usually hold the phone counts as level, so it settles again
 * after a while, and small shaking of the hand does nothing. It knows nothing about Android.
 */
class Tilt {
    private var restX = 0f
    private var restY = 0f
    private var x = 0f
    private var y = 0f
    private var first = true

    /** What was reported last, from -1 to 1. */
    var shownX = 0f
        private set
    var shownY = 0f
        private set

    /** Gravity along the screen, in units of g, and the time since the last reading. True if the tilt is worth showing. */
    fun read(gx: Float, gy: Float, ms: Float): Boolean {
        if (first) {
            first = false
            restX = gx
            restY = gy
            x = gx
            y = gy
        }
        val soon = (ms / 70f).coerceIn(0f, 1f)
        x += (gx - x) * soon
        y += (gy - y) * soon
        val slowly = (ms / 3500f).coerceIn(0f, 1f)
        restX += (x - restX) * slowly
        restY += (y - restY) * slowly
        val nowX = ((x - restX) * STRONG).coerceIn(-1f, 1f)
        val nowY = ((y - restY) * STRONG).coerceIn(-1f, 1f)
        val far = maxOf(abs(nowX - shownX), abs(nowY - shownY))
        // Coming to rest has to be exact, and everything else only has to be noticeable.
        val level = maxOf(abs(nowX), abs(nowY)) < 0.03f && (shownX != 0f || shownY != 0f)
        if (far < 0.07f && !level) return false
        shownX = if (level) 0f else nowX
        shownY = if (level) 0f else nowY
        return true
    }

    fun forget() {
        first = true
        shownX = 0f
        shownY = 0f
    }

    private companion object {
        /** A quarter of a g to one side, about 15 degrees, is the most that shows. */
        const val STRONG = 3.8f
    }
}

package dev.droplet.launcher

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock

/** What lies behind a page, so that the glass on it can show that bent. Lengths are in dp on the screen. */
class Ground {
    /** A small blurred picture that covers the screen. Without one there is only the older, flat glass. */
    var soft: Bitmap? = null

    /** The colour over that picture, and how much of it covers the picture. */
    var shade = 0

    /** How much of the sharp wallpaper clear glass lets through. */
    var window = WINDOW

    /** How far the page is from its usual place while it moves, and how large it is drawn. */
    var x = 0f
    var y = 0f
    var zoom = 1f

    companion object {
        /** As in light.glsl, for the droplets in the app list. */
        const val WINDOW = 0.80f
    }
}

/**
 * Where on the screen something is being drawn, so that its glass bends the right part of the wallpaper.
 * Everything on a page is drawn on the main thread, one after the other, so there is only one of these.
 */
object Where {
    /** Null on phones older than Android 13, and if the glass is set to Flat. */
    var glass: LiveGlass? = null

    var x = 0f
    var y = 0f
    var zoom = 1f

    /** Runs [draw], whose 0,0 is at this place. */
    inline fun inside(dx: Float, dy: Float, draw: () -> Unit) {
        val x0 = x
        val y0 = y
        x += dx * zoom
        y += dy * zoom
        draw()
        x = x0
        y = y0
    }
}

/**
 * The glass of the home screen for everything that Android draws itself: the notification centre, folders, menus and
 * lists. Android can run a small program for every pixel since version 13, so only make one of these there.
 * Making one fails with an IllegalArgumentException if this phone does not understand the program.
 * [own] says that the program belongs to a theme. Then it also draws pages that are fully open, and the wallpaper of the
 * lock page, because neither has to look like glass.
 */
@TargetApi(33)
class LiveGlass(source: String, val own: Boolean = false) {

    private val shader = RuntimeShader(source)
    private val paint = Paint().apply { shader = this@LiveGlass.shader }

    /** The light on it. It is moved by the same finger and the same tilt as on the home screen. */
    val light = Light()

    /** The full effect also splits colours at the edges. */
    var full = true

    /** False if animations are turned off in the phone's settings. */
    var moves = true

    /** The blurred wallpaper, for pages that have no picture of their own. */
    var plain: Bitmap? = null
        private set
    private var wall: Bitmap? = null
    private var behind: Bitmap? = null
    private var wide = 1f
    private var high = 1f

    /** True while a page is drawn that can have this glass. */
    var on = false
        private set
    private var ground = Ground()
    private var theme: Theme? = null
    private var last = 0L
    private var busy = false

    private val box = FloatArray(4)
    private val across = FloatArray(4)
    private val down = FloatArray(4)
    private val tint = FloatArray(4)
    private val round = FloatArray(8)

    fun wallpaper(soft: Bitmap, sharp: Bitmap) {
        plain = soft
        wall = sharp
        shader.setInputShader("uWall", picture(sharp))
        // Something has to be there, even while nothing is written.
        if (written == null) shader.setInputShader("uShape", picture(soft))
    }

    private fun picture(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
    }

    /** The light travels around the glass once, while the glass forms. */
    fun arrive() {
        if (moves) light.arrive(0.35f)
    }

    /** Moves the light on, once for each picture, however many pieces of a page ask for it. */
    private fun step(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - last < 4) return busy
        busy = light.advance((now - last).coerceIn(1, 32).toFloat())
        last = now
        return busy
    }

    /**
     * Call before drawing a page, and [end] after it. [w] and [h] are the size of the screen in dp.
     * Returns true while the light still moves, so the page has to be drawn again.
     */
    fun begin(ground: Ground, theme: Theme, w: Float, h: Float, x: Float, y: Float): Boolean {
        val soft = ground.soft
        val sharp = wall
        if (soft == null || sharp == null) return false
        on = true
        this.ground = ground
        this.theme = theme
        if (soft !== behind) {
            behind = soft
            shader.setInputShader("uSoft", picture(soft))
        }
        wide = w
        high = h
        val moving = step()
        shader.setFloatUniform("uFit", sharp.width / w, sharp.height / h, soft.width / w, soft.height / h)
        val s = ground.shade
        shader.setFloatUniform("uShade", red(s), green(s), blue(s), (s ushr 24) / 255f)
        shader.setFloatUniform("uLight", light.look)
        val t = light.touch
        shader.setFloatUniform("uTouchA", t[0], t[1], t[2].coerceAtLeast(1f), t[3])
        shader.setFloatUniform("uTouchB", t[4], t[5], t[6].coerceAtLeast(1f), t[7])
        Where.x = ground.x + x * ground.zoom
        Where.y = ground.y + y * ground.zoom
        Where.zoom = ground.zoom
        return moving
    }

    private val nothing = Ground()

    /** As [begin], for something that lies on no page. What is behind it is taken to be the wallpaper under [shade]. */
    fun alone(theme: Theme, shade: Int, w: Float, h: Float, x: Float, y: Float): Boolean {
        nothing.soft = plain
        nothing.shade = shade
        nothing.window = 1f
        return begin(nothing, theme, w, h, x, y)
    }

    /** Draws a little glass once where nobody sees it, so Android has the program ready when the first page opens. */
    fun warm(c: Canvas, theme: Theme) {
        alone(theme, 0, 100f, 100f, 0f, 0f)
        if (!on) return
        droplet(c, 1f, 1f, 1f, theme.outlines[0], WHITE, 0.1f, 1f)
        end()
    }

    fun end() {
        on = false
        Where.x = 0f
        Where.y = 0f
        Where.zoom = 1f
    }

    private fun red(c: Int) = (c shr 16 and 255) / 255f
    private fun green(c: Int) = (c shr 8 and 255) / 255f
    private fun blue(c: Int) = (c and 255) / 255f

    /** Sets everything that all shapes share. */
    private fun prepare(kind: Float, window: Float, opacity: Float, gloss: Float, shadow: Float, bend: Float, edge: Float, vivid: Float) {
        val glass = theme!!.glass
        shader.setFloatUniform("uBox", box)
        shader.setFloatUniform("uAcross", across)
        shader.setFloatUniform("uDown", down)
        shader.setFloatUniform("uTint", tint)
        shader.setFloatUniform("uGlass", glass.bend * bend, if (full) glass.rainbow else 0f, edge, vivid)
        shader.setFloatUniform("uPlace", Where.x, Where.y, Where.zoom, density * Where.zoom)
        shader.setFloatUniform("uKind", kind, window, opacity, gloss)
        shader.setFloatUniform("uMore", light.lean[0], light.lean[1], shadow, 0f)
    }

    var density = 1f

    private fun colour(rgb: FloatArray, much: Float) {
        tint[0] = rgb[0]
        tint[1] = rgb[1]
        tint[2] = rgb[2]
        tint[3] = much
    }

    /** [much] is how strong the colour is in the middle, where the glass is thick. */
    fun droplet(c: Canvas, cx: Float, cy: Float, r: Float, outline: FloatArray, rgb: FloatArray, much: Float, opacity: Float) {
        box[0] = cx
        box[1] = cy
        box[2] = r
        box[3] = r
        outline.copyInto(across)
        colour(rgb, much)
        val glass = theme!!.glass
        // Smaller droplets bend less, so all of them look like the same kind of glass.
        val size = (r / 32f).coerceAtMost(1.15f)
        prepare(1f, ground.window, opacity, 0.36f, 0.34f, size, glass.edge * size, 0.22f)
        val room = r * 1.12f + SHADOW
        c.drawRect(cx - room, cy - room, cx + room, cy + room, paint)
    }

    /**
     * A card with corners as in Android's Path: two numbers for each, from the top left clockwise.
     * [window] is how much of the sharp wallpaper it lets through.
     */
    fun card(
        c: Canvas, left: Float, top: Float, right: Float, bottom: Float, corners: FloatArray, rgb: FloatArray, much: Float,
        window: Float = 0f, gloss: Float = 0.2f, shadow: Float = 0.24f, opacity: Float = 1f
    ) {
        frame(left, top, right, bottom, corners)
        colour(rgb, much)
        val edge = minOf(theme!!.glass.edge, (bottom - top) * 0.42f)
        prepare(0f, window * ground.window, opacity, gloss, shadow, edge / 26f, edge, 0.28f)
        c.drawRect(left - SHADOW, top - SHADOW, right + SHADOW, bottom + SHADOW, paint)
    }

    /** A tube of glass with something coloured in it, up to the place [level]. */
    fun tube(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, level: Float, lean: Float, ink: Int, solid: Float) {
        round.fill((bottom - top) / 2f)
        frame(left, top, right, bottom, round)
        colour(WHITE, 0.10f)
        val edge = (bottom - top) * 0.40f
        prepare(0f, ground.window * 0.35f, 1f, 0.16f, 0.24f, 0.8f, edge, 0.26f)
        shader.setFloatUniform("uMore", light.lean[0], light.lean[1], 0.24f, 1f)
        shader.setFloatUniform("uFill", level, lean, 7f, 0f)
        shader.setFloatUniform("uInk", red(ink), green(ink), blue(ink), solid)
        c.drawRect(left - SHADOW, top - SHADOW, right + SHADOW, bottom + SHADOW, paint)
    }

    /** An upright card with something coloured in it, from the bottom up to the height [level]. */
    fun column(
        c: Canvas, left: Float, top: Float, right: Float, bottom: Float, corners: FloatArray, level: Float, lean: Float, ink: Int, solid: Float
    ) {
        frame(left, top, right, bottom, corners)
        colour(WHITE, 0.10f)
        val edge = minOf(theme!!.glass.edge, (right - left) * 0.42f)
        prepare(0f, 0f, 1f, 0.16f, 0.24f, edge / 26f, edge, 0.26f)
        shader.setFloatUniform("uMore", light.lean[0], light.lean[1], 0.24f, 1f)
        shader.setFloatUniform("uFill", level, lean, 7f, 1f)
        shader.setFloatUniform("uInk", red(ink), green(ink), blue(ink), solid)
        c.drawRect(left - SHADOW, top - SHADOW, right + SHADOW, bottom + SHADOW, paint)
    }

    /** The page itself while it is pulled out, with an edge that bends the wallpaper. The canvas is in dp. */
    fun sheet(c: Canvas, side: Side, out: Float, bulge: Float, finger: Float, share: Float) {
        val clear = 1f - share * share * share
        box[0] = if (side == Side.BOTTOM) high - out else out
        box[1] = bulge
        box[2] = finger
        box[3] = when (side) { Side.LEFT -> 2f; Side.BOTTOM -> 1f; else -> 0f }
        colour(WHITE, 0f)
        prepare(2f, Ground.WINDOW * clear, 1f, 0f, 0f, clear, 24f, 0.22f)
        val room = out + maxOf(bulge, 0f) + 2f
        when (side) {
            Side.LEFT -> c.drawRect(0f, 0f, room, high, paint)
            Side.BOTTOM -> c.drawRect(0f, high - room, wide, high, paint)
            else -> c.drawRect(0f, 0f, wide, room, paint)
        }
    }

    /** A page that covers the screen, or the bare wallpaper as this material shows it. Only for a theme's [own] program. */
    fun cover(c: Canvas, wallpaper: Boolean) {
        box[0] = high + 60f
        box[1] = 0f
        box[2] = 0f
        box[3] = 0f
        colour(WHITE, 0f)
        prepare(2f, 0f, 1f, if (wallpaper) 1f else 0f, 0f, 0f, 24f, 0f)
        c.drawRect(0f, 0f, wide, high, paint)
    }

    /** Writing made of glass, with its top left corner at [x], [y]. */
    fun writing(c: Canvas, words: Relief, x: Float, y: Float, rgb: FloatArray, much: Float) {
        if (words !== written) {
            written = words
            shader.setInputShader("uShape", picture(words.picture))
        }
        box[0] = x
        box[1] = y
        box[2] = words.scale
        box[3] = words.height
        colour(rgb, much)
        prepare(3f, ground.window, 1f, 0.30f, 0.30f, 0.62f, 8.5f, 0.24f)
        c.drawRect(x, y, x + words.width, y + words.height, paint)
    }

    private var written: Relief? = null

    private fun frame(left: Float, top: Float, right: Float, bottom: Float, corners: FloatArray) {
        val w = right - left
        val h = bottom - top
        box[0] = (left + right) / 2f
        box[1] = (top + bottom) / 2f
        box[2] = w / 2f
        box[3] = h / 2f
        // Corners that do not fit become smaller together, just as Android does it.
        var fit = 1f
        fun check(a: Int, b: Int, room: Float) {
            val sum = corners[a] + corners[b]
            if (sum > room) fit = minOf(fit, room / sum)
        }
        check(0, 2, w)
        check(4, 6, w)
        check(1, 7, h)
        check(3, 5, h)
        for (i in 0..3) {
            across[i] = maxOf(corners[i * 2] * fit, 0.5f)
            down[i] = maxOf(corners[i * 2 + 1] * fit, 0.5f)
        }
    }

    companion object {
        /** How far a shadow can reach. */
        private const val SHADOW = 22f
        private val WHITE = floatArrayOf(1f, 1f, 1f)
    }
}

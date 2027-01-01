package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws glass cards, droplets, icons and text in a theme's style, for everything outside the home screen itself.
 * All lengths are in dp: scale the canvas by the screen density first.
 */
class GlassArt(val theme: Theme, private val density: Float, private val face: (weight: Int) -> Typeface) {

    private val faces = HashMap<Int, Typeface>()
    private val paths = HashMap<String, Path>()
    private val droplets = HashMap<String, Bitmap>()

    private val words = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val icons = Paint(picture).apply {
        if (theme.grey) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
    private val shape = Path()
    private val box = RectF()
    private val capsule = FloatArray(8)

    val textColor: Int get() = theme.textColor

    /** The live glass, if there is some for what is being drawn on [c]. */
    private fun live(c: Canvas) = Where.glass?.takeIf { it.on && c.isHardwareAccelerated }

    private val panelRgb = theme.panelColor.let {
        floatArrayOf((it shr 16 and 255) / 255f, (it shr 8 and 255) / 255f, (it and 255) / 255f)
    }

    /** Dark enough to read on a white droplet. */
    val inkColor: Int = theme.panelColor or (255 shl 24)

    // ---- text ----

    private fun prepare(size: Float, weight: Int) {
        words.textSize = size
        words.typeface = faces.getOrPut(weight) { face(weight) }
    }

    fun width(text: String, size: Float, weight: Int): Float {
        prepare(size, weight)
        return words.measureText(text)
    }

    /** Writes one line, shortened with "…" if it is wider than [room]. [y] is the baseline. */
    fun text(
        c: Canvas, text: String, x: Float, y: Float, size: Float, weight: Int,
        room: Float = 10_000f, align: Paint.Align = Paint.Align.LEFT, color: Int = textColor, shadow: Boolean = false
    ) {
        prepare(size, weight)
        words.color = color
        words.textAlign = align
        if (shadow) words.setShadowLayer(5f, 0f, 1f, theme.shadowColor)
        c.drawText(shorten(text, room), x, y, words)
        if (shadow) words.clearShadowLayer()
    }

    /** The font in a weight from 100 to 900. */
    fun faceOf(weight: Int): Typeface = faces.getOrPut(weight) { face(weight) }

    /**
     * Large glass writing, centred on [cx] with its line at [y]. Without live glass it is plain. A letter that was not
     * there before takes a moment, so this is for a few that come again and again, like those of a clock.
     */
    fun writing(c: Canvas, text: String, cx: Float, y: Float, size: Float, weight: Int) {
        val glass = live(c)
        if (glass == null) {
            text(c, text, cx, y, size, 300, align = Paint.Align.CENTER, shadow = true)
            return
        }
        val key = "$text $size $weight"
        val made = relief?.takeIf { reliefOf == key } ?: Relief.of(text.map { letter(it, size, weight) }).also {
            relief = it
            reliefOf = key
        }
        val rgb = floatArrayOf((textColor shr 16 and 255) / 255f, (textColor shr 8 and 255) / 255f, (textColor and 255) / 255f)
        glass.writing(c, made, cx - made.width / 2f, y - size * 0.80f - Relief.ROOM, rgb, 0.44f)
    }

    private var relief: Relief? = null
    private var reliefOf = ""
    private val letters = HashMap<String, Relief.Letter>()

    private fun letter(c: Char, size: Float, weight: Int) = letters.getOrPut("$c $size $weight") {
        Relief.letter(c.toString(), faceOf(weight), size, width(c.toString(), size, weight), size * 0.80f)
    }

    /** Works out letters for [writing] ahead of time. Slow, and not while anything else uses this. */
    fun prepare(text: String, size: Float, weight: Int) {
        for (c in text) letter(c, size, weight)
    }


    private fun shorten(text: String, room: Float): String {
        if (words.measureText(text) <= room) return text
        val fits = words.breakText(text, true, maxOf(room - words.measureText("…"), 0f), null)
        return text.take(fits).trimEnd() + "…"
    }

    /** Splits text into at most [most] lines. The last one is shortened if there is more. */
    fun lines(text: String, size: Float, weight: Int, room: Float, most: Int): List<String> {
        prepare(size, weight)
        val out = ArrayList<String>()
        for (part in text.split('\n')) {
            var rest = part.trim()
            if (rest.isEmpty()) continue
            while (rest.isNotEmpty()) {
                if (out.size == most - 1) {
                    val more = text.substring(text.indexOf(rest).coerceAtLeast(0)).replace('\n', ' ')
                    out.add(shorten(more, room))
                    return out
                }
                var fits = words.breakText(rest, true, room, null).coerceAtLeast(1)
                if (fits < rest.length) {
                    val space = rest.lastIndexOf(' ', fits)
                    if (space > 0) fits = space
                }
                out.add(rest.take(fits).trimEnd())
                rest = rest.substring(fits).trimStart()
            }
        }
        return out
    }

    // ---- icons ----

    /** Draws one of the theme's line drawings, centred on a point. */
    fun glyph(c: Canvas, name: String, cx: Float, cy: Float, size: Float, color: Int = textColor, thick: Float = 1.8f) {
        val path = paths.getOrPut(name) {
            Path().also { p ->
                SvgPath.read(theme.glyphs[name] ?: return, object : SvgPath.Sink {
                    override fun moveTo(x: Float, y: Float) = p.moveTo(x, y)
                    override fun lineTo(x: Float, y: Float) = p.lineTo(x, y)
                    override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) =
                        p.cubicTo(x1, y1, x2, y2, x, y)
                    override fun close() = p.close()
                })
            }
        }
        c.save()
        c.translate(cx - size / 2f, cy - size / 2f)
        c.scale(size / 24f, size / 24f)
        stroke.shader = null
        stroke.color = color
        stroke.strokeWidth = thick
        c.drawPath(path, stroke)
        c.restore()
    }

    /** Draws the icon of an app. */
    fun picture(c: Canvas, b: Bitmap, cx: Float, cy: Float, size: Float) {
        box.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        c.drawBitmap(b, null, box, icons)
    }

    /** Draws a picture cut to a droplet's outline. */
    fun pictureInDroplet(c: Canvas, b: Bitmap, cx: Float, cy: Float, r: Float, outline: Int) {
        c.save()
        c.translate(cx, cy)
        // Live glass shows its edge around the picture.
        val r = if (live(c) != null) r * 0.87f else r
        trace(outline, r)
        c.clipPath(shape)
        val side = r * 2.24f
        val scale = side / minOf(b.width, b.height)
        val w = b.width * scale
        val h = b.height * scale
        box.set(-w / 2f, -h / 2f, w / 2f, h / 2f)
        c.drawBitmap(b, null, box, picture)
        c.restore()
    }

    // ---- glass ----

    /** Puts the droplet outline around 0,0 into [shape]. It is the same outline that the glass shader uses. */
    private fun trace(outline: Int, r: Float) {
        val o = theme.outlines[outline % theme.outlines.size]
        shape.reset()
        for (i in 0 until 72) {
            val a = (i / 72.0 * 2 * PI).toFloat()
            val size = r * (1f + o[0] * cos(2 * a) + o[1] * sin(2 * a) + o[2] * cos(3 * a) + o[3] * sin(3 * a))
            if (i == 0) shape.moveTo(size * cos(a), size * sin(a)) else shape.lineTo(size * cos(a), size * sin(a))
        }
        shape.close()
    }

    /**
     * Draws an empty glass droplet. [solid] is how much of the colour covers what is behind it.
     * Without live glass each kind is drawn once and then reused, so a page full of them still scrolls smoothly.
     */
    fun droplet(c: Canvas, cx: Float, cy: Float, r: Float, outline: Int, rgb: FloatArray, solid: Float = 0.72f, opacity: Float = 1f) {
        val kind = outline % theme.outlines.size
        live(c)?.let {
            it.droplet(c, cx, cy, r, theme.outlines[kind], rgb, solid, opacity.coerceIn(0f, 1f))
            return
        }
        val key = "$kind ${(r * 4).toInt()} ${(solid * 100).toInt()} ${rgb.joinToString { (it * 255).toInt().toString() }}"
        val half = r * 1.12f + 16f
        val b = droplets.getOrPut(key) {
            val side = (half * 2 * density).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { made ->
                val on = Canvas(made)
                on.scale(side / (half * 2), side / (half * 2))
                on.translate(half, half)
                paintDroplet(on, r, kind, rgb, solid)
            }
        }
        box.set(cx - half, cy - half, cx + half, cy + half)
        picture.alpha = (opacity.coerceIn(0f, 1f) * 255).toInt()
        c.drawBitmap(b, null, box, picture)
        picture.alpha = 255
    }

    private fun paintDroplet(c: Canvas, r: Float, outline: Int, rgb: FloatArray, solid: Float) {
        trace(outline, r)
        val base = Color.rgb((rgb[0] * 255).toInt(), (rgb[1] * 255).toInt(), (rgb[2] * 255).toInt())
        fill.color = alpha(base, solid)
        fill.setShadowLayer(8f, 0f, 6f, Color.argb(105, 0, 14, 20))
        c.drawPath(shape, fill)
        fill.clearShadowLayer()
        // The light: a window reflection near the top left, and light pooling at the bottom.
        fill.color = Color.WHITE
        fill.shader = RadialGradient(
            -0.40f * r, -0.80f * r, 1.30f * r,
            intArrayOf(white(0.60f), white(0.24f), white(0f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(shape, fill)
        fill.shader = LinearGradient(
            0f, 0.25f * r, 0f, 1.05f * r, white(0f), white(0.24f), Shader.TileMode.CLAMP
        )
        c.drawPath(shape, fill)
        fill.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = 1.2f
        stroke.shader = LinearGradient(
            -0.5f * r, -r, 0.5f * r, r,
            intArrayOf(white(0.95f), white(0.30f), white(0.62f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(shape, stroke)
        stroke.shader = null
    }

    /** Draws a glass card. [kind] picks one of the theme's corner sets, so neighbours can differ. */
    fun card(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, kind: Int, strength: Float = 1f) {
        live(c)?.let {
            it.card(c, left, top, right, bottom, theme.panel.corners[kind % theme.panel.corners.size], WHITE, 0.13f * strength)
            return
        }
        box.set(left, top, right, bottom)
        shape.reset()
        shape.addRoundRect(box, theme.panel.corners[kind % theme.panel.corners.size], Path.Direction.CW)
        fill.color = Color.WHITE
        fill.shader = LinearGradient(
            left, top, left + (right - left) * 0.35f, bottom,
            intArrayOf(white(0.27f * strength), white(0.11f * strength), white(0.17f * strength)),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(shape, fill)
        fill.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = 1f
        stroke.shader = LinearGradient(
            left, top, left, bottom,
            intArrayOf(white(0.62f), white(0.14f), white(0.24f)), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(shape, stroke)
        stroke.shader = null
    }

    /** A thicker card for menus. [solid] is how much it hides of what is behind it, so words stay easy to read. */
    fun pane(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, solid: Float = 0.52f) {
        live(c)?.let {
            it.card(c, left, top, right, bottom, theme.panel.corners[0], panelRgb, solid * 0.8f, gloss = 0.24f, shadow = 0.42f)
            return
        }
        box.set(left, top, right, bottom)
        shape.reset()
        shape.addRoundRect(box, theme.panel.corners[0], Path.Direction.CW)
        fill.color = alpha(theme.panelColor, solid)
        fill.setShadowLayer(26f, 0f, 14f, Color.argb(110, 0, 10, 16))
        c.drawPath(shape, fill)
        fill.clearShadowLayer()
        card(c, left, top, right, bottom, 0, 0.9f)
    }

    /** A small solid drop for short messages. */
    fun note(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val r = minOf((bottom - top) / 2f, 28f)
        live(c)?.let {
            capsule.fill(r)
            it.card(c, left, top, right, bottom, capsule, panelRgb, 0.45f, gloss = 0.24f, shadow = 0.42f)
            return
        }
        box.set(left, top, right, bottom)
        fill.color = alpha(theme.panelColor, 0.94f)
        fill.setShadowLayer(16f, 0f, 8f, Color.argb(120, 0, 10, 16))
        c.drawRoundRect(box, r, r, fill)
        fill.clearShadowLayer()
        fill.color = Color.WHITE
        fill.shader = LinearGradient(left, top, left, bottom, white(0.26f), white(0.06f), Shader.TileMode.CLAMP)
        c.drawRoundRect(box, r, r, fill)
        fill.shader = null
        stroke.color = white(0.42f)
        stroke.strokeWidth = 1f
        c.drawRoundRect(box, r, r, stroke)
    }

    /** A hair line between two rows. */
    fun rule(c: Canvas, left: Float, right: Float, y: Float) {
        fill.color = white(0.16f)
        c.drawRect(left, y - 0.4f, right, y + 0.4f, fill)
    }

    /** A wide pill that fills from the left. [lean] is how far the liquid in it sways while it moves. [liquid] is its colour. */
    fun slider(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, value: Float, glyph: String, lean: Float = 0f, liquid: Int? = null) {
        val r = (bottom - top) / 2f
        live(c)?.let {
            val on = liquid ?: theme.panel.onColor
            val level = left + (right - left) * value.coerceIn(0f, 1f)
            it.tube(c, left, top, right, bottom, level, lean, on ?: Color.WHITE, if (on != null) 0.86f else 0.88f)
            val middle = left + r + 2f
            marks(c, glyph, middle, (top + bottom) / 2f, 24f, left, top, level, bottom, on)
            return
        }
        box.set(left, top, right, bottom)
        shape.reset()
        shape.addRoundRect(box, r, r, Path.Direction.CW)
        fill.color = white(0.15f)
        c.drawPath(shape, fill)
        c.save()
        c.clipPath(shape)
        val on = liquid ?: theme.panel.onColor
        fill.color = if (on != null) alpha(on, 0.85f) else white(0.88f)
        val edge = left + (right - left) * value.coerceIn(0f, 1f)
        c.drawRect(left, top, edge, bottom, fill)
        fill.color = white(0.85f)
        if (value > 0.02f && value < 0.98f) c.drawRect(edge - 1.5f, top + 11f, edge + 1.5f, bottom - 11f, fill)
        c.restore()
        stroke.color = white(0.30f)
        stroke.strokeWidth = 1f
        c.drawPath(shape, stroke)
        val middle = left + r + 2f
        marks(c, glyph, middle, (top + bottom) / 2f, 24f, left, top, edge, bottom, on)
    }

    /** An upright tile with the corners of a card that fills from the bottom. [lean] is how far the liquid in it sways. */
    fun column(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, value: Float, glyph: String, lean: Float, kind: Int, liquid: Int? = null) {
        val on = liquid ?: theme.panel.onColor
        val corners = theme.panel.corners[kind % theme.panel.corners.size]
        val level = bottom - (bottom - top) * value.coerceIn(0f, 1f)
        val glass = live(c)
        if (glass != null) {
            glass.column(c, left, top, right, bottom, corners, level, lean, on ?: Color.WHITE, if (on != null) 0.86f else 0.88f)
        } else {
            box.set(left, top, right, bottom)
            shape.reset()
            shape.addRoundRect(box, corners, Path.Direction.CW)
            fill.color = white(0.15f)
            c.drawPath(shape, fill)
            c.save()
            c.clipPath(shape)
            fill.color = if (on != null) alpha(on, 0.85f) else white(0.88f)
            c.drawRect(left, level, right, bottom, fill)
            c.restore()
            stroke.color = white(0.30f)
            stroke.strokeWidth = 1f
            c.drawPath(shape, stroke)
        }
        val y = bottom - 30f
        marks(c, glyph, (left + right) / 2f, y, 26f, left, level, right, bottom, on)
    }

    /** An icon that can lie half in a white liquid, which fills the box. It is dark in there and light above it. */
    private fun marks(
        c: Canvas, name: String, cx: Float, cy: Float, size: Float, left: Float, top: Float, right: Float, bottom: Float, liquid: Int?
    ) {
        glyph(c, name, cx, cy, size, textColor)
        if (liquid != null || right <= left || bottom <= top) return
        c.save()
        c.clipRect(left, top, right, bottom)
        // Twice, so nothing of the light one shows at its edges.
        glyph(c, name, cx, cy, size, inkColor, 2.0f)
        c.restore()
    }

    /** A button of its own. [light] is how white it is: 0.9 stands out, 0.2 is clear. */
    fun button(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, light: Float) {
        live(c)?.let {
            capsule.fill((bottom - top) / 2f)
            it.card(c, left, top, right, bottom, capsule, WHITE, if (light > 0.5f) light else light * 0.6f, 0.6f, 0.22f)
            return
        }
        pill(c, left, top, right, bottom, white(light))
    }

    /** A flat pill, for something that lies on glass. A smaller [corner] makes it a tile. */
    fun pill(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, corner: Float = (bottom - top) / 2f) {
        box.set(left, top, right, bottom)
        fill.color = color
        c.drawRoundRect(box, corner, corner, fill)
    }

    /** A picture in the middle of a place, no bigger than [scale] times its size. */
    fun photo(c: Canvas, b: Bitmap, left: Float, top: Float, right: Float, bottom: Float, scale: Float) {
        val w = b.width * scale / 2f
        val h = b.height * scale / 2f
        val x = (left + right) / 2f
        val y = (top + bottom) / 2f
        box.set(x - w, y - h, x + w, y + h)
        c.drawBitmap(b, null, box, picture)
    }

    fun badge(c: Canvas, count: Int, cx: Float, cy: Float) {
        val label = if (count > 99) "99+" else count.toString()
        val half = maxOf(9.5f, width(label, 11f, 600) / 2f + 5f)
        pill(c, cx - half, cy - 9.5f, cx + half, cy + 9.5f, theme.badgeColor)
        text(c, label, cx, cy + 4f, 11f, 600, align = Paint.Align.CENTER, color = Color.WHITE)
    }

    companion object {
        private val WHITE = floatArrayOf(1f, 1f, 1f)

        fun white(alpha: Float) = Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), 255, 255, 255)

        /** A colour between two others. */
        fun mix(a: Int, b: Int, share: Float): Int {
            val t = share.coerceIn(0f, 1f)
            var out = 0
            for (shift in 0..24 step 8) {
                val from = a ushr shift and 255
                val to = b ushr shift and 255
                out = out or ((from + (to - from) * t).toInt() shl shift)
            }
            return out
        }

        fun alpha(color: Int, alpha: Float) =
            (color and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
    }
}

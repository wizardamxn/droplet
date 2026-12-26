package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Handler
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

/** Takes a small blurred picture of everything on screen, so glass can lie on top of it. */
class Frost(private val root: ViewGroup, private val surface: SurfaceView, private val ui: Handler, private val skip: () -> List<View>) {

    /** [done] gets the picture, or null if this phone could not make one. It is called soon, on the main thread. */
    fun take(done: (Bitmap?) -> Unit) {
        val w = root.width / SMALL
        val h = root.height / SMALL
        if (w < 8 || h < 8) return done(null)
        copy(null, w, h) { glass ->
            if (glass == null) return@copy done(null)
            done(try {
                blur(glass)
            } catch (e: RuntimeException) {
                // Some widgets cannot be drawn into a picture.
                null
            })
        }
    }

    private fun blur(glass: Bitmap): Bitmap {
        val c = Canvas(glass)
        c.scale(1f / SMALL, 1f / SMALL)
        val hidden = skip()
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            if (v === surface || v in hidden || v.visibility != View.VISIBLE) continue
            val state = c.save()
            c.translate(v.x, v.y)
            try {
                v.draw(c)
            } catch (e: RuntimeException) {
                // Some widgets cannot be drawn into a picture. The rest still can.
            }
            c.restoreToCount(state)
        }
        val pixels = IntArray(glass.width * glass.height)
        glass.getPixels(pixels, 0, glass.width, 0, 0, glass.width, glass.height)
        for (round in 0..2) Blur.soften(pixels, glass.width, glass.height, 3)
        glass.setPixels(pixels, 0, glass.width, 0, 0, glass.width, glass.height)
        return glass
    }

    /** A sharp round piece of the home screen's glass with a soft edge, all in pixels. */
    fun piece(x: Int, y: Int, radius: Int, done: (Bitmap?) -> Unit) {
        val part = Rect(x - radius, y - radius, x + radius, y + radius)
        if (radius < 1 || !part.intersect(0, 0, surface.width, surface.height)) return done(null)
        copy(part, part.width(), part.height()) { found ->
            var b = found
            if (b != null) {
                if (b.width != radius * 2 || b.height != radius * 2) {
                    // Part of the circle is off the screen, so put the rest where it belongs.
                    val full = Bitmap.createBitmap(radius * 2, radius * 2, Bitmap.Config.ARGB_8888)
                    Canvas(full).drawBitmap(b, (part.left - x + radius).toFloat(), (part.top - y + radius).toFloat(), null)
                    b = full
                }
                val r = radius.toFloat()
                val soft = Paint(Paint.ANTI_ALIAS_FLAG)
                soft.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                soft.shader = RadialGradient(
                    r, r, r, intArrayOf(-1, -1, 0x00FFFFFF), floatArrayOf(0f, 0.80f, 1f), Shader.TileMode.CLAMP
                )
                Canvas(b).drawRect(0f, 0f, r * 2, r * 2, soft)
            }
            done(b)
        }
    }

    private fun copy(part: Rect?, w: Int, h: Int, done: (Bitmap?) -> Unit) {
        val into = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surface, part, into, { result -> done(if (result == PixelCopy.SUCCESS) into else null) }, ui)
        } catch (e: IllegalArgumentException) {
            // The home screen has no picture yet.
            done(null)
        }
    }

    private companion object {
        const val SMALL = 8
    }
}

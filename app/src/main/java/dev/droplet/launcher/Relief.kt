package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A few letters as a picture that tells the glass how far every point is from their edge: red goes from 0 at the edge
 * to 255 at [INSIDE] dp inside the letters, green to 255 at [OUTSIDE] dp outside. Blue is a rounder form of the same,
 * from [INSIDE] dp inside to as much outside, for the direction in which the glass bends.
 * Sizes are in dp, with room around for a shadow.
 */
class Relief private constructor(val picture: Bitmap, val width: Float, val height: Float, val scale: Float) {

    /** One letter on its own, with room around it. */
    class Letter(val w: Int, val h: Int, val pixels: IntArray, val wide: Float)

    companion object {
        /** As in pane.agsl. */
        private const val INSIDE = 10f
        private const val OUTSIDE = 20f

        /** The empty room around the letters. */
        const val ROOM = 18f

        /** Fine enough, because distances are smooth. */
        private const val SCALE = 2f
        private const val FAR = 1e12f

        /** Works out one letter. That takes a moment, so keep it. [wide] is its room in a line, [above] how far it reaches over it. */
        fun letter(letter: String, face: Typeface, size: Float, wide: Float, above: Float): Letter {
            val w = ((wide + ROOM * 2f) * SCALE).toInt().coerceAtLeast(1)
            val h = ((above + ROOM * 2f) * SCALE).toInt().coerceAtLeast(1)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val ink = Paint(Paint.ANTI_ALIAS_FLAG)
            ink.typeface = face
            ink.textSize = size * SCALE
            ink.color = Color.WHITE
            Canvas(b).drawText(letter, ROOM * SCALE, (ROOM + above) * SCALE, ink)
            val pixels = IntArray(w * h)
            b.getPixels(pixels, 0, w, 0, 0, w, h)
            b.recycle()
            measure(pixels, w, h, SCALE)
            return Letter(w, h, pixels, wide)
        }

        /** Puts letters next to each other. Every point is as far from the writing as from the nearest letter, so this is quick. */
        fun of(letters: List<Letter>): Relief {
            val w = ((letters.sumOf { it.wide.toDouble() }.toFloat() + ROOM * 2f) * SCALE).toInt() + 1
            val h = letters.maxOf { it.h }
            val pixels = IntArray(w * h) { NOTHING }
            var x = 0f
            for (letter in letters) {
                val left = (x * SCALE + 0.5f).toInt()
                for (row in 0 until letter.h) {
                    var from = row * letter.w
                    var to = row * w + left
                    for (i in 0 until minOf(letter.w, w - left)) {
                        val a = letter.pixels[from++]
                        val b = pixels[to]
                        val near = if (away(a) < away(b)) a else b
                        pixels[to++] = (255 shl 24) or (near and 0xFFFF00) or minOf(a and 255, b and 255)
                    }
                }
                x += letter.wide
            }
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.setPixels(pixels, 0, w, 0, 0, w, h)
            return Relief(b, w / SCALE, h / SCALE, SCALE)
        }

        /** Far outside every letter. */
        private const val NOTHING = (255 shl 24) or 0x00FFFF

        /** Grows with the distance from the letters, and is negative inside them. */
        private fun away(pixel: Int) = (pixel shr 8 and 255) * 2 - (pixel shr 16 and 255)

        /** Replaces how covered each point is, in the top 8 bits, by its distances. */
        fun measure(pixels: IntArray, w: Int, h: Int, scale: Float) {
            val out = FloatArray(w * h)
            val inside = FloatArray(w * h)
            for (i in pixels.indices) {
                val a = (pixels[i] ushr 24) / 255f
                // The edge runs through the points that are half covered.
                val o = max(0f, 0.5f - a)
                val n = max(0f, a - 0.5f)
                out[i] = if (a >= 1f) 0f else if (a <= 0f) FAR else o * o
                inside[i] = if (a >= 1f) FAR else if (a <= 0f) 0f else n * n
            }
            spread(out, w, h)
            spread(inside, w, h)
            for (i in pixels.indices) out[i] = ((sqrt(out[i]) - sqrt(inside[i])) / scale).coerceIn(-INSIDE, OUTSIDE)
            // Softened a little, so that the letters look poured and not cut.
            repeat(2) { soften(out, w, h, 1) }
            out.copyInto(inside)
            repeat(2) { soften(inside, w, h, 3) }
            for (i in pixels.indices) {
                val deep = (-out[i] / INSIDE * 255f + 0.5f).toInt().coerceIn(0, 255)
                val off = (out[i] / OUTSIDE * 255f + 0.5f).toInt().coerceIn(0, 255)
                val round = ((inside[i] / INSIDE + 1f) * 127.5f + 0.5f).toInt().coerceIn(0, 255)
                pixels[i] = (255 shl 24) or (deep shl 16) or (off shl 8) or round
            }
        }

        /** The average of the points around each point. */
        private fun soften(grid: FloatArray, w: Int, h: Int, reach: Int) {
            val from = FloatArray(max(w, h))
            for (y in 0 until h) soften(grid, y * w, 1, w, reach, from)
            for (x in 0 until w) soften(grid, x, w, h, reach, from)
        }

        private fun soften(grid: FloatArray, start: Int, step: Int, n: Int, reach: Int, from: FloatArray) {
            for (i in 0 until n) from[i] = grid[start + i * step]
            var sum = 0f
            for (i in -reach..reach) sum += from[i.coerceIn(0, n - 1)]
            for (i in 0 until n) {
                grid[start + i * step] = sum / (reach * 2 + 1)
                sum += from[(i + reach + 1).coerceAtMost(n - 1)] - from[(i - reach).coerceAtLeast(0)]
            }
        }

        /** For every point, the square of the distance to the nearest 0. After Felzenszwalb and Huttenlocher. */
        private fun spread(grid: FloatArray, w: Int, h: Int) {
            val n = max(w, h)
            val f = FloatArray(n)
            val v = IntArray(n)
            val z = FloatArray(n + 1)
            for (x in 0 until w) line(grid, x, w, h, f, v, z)
            for (y in 0 until h) line(grid, y * w, 1, w, f, v, z)
        }

        private fun line(grid: FloatArray, start: Int, step: Int, n: Int, f: FloatArray, v: IntArray, z: FloatArray) {
            var k = 0
            v[0] = 0
            z[0] = -FAR
            z[1] = FAR
            for (q in 0 until n) f[q] = grid[start + q * step]
            for (q in 1 until n) {
                var s: Float
                do {
                    val r = v[k]
                    s = (f[q] - f[r] + (q.toFloat() * q - r.toFloat() * r)) / (q - r) / 2f
                } while (s <= z[k] && --k > -1)
                k++
                v[k] = q
                z[k] = s
                z[k + 1] = FAR
            }
            k = 0
            for (q in 0 until n) {
                while (z[k + 1] < q) k++
                val r = v[k]
                grid[start + q * step] = f[r] + (q - r).toFloat() * (q - r)
            }
        }
    }
}

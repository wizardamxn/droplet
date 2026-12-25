package dev.droplet.launcher

/** A simple blur for small pictures. Three rounds look like a smooth blur. */
object Blur {

    fun soften(pixels: IntArray, w: Int, h: Int, reach: Int) {
        val line = IntArray(maxOf(w, h))
        for (y in 0 until h) pass(pixels, y * w, 1, w, reach, line)
        for (x in 0 until w) pass(pixels, x, w, h, reach, line)
    }

    private fun pass(p: IntArray, start: Int, step: Int, count: Int, reach: Int, line: IntArray) {
        for (i in 0 until count) line[i] = p[start + i * step]
        var r = 0
        var g = 0
        var b = 0
        fun add(i: Int, sign: Int) {
            val c = line[i.coerceIn(0, count - 1)]
            r += sign * (c shr 16 and 255)
            g += sign * (c shr 8 and 255)
            b += sign * (c and 255)
        }
        for (i in -reach..reach) add(i, 1)
        val n = reach * 2 + 1
        for (i in 0 until count) {
            p[start + i * step] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
            add(i + reach + 1, 1)
            add(i - reach, -1)
        }
    }
}

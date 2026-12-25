package dev.droplet.launcher

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Reads SVG path text, so themes can use icons drawn in any vector tool. */
object SvgPath {

    interface Sink {
        fun moveTo(x: Float, y: Float)
        fun lineTo(x: Float, y: Float)
        fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
        fun close()
    }

    /** Reads a path without drawing it, to check that it is valid. */
    object Nothing : Sink {
        override fun moveTo(x: Float, y: Float) {}
        override fun lineTo(x: Float, y: Float) {}
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {}
        override fun close() {}
    }

    fun read(d: String, out: Sink) {
        val r = Reader(d)
        var cmd = ' '
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        var ctrlX = 0f
        var ctrlY = 0f
        var last = ' '
        while (true) {
            val next = r.command()
            if (next != null) {
                cmd = next
            } else if (!r.hasNumber()) {
                require(r.finished()) { "It has something unexpected at position ${r.position()}." }
                break
            } else {
                require(cmd != ' ' && cmd != 'Z' && cmd != 'z') { "A number at position ${r.position()} has no command before it." }
            }
            val rel = cmd.isLowerCase()
            val ox = if (rel) x else 0f
            val oy = if (rel) y else 0f
            val kind = cmd.uppercaseChar()
            when (kind) {
                'M' -> {
                    x = ox + r.number(); y = oy + r.number()
                    startX = x; startY = y
                    out.moveTo(x, y)
                    cmd = if (rel) 'l' else 'L'
                }
                'L' -> { x = ox + r.number(); y = oy + r.number(); out.lineTo(x, y) }
                'H' -> { x = ox + r.number(); out.lineTo(x, y) }
                'V' -> { y = oy + r.number(); out.lineTo(x, y) }
                'C' -> {
                    val x1 = ox + r.number(); val y1 = oy + r.number()
                    ctrlX = ox + r.number(); ctrlY = oy + r.number()
                    x = ox + r.number(); y = oy + r.number()
                    out.cubicTo(x1, y1, ctrlX, ctrlY, x, y)
                }
                'S' -> {
                    val smooth = last == 'C' || last == 'S'
                    val x1 = if (smooth) 2 * x - ctrlX else x
                    val y1 = if (smooth) 2 * y - ctrlY else y
                    ctrlX = ox + r.number(); ctrlY = oy + r.number()
                    x = ox + r.number(); y = oy + r.number()
                    out.cubicTo(x1, y1, ctrlX, ctrlY, x, y)
                }
                'A' -> {
                    val rx = r.number(); val ry = r.number(); val tilt = r.number()
                    val large = r.flag(); val sweep = r.flag()
                    val ex = ox + r.number(); val ey = oy + r.number()
                    arc(x, y, rx, ry, tilt, large, sweep, ex, ey, out)
                    x = ex; y = ey
                }
                'Z' -> { out.close(); x = startX; y = startY }
                else -> throw IllegalArgumentException("The path command $cmd is not supported.")
            }
            last = kind
        }
    }

    /** Turns an elliptical arc into cubic curves, following the SVG specification. */
    private fun arc(
        x0: Float, y0: Float, rxIn: Float, ryIn: Float, tilt: Float,
        large: Boolean, sweep: Boolean, x: Float, y: Float, out: Sink
    ) {
        var rx = abs(rxIn).toDouble()
        var ry = abs(ryIn).toDouble()
        if (rx == 0.0 || ry == 0.0) { out.lineTo(x, y); return }
        val phi = tilt * PI / 180
        val cp = cos(phi)
        val sp = sin(phi)
        val dx = (x0 - x) / 2.0
        val dy = (y0 - y) / 2.0
        if (dx == 0.0 && dy == 0.0) return
        val px = cp * dx + sp * dy
        val py = -sp * dx + cp * dy
        val grow = px * px / (rx * rx) + py * py / (ry * ry)
        if (grow > 1) { rx *= sqrt(grow); ry *= sqrt(grow) }
        val top = rx * rx * ry * ry - rx * rx * py * py - ry * ry * px * px
        var k = sqrt(maxOf(0.0, top / (rx * rx * py * py + ry * ry * px * px)))
        if (large == sweep) k = -k
        val cxp = k * rx * py / ry
        val cyp = -k * ry * px / rx
        val cx = cp * cxp - sp * cyp + (x0 + x) / 2.0
        val cy = sp * cxp + cp * cyp + (y0 + y) / 2.0
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val c = (ux * vx + uy * vy) / (sqrt(ux * ux + uy * uy) * sqrt(vx * vx + vy * vy))
            val a = acos(c.coerceIn(-1.0, 1.0))
            return if (ux * vy - uy * vx < 0) -a else a
        }
        val ux = (px - cxp) / rx
        val uy = (py - cyp) / ry
        val vx = (-px - cxp) / rx
        val vy = (-py - cyp) / ry
        val start = angle(1.0, 0.0, ux, uy)
        var delta = angle(ux, uy, vx, vy)
        if (!sweep && delta > 0) delta -= 2 * PI
        if (sweep && delta < 0) delta += 2 * PI
        val steps = ceil(abs(delta) / (PI / 2) - 1e-6).toInt().coerceAtLeast(1)
        val step = delta / steps
        val h = 4.0 / 3.0 * tan(step / 4)
        var a = start
        for (i in 0 until steps) {
            val b = a + step
            fun mapX(ex: Double, ey: Double) = (cp * rx * ex - sp * ry * ey + cx).toFloat()
            fun mapY(ex: Double, ey: Double) = (sp * rx * ex + cp * ry * ey + cy).toFloat()
            val c1x = cos(a) - h * sin(a); val c1y = sin(a) + h * cos(a)
            val c2x = cos(b) + h * sin(b); val c2y = sin(b) - h * cos(b)
            val end = i == steps - 1
            out.cubicTo(
                mapX(c1x, c1y), mapY(c1x, c1y), mapX(c2x, c2y), mapY(c2x, c2y),
                if (end) x else mapX(cos(b), sin(b)), if (end) y else mapY(cos(b), sin(b))
            )
            a = b
        }
    }

    private class Reader(private val s: String) {
        private var i = 0

        private fun skip() { while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++ }

        fun command(): Char? {
            skip()
            return if (i < s.length && s[i].isLetter()) s[i++] else null
        }

        fun finished(): Boolean { skip(); return i >= s.length }
        fun position(): Int = i + 1

        fun hasNumber(): Boolean {
            skip()
            return i < s.length && (s[i].isDigit() || s[i] in "+-.")
        }

        fun number(): Float {
            skip()
            val from = i
            if (i < s.length && s[i] in "+-") i++
            var dot = false
            while (i < s.length && (s[i].isDigit() || (s[i] == '.' && !dot))) { if (s[i] == '.') dot = true; i++ }
            if (i < s.length && s[i] in "eE") {
                i++
                if (i < s.length && s[i] in "+-") i++
                while (i < s.length && s[i].isDigit()) i++
            }
            return s.substring(from, i).toFloatOrNull()
                ?: throw IllegalArgumentException("A number is missing at position ${from + 1}.")
        }

        /** Arc flags are single digits and may be written with no space after them. */
        fun flag(): Boolean {
            skip()
            require(i < s.length && s[i] in "01") { "An arc flag at position ${i + 1} must be 0 or 1." }
            return s[i++] == '1'
        }
    }
}

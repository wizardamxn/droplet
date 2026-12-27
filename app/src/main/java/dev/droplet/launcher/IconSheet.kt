package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** All icon pictures of a home screen, drawn side by side on one image for the glass shader. */
class IconSheet {

    private val drawings = ArrayList<Any>()
    private val places = HashMap<String, Int>()

    /** Adds one of the theme's own line drawings and returns its place on the sheet. */
    fun drawing(name: String, path: String): Int = add("drawing:$name", path)

    /** Adds the icon of an installed app and returns its place on the sheet. */
    fun app(key: String, icon: Bitmap): Int = add("app:$key", icon)

    /** Adds a folder picture made of up to four small icons: drawings as text, app icons as bitmaps. */
    fun folder(key: String, items: List<Any>): Int = add("folder:$key", items.take(4))

    private fun add(key: String, item: Any): Int = places.getOrPut(key) {
        drawings.add(item)
        drawings.size - 1
    }

    fun paint(): Bitmap {
        val sheet = Bitmap.createBitmap(CELL * SIDE, CELL * SIDE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        for ((i, item) in drawings.withIndex()) {
            canvas.save()
            canvas.translate((i % SIDE) * CELL + ROOM, (i / SIDE) * CELL + ROOM)
            one(canvas, item)
            canvas.restore()
        }
        return sheet
    }

    private fun one(canvas: Canvas, item: Any) {
        when (item) {
            is Bitmap -> icon(canvas, item)
            is String -> line(canvas, item)
            is List<*> -> for ((i, small) in item.withIndex()) {
                canvas.save()
                // A single row sits in the middle.
                val down = if (item.size <= 2) ICON * 0.265f else (i / 2) * ICON * 0.53f
                canvas.translate(if (item.size == 1) ICON * 0.265f else (i % 2) * ICON * 0.53f, down)
                canvas.scale(0.47f, 0.47f)
                one(canvas, small!!)
                canvas.restore()
            }
        }
    }

    private fun icon(canvas: Canvas, icon: Bitmap) {
        // A small gap keeps the edge of the icon smooth.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(icon, null, RectF(3f, 3f, ICON - 3f, ICON - 3f), paint)
    }

    private fun line(canvas: Canvas, drawing: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        SvgPath.read(drawing, object : SvgPath.Sink {
            override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
            override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
            override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) =
                path.cubicTo(x1, y1, x2, y2, x, y)
            override fun close() = path.close()
        })
        // Drawings use a 24 x 24 grid, with 1 unit of space around it.
        canvas.scale(ICON / 26f, ICON / 26f)
        canvas.translate(1f, 1f)
        canvas.drawPath(path, paint)
    }

    companion object {
        /** One picture by itself. */
        fun single(picture: Any): Bitmap = alone(picture, ICON, 0f)

        /** One picture with the room around it that a place on the sheet has. */
        fun cell(picture: Any?): Bitmap = alone(picture, CELL, ROOM)

        /** The icons of one row side by side, each in a place like the ones on the sheet. It has room for [columns] of them. */
        fun strip(pictures: List<Any?>, columns: Int): Bitmap {
            val b = Bitmap.createBitmap(stripWide(columns), stripHigh(columns), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(b)
            val sheet = IconSheet()
            for ((i, picture) in pictures.withIndex()) {
                if (picture == null) continue
                canvas.save()
                canvas.translate((i % SIDE) * CELL + ROOM, (i / SIDE) * CELL + ROOM)
                sheet.one(canvas, picture)
                canvas.restore()
            }
            return b
        }

        /** The size of a [strip] in pixels. A theme with more than 8 columns gets a second line. */
        fun stripWide(columns: Int): Int = minOf(columns, SIDE) * CELL
        fun stripHigh(columns: Int): Int = (columns + SIDE - 1) / SIDE * CELL

        private fun alone(picture: Any?, size: Int, room: Float): Bitmap {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(b)
            canvas.translate(room, room)
            if (picture != null) IconSheet().one(canvas, picture)
            return b
        }

        /** Pixels per icon, the empty room around it for its shadow, and both together. */
        private const val ICON = 128
        private const val ROOM = 16f
        const val CELL = 160

        /** Icons per side. glass.glsl reads the same layout. */
        const val SIDE = 8
    }
}

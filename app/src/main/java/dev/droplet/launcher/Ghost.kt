package dev.droplet.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View

/** The picture of an icon that follows the finger while there is no page under it to be glass on. */
class Ghost(context: Context) : View(context) {

    private val unit = resources.displayMetrics.density
    private var art: GlassArt? = null
    private var load: Carry.Load? = null
    private var picture: Bitmap? = null
    private var radius = 32f

    init {
        visibility = INVISIBLE
    }

    fun style(art: GlassArt, radius: Float) {
        this.art = art
        this.radius = radius * 1.1f
    }

    /** Puts its middle at [x], [y], in dp. */
    fun show(load: Carry.Load, x: Float, y: Float) {
        if (load !== this.load) {
            this.load = load
            picture = load.picture?.let { IconSheet.single(it) }
            invalidate()
        }
        translationX = x * unit - width / 2f
        translationY = y * unit - height / 2f
        // The view through live glass changes with its place.
        if (Where.glass != null) invalidate()
        if (visibility != VISIBLE || alpha < 1f) {
            animate().cancel()
            alpha = 1f
            visibility = VISIBLE
        }
    }

    /** It fades away over the real drop. */
    fun hide() {
        if (load == null) return
        load = null
        animate().alpha(0f).setDuration(110).withEndAction { if (load == null) visibility = INVISIBLE }.start()
    }

    override fun onDraw(canvas: Canvas) {
        val art = art ?: return
        val rgb = load?.rgb ?: last
        last = rgb
        canvas.scale(unit, unit)
        val x = width / unit / 2f
        val y = height / unit / 2f
        val room = parent as? View
        val glass = Where.glass?.takeIf { room != null && canvas.isHardwareAccelerated }
        glass?.alone(art.theme, 0, room!!.width / unit, room.height / unit, translationX / unit, translationY / unit)
        art.droplet(canvas, x, y, radius, 2, rgb, 0.42f)
        glass?.end()
        picture?.let { art.picture(canvas, it, x, y, radius * 1.05f) }
    }

    private var last = Theme.CLEAR

    companion object {
        /** Its width and height in dp. */
        const val SIZE = 120
    }
}

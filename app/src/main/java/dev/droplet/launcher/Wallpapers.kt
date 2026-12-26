package dev.droplet.launcher

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * How a picture lies behind the home screen. [zoom] is 1 when it just covers the screen, [x] and [y] are the point of
 * the picture in the middle of the screen, from 0 to 1, and [blur] and [shade] go from 0 to 1 too.
 * It knows nothing about Android, so it can be tested alone.
 */
data class WallLook(val zoom: Float, val x: Float, val y: Float, val blur: Float, val shade: Float) {

    /** The part of the picture that can be seen: left, top, width and height, from 0 to 1. Shapes are width / height. */
    fun part(picture: Float, screen: Float): FloatArray {
        val wide = wide(picture, screen)
        val high = high(picture, screen)
        return floatArrayOf(inside(x, wide) - wide / 2f, inside(y, high) - high / 2f, wide, high)
    }

    private fun wide(picture: Float, screen: Float) = (if (picture > screen) screen / picture else 1f) / zoom
    private fun high(picture: Float, screen: Float) = (if (picture > screen) 1f else picture / screen) / zoom

    /** The nearest middle at which the picture still reaches every edge. */
    private fun inside(middle: Float, size: Float) = middle.coerceIn(size / 2f, 1f - size / 2f)

    /** The fingers moved by [dx], [dy] and spread by [spread] around [atX], [atY]. All are shares of the screen. */
    fun pushed(dx: Float, dy: Float, spread: Float, atX: Float, atY: Float, picture: Float, screen: Float): WallLook {
        val near = zoom * spread
        val next = copy(zoom = near.coerceIn(1f, MOST_ZOOM))
        val x0 = inside(x, wide(picture, screen))
        val y0 = inside(y, high(picture, screen))
        // What was under the fingers stays under them.
        val underX = x0 + (atX - dx - 0.5f) * wide(picture, screen)
        val underY = y0 + (atY - dy - 0.5f) * high(picture, screen)
        val wide = next.wide(picture, screen)
        val high = next.high(picture, screen)
        return next.copy(
            x = next.inside(underX - (atX - 0.5f) * wide, wide), y = next.inside(underY - (atY - 0.5f) * high, high)
        )
    }

    fun write(): String = String.format(Locale.ROOT, "%.5f %.5f %.5f %.4f %.4f", zoom, x, y, blur, shade)

    companion object {
        const val MOST_ZOOM = 5f

        fun read(text: String?): WallLook? {
            val n = text?.split(' ')?.map { it.toFloatOrNull() ?: return null } ?: return null
            if (n.size != 5 || n.any { it.isNaN() }) return null
            return WallLook(
                n[0].coerceIn(1f, MOST_ZOOM), n[1].coerceIn(0f, 1f), n[2].coerceIn(0f, 1f), n[3].coerceIn(0f, 1f), n[4].coerceIn(0f, 1f)
            )
        }
    }
}

/** A picture of yours: the file, how it lies on the screen, its shape as width / height, and its colour on average. */
class OwnPicture(val file: ByteArray, val look: WallLook, val shape: Float, val color: Int) {
    fun with(look: WallLook) = OwnPicture(file, look, shape, color)
}

/** Remembers which wallpaper you chose: the theme's own, another theme's, or a picture of yours. It stays when the theme changes. */
class Wallpapers(private val context: Context, private val settings: SharedPreferences, private val themes: ThemeStore) {

    private val file = File(context.filesDir, "wallpaper.jpg")

    /** Empty for the theme's own wallpaper, [OWN] for your picture, or the name of another theme's folder. */
    var choice: String
        get() = settings.getString("wallpaper", "") ?: ""
        set(value) = settings.edit().putString("wallpaper", value).apply()

    val hasOwn: Boolean get() = file.exists()

    /** Your picture, or null if there is none. */
    fun own(): OwnPicture? {
        val look = WallLook.read(settings.getString("wallpaperLook", null)) ?: return null
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            return null
        }
        return OwnPicture(bytes, look, settings.getFloat("wallpaperShape", 1f), settings.getInt("wallpaperColor", 0))
    }

    fun keep(own: OwnPicture) {
        // In one move, so half a picture can never be left behind.
        val fresh = File(context.filesDir, "wallpaper.new")
        fresh.writeBytes(own.file)
        if (!fresh.renameTo(file)) throw IOException("The phone could not save the picture")
        settings.edit().putString("wallpaperLook", own.look.write()).putFloat("wallpaperShape", own.shape)
            .putInt("wallpaperColor", own.color).putString("wallpaper", OWN).apply()
    }

    /** The theme with the wallpaper you chose, or with [trial] while you are still trying it. */
    fun dress(theme: Theme, trial: OwnPicture?): Theme {
        val own = trial ?: if (choice == OWN) own() else null
        if (own != null) return theme.dressed(null, own.file, own.look, tint(own.color, theme))
        val other = choice
        if (other.isEmpty() || other == OWN || other == theme.id) return theme
        return try {
            val from = themes.read(themes.files(other))
            theme.dressed(from.wallpaperSource, from.wallpaperImage, null, from.panelColor)
        } catch (e: ThemeProblem) {
            // That theme is gone or broken by now.
            theme
        }
    }

    /** Opens a picture from another app, the right way up and no larger than needed. Slow, so not for the main thread. */
    fun open(uri: Uri, light: Boolean, screen: Float): OwnPicture {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val long = maxOf(info.size.width, info.size.height)
            if (long > MOST) {
                val scale = MOST / long.toFloat()
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1)
                )
            }
        }
        val bytes = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.JPEG, 93, bytes)
        return first(picture, bytes.toByteArray(), light, screen)
    }

    /** A very small copy for the settings page. */
    fun thumbnail(): Bitmap? {
        val options = BitmapFactory.Options().apply { inSampleSize = 16 }
        return BitmapFactory.decodeFile(file.path, options)
    }

    companion object {
        const val OWN = "own picture"

        /** Pixels on the longer side. Enough to fill a phone screen, and to zoom in a little. */
        private const val MOST = 3000

        /** Looks at a new picture and suggests how it should lie. With [light] texts, a bright picture gets darker. */
        fun first(picture: Bitmap, file: ByteArray, light: Boolean, screen: Float): OwnPicture {
            val shape = picture.width / picture.height.toFloat()
            val part = WallLook(1f, 0.5f, 0.5f, 0f, 0f).part(shape, screen)
            var r = 0L
            var g = 0L
            var b = 0L
            for (row in 0 until POINTS) for (column in 0 until POINTS) {
                val x = ((part[0] + part[2] * (column + 0.5f) / POINTS) * picture.width).toInt().coerceIn(0, picture.width - 1)
                val y = ((part[1] + part[3] * (row + 0.5f) / POINTS) * picture.height).toInt().coerceIn(0, picture.height - 1)
                val c = picture.getPixel(x, y)
                r += c shr 16 and 255
                g += c shr 8 and 255
                b += c and 255
            }
            val n = POINTS * POINTS
            val color = (255 shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            val bright = brightness(color)
            val shade = if (light) (bright - 0.40f) * 1.1f else (0.62f - bright) * 1.1f
            return OwnPicture(file, WallLook(1f, 0.5f, 0.5f, 0f, shade.coerceIn(0f, 0.6f)), shape, color)
        }

        private const val POINTS = 40

        /** How bright a colour looks, from 0 to 1. */
        fun brightness(color: Int) =
            ((color shr 16 and 255) * 0.299f + (color shr 8 and 255) * 0.587f + (color and 255) * 0.114f) / 255f

        /** The tint for pages and menus in the colour of a picture, as strong as the theme's and easy to read on. */
        fun tint(color: Int, theme: Theme): Int {
            val light = brightness(theme.textColor) > 0.5f
            val scale = 0.13f / maxOf(brightness(color), 0.04f)
            var out = theme.panelColor and (255 shl 24)
            for (shift in intArrayOf(16, 8, 0)) {
                val c = (color shr shift and 255) / 255f
                val v = if (light) (c * scale).coerceAtMost(0.34f) else 1f - (1f - c) * 0.22f
                out = out or ((v * 255f).toInt().coerceIn(0, 255) shl shift)
            }
            return out
        }
    }
}

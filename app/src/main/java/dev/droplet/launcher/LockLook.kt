package dev.droplet.launcher

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Everything the lock page is drawn with. It is made ahead of time and kept, because the page has to be there the
 * moment the screen turns on.
 */
class LockLook private constructor(
    val art: GlassArt, val wall: Bitmap, val soft: Bitmap, val glass: LiveGlass?, val apps: Apps
) {

    companion object {
        /** Null until it was made, or if that did not work. */
        @Volatile var ready: LockLook? = null
            private set

        private val worker = Executors.newSingleThreadExecutor()
        private val wanted = AtomicInteger()

        /** Makes it, away from the main thread. Does nothing if it is there already, unless something changed. */
        fun prepare(context: Context, again: Boolean = false, then: (LockLook?) -> Unit = {}) {
            val app = context.applicationContext
            val number = if (again) wanted.incrementAndGet() else 0
            worker.execute {
                // Several wishes in a row need only one answer, and the last one knows best.
                if (ready == null || again && number == wanted.get()) {
                    try {
                        ready = make(app) ?: ready
                    } catch (e: Exception) {
                        // A theme can be broken for a moment, while it is being edited. The one before still works.
                    } catch (e: OutOfMemoryError) {
                        // Then the phone's own lock screen shows, until there is room again.
                    }
                }
                then(ready)
            }
        }

        fun forget() {
            wanted.incrementAndGet()
            ready = null
        }

        private fun make(context: Context): LockLook? {
            val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val picture = LockWatch.wallpaper(context) ?: return null
            val themes = ThemeStore(context)
            val files = themes.files(settings.getString("theme", null) ?: HomeActivity.FIRST)
            val theme = Wallpapers(context, settings, themes).dress(themes.read(files), null)
            val fonts = Fonts(context, theme)
            val density = context.resources.displayMetrics.density

            val wide = 135
            val high = wide * picture.height / picture.width
            val small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(picture, wide * 4, high * 4, true), wide, high, true)
            val pixels = IntArray(wide * high)
            small.getPixels(pixels, 0, wide, 0, 0, wide, high)
            repeat(3) { Blur.soften(pixels, wide, high, 4) }
            val soft = Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888)
            soft.setPixels(pixels, 0, wide, 0, 0, wide, high)

            val art = GlassArt(theme, density) { fonts.weight(it) }
            val quality = settings.getInt("quality", 2)
            val glass = if (Build.VERSION.SDK_INT >= 33 && quality > 0) try {
                val usual = context.assets.open("engine/pane.agsl").bufferedReader().use { it.readText() }
                val made = try {
                    theme.paneSource?.let { LiveGlass(it, true) } ?: LiveGlass(usual)
                } catch (e: RuntimeException) {
                    LiveGlass(usual)
                }
                made.also {
                    it.density = density
                    it.full = quality == 2
                    val less = if (theme.glass.blur > 1.5f) 4 else 2
                    it.wallpaper(soft, Bitmap.createScaledBitmap(picture, picture.width / less, picture.height / less, true))
                    ClockBlock.prepare(art, context.resources.displayMetrics.widthPixels / density - LockPage.SIDE * 2f)
                }
            } catch (e: RuntimeException) {
                // Then it is the flat glass of older phones.
                null
            } else {
                null
            }
            // The graphics chip gets the large picture now, so the first drawing does not have to wait for that.
            val wall = picture.copy(Bitmap.Config.HARDWARE, false) ?: picture
            // The launcher reads its list itself, soon after it starts.
            return LockLook(art, wall, soft, glass, Apps.last ?: Apps(context).also { it.load() })
        }
    }
}

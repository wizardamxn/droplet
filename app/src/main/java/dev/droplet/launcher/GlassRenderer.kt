package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Process
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** A theme that is ready to draw: its look, its motion and its icon pictures. */
class Stage(val theme: Theme, val scene: Scene, val icons: IconSheet)

/** Draws a [Stage]. Runs on the GL thread. */
class GlassRenderer(
    private val density: Float,
    private val engineGlass: String,
    private val listener: Listener
) : GLSurfaceView.Renderer {

    interface Listener {
        fun onGpu(name: String)
        fun onFrame(scene: Scene, nowNanos: Long, cpuNanos: Long, redrawn: Float)
        fun onGpuTime(nanos: Long)
        fun onIdle()

        /** A small blurred copy of a new wallpaper, for the pages that open over the home screen. */
        fun onBackdrop(picture: Bitmap)
    }

    /** 2 is full glass, 1 is lite, 0 is flat colour. */
    @Volatile var quality = 2

    /** While true, asks the graphics chip how long each frame took. This does not slow it down. */
    @Volatile var timing = false

    /** Frames per second the screen can show. Used to keep motion even. */
    @Volatile var refreshHz = 60f

    private class Request(val stage: Stage, val done: (String?) -> Unit)

    /** Everything on the graphics chip that belongs to one theme. */
    private class Loaded(val stage: Stage, val glassSource: String) {
        val glass = HashMap<Int, Glass>()
        var wall = 0
        var icons = 0
    }

    @Volatile private var request: Request? = null
    private var loaded: Loaded? = null
    private var drawnQuality = -1
    private var picture = 0
    private var pictureTexture = 0
    private var pictureWidth = 0
    private var pictureHeight = 0
    private var clocks = IntArray(0)
    private var clockNext = 0
    private var clockWaiting = 0
    private var buffer = 0
    private var array = 0
    private var widthPx = 0
    private var heightPx = 0
    private var lastFrame = 0L
    private var staging: FloatBuffer = floats(0)

    /**
     * Shows a theme from the next frame on. [done] gets null if it worked.
     * If it gets a message instead, the theme before it stays on screen.
     */
    fun show(stage: Stage, done: (String?) -> Unit) {
        request = Request(stage, done)
    }

    /** True while a theme is waiting for the next frame. */
    val waiting: Boolean get() = request != null

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Anything made earlier is gone, so load the current theme again.
        val before = loaded
        loaded = null
        picture = 0
        pictureTexture = 0
        widthPx = 0
        heightPx = 0
        if (request == null && before != null) request = Request(before.stage) {}
        try {
            // Drawing comes before background work when both want the processor.
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        } catch (e: SecurityException) {
            // Some phones refuse; drawing still works.
        }
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        buffer = ids[0]
        GLES30.glGenVertexArrays(1, ids, 0)
        array = ids[0]
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        val stride = Scene.FLOATS_PER_VERTEX * 4
        var offset = 0
        for ((slot, size) in intArrayOf(2, 4, 4, 1).withIndex()) {
            GLES30.glEnableVertexAttribArray(slot)
            GLES30.glVertexAttribPointer(slot, size, GLES30.GL_FLOAT, false, stride, offset)
            offset += size * 4
        }
        listener.onGpu(GLES30.glGetString(GLES30.GL_RENDERER) ?: "Unknown GPU")
        startClocks()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        // Coming back from an app gives the same size again. The saved picture is still good then.
        if (width == widthPx && height == heightPx) return
        widthPx = width
        heightPx = height
        val now = loaded ?: return
        loaded = null
        if (request == null) request = Request(now.stage) {}
        release(now)
    }

    /** Builds a requested theme next to the one on screen, and swaps them only if everything worked. */
    private fun answerRequest() {
        val r = request ?: return
        request = null
        val fresh = Loaded(r.stage, r.stage.theme.glassSource ?: engineGlass)
        try {
            // With the same glass as now there is nothing to compile.
            loaded?.takeIf { it.glassSource == fresh.glassSource }?.let { fresh.glass.putAll(it.glass) }
            compile(fresh, quality)
            fresh.icons = loadIcons(r.stage.icons)
            val same = loaded?.takeIf { sameWallpaper(it.stage.theme, r.stage.theme) }
            fresh.wall = same?.wall ?: paintWallpaper(r.stage.theme)
            val backdrop = if (same == null) readBackdrop(fresh.wall) else null
            synchronized(r.stage.scene) { r.stage.scene.resize(widthPx / density, heightPx / density) }
            if (picture == 0 || pictureWidth != widthPx || pictureHeight != heightPx) makePicture()
            backdrop?.let { listener.onBackdrop(it) }
        } catch (e: Exception) {
            loaded?.let {
                fresh.glass.values.removeAll(it.glass.values)
                if (fresh.wall == it.wall) fresh.wall = 0
            }
            release(fresh)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            r.done(e.message ?: e.toString())
            return
        }
        loaded?.let { old ->
            old.glass.values.removeAll(fresh.glass.values)
            if (old.wall == fresh.wall) old.wall = 0
            release(old)
        }
        loaded = fresh
        drawnQuality = -1
        lastFrame = 0L
        r.done(null)
    }

    private fun release(old: Loaded) {
        for (g in old.glass.values) GLES30.glDeleteProgram(g.program)
        old.glass.clear()
        for (id in intArrayOf(old.wall, old.icons)) {
            if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        answerRequest()
        val now = System.nanoTime()
        val show = loaded
        if (show == null) {
            GLES30.glClearColor(0.047f, 0.188f, 0.22f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            listener.onIdle()
            return
        }
        val scene = show.stage.scene
        val dt = frameTime(now)
        val stillMoving: Boolean
        var tiles = 0
        var plain = 0
        var share = 0f
        var box = NO_BOX

        var q = quality
        if (q != drawnQuality) {
            try {
                compile(show, q)
            } catch (e: Exception) {
                // This version of the glass does not work here, so stay with the one that does.
                q = drawnQuality
                quality = q
            }
        }
        synchronized(scene) {
            if (q != drawnQuality) {
                drawnQuality = q
                scene.repaintAll()
            }
            scene.advance(dt)
            stillMoving = scene.active
            tiles = scene.vertexCount
            plain = scene.plainVertices
            share = scene.redrawn
            if (tiles > 0) {
                box = pixelBox(scene)
                upload(scene, tiles * Scene.FLOATS_PER_VERTEX)
                for (pool in 0..1) setUniforms(show.glass.getValue(q * 2 + pool), scene)
            }
        }

        val timed = timing && beginClock()
        if (tiles > 0) {
            // Update only the changed part of the saved picture.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, picture)
            GLES30.glViewport(0, 0, widthPx, heightPx)
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glScissor(box[0], box[1], box[2], box[3])
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, show.wall)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, show.icons)
            GLES30.glBindVertexArray(array)
            if (plain > 0) {
                GLES30.glUseProgram(show.glass.getValue(q * 2).program)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, plain)
            }
            if (tiles > plain) {
                GLES30.glUseProgram(show.glass.getValue(q * 2 + 1).program)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, plain, tiles - plain)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        // Copy the finished picture to the screen.
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, picture)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glBlitFramebuffer(
            0, 0, widthPx, heightPx, 0, 0, widthPx, heightPx, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (timed) endClock()
        readClocks()

        listener.onFrame(scene, now, System.nanoTime() - now, share)
        if (stillMoving) {
            lastFrame = now
        } else {
            lastFrame = 0L
            listener.onIdle()
        }
    }

    /** Time since the last frame, rounded to whole screen refreshes so small timing noise does not show. */
    private fun frameTime(now: Long): Float {
        val one = 1f / refreshHz
        if (lastFrame == 0L) return one
        val dt = (now - lastFrame) / 1e9f
        val refreshes = Math.round(dt / one).coerceAtLeast(1)
        return if (abs(dt - refreshes * one) < one * 0.3f) refreshes * one else dt
    }

    private fun pixelBox(scene: Scene): IntArray {
        val x0 = floor(scene.dirtyLeft * density).toInt().coerceIn(0, widthPx)
        val y0 = floor(scene.dirtyTop * density).toInt().coerceIn(0, heightPx)
        val x1 = ceil(scene.dirtyRight * density).toInt().coerceIn(0, widthPx)
        val y1 = ceil(scene.dirtyBottom * density).toInt().coerceIn(0, heightPx)
        return intArrayOf(x0, heightPx - y1, x1 - x0, y1 - y0)
    }

    private fun upload(scene: Scene, used: Int) {
        if (staging.capacity() < used) staging = floats(scene.vertices.size)
        staging.clear()
        staging.put(scene.vertices, 0, used)
        staging.flip()
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, used * 4, staging, GLES30.GL_STREAM_DRAW)
    }

    /** One compiled version of glass.glsl, with the places of its inputs. */
    private class Glass(val program: Int) {
        private fun find(name: String) = GLES30.glGetUniformLocation(program, name)
        val blob = find("uBlob")
        val warp = find("uWarp")
        val shape = find("uShape")
        val color = find("uColor")
        val pool = find("uPool")
        val wave = find("uWave")
        val size = find("uSize")
        val px = find("uPx")
        val merge = find("uMerge")
        val bend = find("uBend")
        val blur = find("uBlur")
        val split = find("uSplit")
        val tint = find("uTint")
        val edge = find("uEdge")
        val wall = find("uWall")
        val glyphs = find("uGlyphs")
    }

    /** Compiles the two versions of the glass that a quality needs, unless they are ready. */
    private fun compile(into: Loaded, quality: Int) {
        for (pool in 0..1) {
            if (quality * 2 + pool in into.glass) continue
            val source = into.glassSource
            val firstLine = source.indexOf('\n') + 1
            // The last line keeps line numbers in error messages the same as in the file.
            val switches = "#define QUALITY $quality\n#define POOL $pool\n#define MAX_BLOBS ${Scene.MAX}\n#line 2\n"
            val full = source.substring(0, firstLine) + switches + source.substring(firstLine)
            into.glass[quality * 2 + pool] = Glass(program("glass.glsl", TILE_VERTEX, full))
        }
    }

    private fun setUniforms(u: Glass, scene: Scene) {
        val g = scene.theme.glass
        GLES30.glUseProgram(u.program)
        GLES30.glUniform4fv(u.blob, Scene.MAX, scene.blob, 0)
        GLES30.glUniform4fv(u.warp, Scene.MAX, scene.warp, 0)
        GLES30.glUniform4fv(u.shape, Scene.MAX, scene.shape, 0)
        GLES30.glUniform4fv(u.color, Scene.MAX, scene.color, 0)
        GLES30.glUniform4fv(u.pool, 1, scene.pool, 0)
        GLES30.glUniform4fv(u.wave, 1, scene.wave, 0)
        GLES30.glUniform2f(u.size, scene.width, scene.height)
        GLES30.glUniform1f(u.px, density)
        GLES30.glUniform1f(u.merge, g.merge)
        GLES30.glUniform1f(u.bend, g.bend)
        GLES30.glUniform1f(u.blur, g.blur)
        GLES30.glUniform1f(u.split, g.rainbow)
        GLES30.glUniform1f(u.tint, g.tint)
        GLES30.glUniform1f(u.edge, g.edge)
        GLES30.glUniform1i(u.wall, 0)
        GLES30.glUniform1i(u.glyphs, 1)
    }

    // ---- the graphics chip's own clock ----

    private fun startClocks() {
        clocks = IntArray(0)
        clockNext = 0
        clockWaiting = 0
        val extras = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if ("GL_EXT_disjoint_timer_query" !in extras) return
        clocks = IntArray(8)
        GLES30.glGenQueries(clocks.size, clocks, 0)
    }

    private fun beginClock(): Boolean {
        if (clocks.isEmpty() || clockWaiting == clocks.size) return false
        GLES30.glBeginQuery(TIME_ELAPSED, clocks[clockNext])
        if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            clocks = IntArray(0)
            return false
        }
        return true
    }

    private fun endClock() {
        GLES30.glEndQuery(TIME_ELAPSED)
        clockNext = (clockNext + 1) % clocks.size
        clockWaiting++
    }

    private fun readClocks() {
        while (clockWaiting > 0) {
            val id = clocks[(clockNext - clockWaiting + clocks.size) % clocks.size]
            GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT_AVAILABLE, answer, 0)
            if (answer[0] == 0) return
            GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT, answer, 0)
            clockWaiting--
            listener.onGpuTime(answer[0].toLong() and 0xFFFFFFFFL)
        }
    }

    private val answer = IntArray(1)

    /** The saved picture of the whole screen. Only its changed parts are drawn again. */
    private fun makePicture() {
        val ids = IntArray(1)
        if (picture != 0) {
            ids[0] = picture
            GLES30.glDeleteFramebuffers(1, ids, 0)
            ids[0] = pictureTexture
            GLES30.glDeleteTextures(1, ids, 0)
        }
        GLES30.glGenTextures(1, ids, 0)
        pictureTexture = ids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pictureTexture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, widthPx, heightPx)
        GLES30.glGenFramebuffers(1, ids, 0)
        picture = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, picture)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, pictureTexture, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Screen picture failed (code $status)" }
        pictureWidth = widthPx
        pictureHeight = heightPx
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /** Paints the wallpaper once, then makes the smaller copies that the glass uses for blur. */
    private fun paintWallpaper(theme: Theme): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val wall = ids[0]
        try {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, wall)
            smooth()
            val source = theme.wallpaperSource
            if (source != null) drawWallpaper(source, wall) else pictureWallpaper(theme.wallpaperImage!!)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, wall)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        } catch (e: Exception) {
            GLES30.glDeleteTextures(1, ids, 0)
            throw e
        }
        return wall
    }

    private fun sameWallpaper(a: Theme, b: Theme) =
        a.wallpaperSource == b.wallpaperSource && a.wallpaperImage.contentEquals(b.wallpaperImage)

    /** Reads one of the small copies of the wallpaper back from the graphics chip and blurs it. */
    private fun readBackdrop(wall: Int): Bitmap {
        var level = 0
        while (widthPx shr level > 150) level++
        val w = maxOf(widthPx shr level, 1)
        val h = maxOf(heightPx shr level, 1)
        val bytes = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, wall, level
        )
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteFramebuffers(1, ids, 0)
        val pixels = IntArray(w * h) {
            val r = bytes.get(it * 4).toInt() and 255
            val g = bytes.get(it * 4 + 1).toInt() and 255
            val b = bytes.get(it * 4 + 2).toInt() and 255
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        repeat(3) { Blur.soften(pixels, w, h, 4) }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(pixels, 0, w, 0, 0, w, h) }
    }

    private fun drawWallpaper(source: String, wall: Int) {
        val painter = program("wallpaper.glsl", FULL_VERTEX, source)
        var levels = 1
        while (maxOf(widthPx, heightPx) shr levels > 0) levels++
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, widthPx, heightPx)
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, wall, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glViewport(0, 0, widthPx, heightPx)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glUseProgram(painter)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(painter, "uSize"), widthPx / density, heightPx / density)
            GLES30.glBindVertexArray(0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteFramebuffers(1, ids, 0)
        GLES30.glDeleteProgram(painter)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Wallpaper surface failed (code $status)" }
    }

    /** Fills the screen with a picture file, cutting off what does not fit. */
    private fun pictureWallpaper(file: ByteArray) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(file, 0, file.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) throw ThemeProblem("wallpaper", "this file is not a picture")
        val options = BitmapFactory.Options()
        options.inSampleSize = 1
        while (size.outWidth / (options.inSampleSize * 2) >= widthPx &&
            size.outHeight / (options.inSampleSize * 2) >= heightPx
        ) options.inSampleSize *= 2
        val photo = BitmapFactory.decodeByteArray(file, 0, file.size, options)
            ?: throw ThemeProblem("wallpaper", "this picture could not be opened")
        val fitted = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val scale = maxOf(widthPx / photo.width.toFloat(), heightPx / photo.height.toFloat())
        val left = (widthPx - photo.width * scale) / 2f
        val top = (heightPx - photo.height * scale) / 2f
        Canvas(fitted).drawBitmap(
            photo, null, RectF(left, top, left + photo.width * scale, top + photo.height * scale),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        photo.recycle()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, fitted, 0)
        fitted.recycle()
    }

    private fun loadIcons(icons: IconSheet): Int {
        val sheet = icons.paint()
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        smooth()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, sheet, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        sheet.recycle()
        return ids[0]
    }

    private fun smooth() {
        val t = GLES30.GL_TEXTURE_2D
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun program(file: String, vertex: String, fragment: String): Int {
        val v = shader(file, GLES30.GL_VERTEX_SHADER, vertex)
        val f = try {
            shader(file, GLES30.GL_FRAGMENT_SHADER, fragment)
        } catch (e: ThemeProblem) {
            GLES30.glDeleteShader(v)
            throw e
        }
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v)
        GLES30.glAttachShader(id, f)
        GLES30.glLinkProgram(id)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(id)
            GLES30.glDeleteProgram(id)
            throw ThemeProblem(file, "the shader does not link. ${log.trim()}")
        }
        return id
    }

    private fun shader(file: String, type: Int, source: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, source)
        GLES30.glCompileShader(id)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(id)
            GLES30.glDeleteShader(id)
            throw ThemeProblem(file, "the shader has a mistake. ${log.trim().take(400)}")
        }
        return id
    }

    companion object {
        /** GL_TIME_ELAPSED_EXT, from the GL_EXT_disjoint_timer_query extension. */
        private const val TIME_ELAPSED = 0x88BF

        private val NO_BOX = IntArray(4)

        private fun floats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        const val TILE_VERTEX = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec4 aNearA;
layout(location = 2) in vec4 aNearB;
layout(location = 3) in float aCount;
uniform highp vec2 uSize;
out highp vec2 vPos;
flat out highp vec4 vNearA;
flat out highp vec4 vNearB;
flat out highp float vCount;
void main() {
    vPos = aPos;
    vNearA = aNearA;
    vNearB = aNearB;
    vCount = aCount;
    gl_Position = vec4(aPos.x / uSize.x * 2.0 - 1.0, 1.0 - aPos.y / uSize.y * 2.0, 0.0, 1.0);
}
"""

        // One large triangle that covers the texture. Row 0 of the texture is the top of the screen.
        const val FULL_VERTEX = """#version 300 es
uniform highp vec2 uSize;
out highp vec2 vPos;
void main() {
    vec2 at = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vPos = at * uSize;
    gl_Position = vec4(at * 2.0 - 1.0, 0.0, 1.0);
}
"""
    }
}

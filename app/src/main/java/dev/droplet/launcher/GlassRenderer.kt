package dev.droplet.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Debug
import android.os.Process
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin

/** One home page: its droplets and their pictures. [look] tells whether a new version of it would be any different. */
class HomePage(val look: List<String>, val scene: Scene, val icons: IconSheet)

/** A theme that is ready to draw, with all its pages. A page that did not change is the same object as before. */
class Stage(val theme: Theme, val pages: List<HomePage>)

/** Draws a [Stage]. Runs on the GL thread. */
class GlassRenderer(
    private val density: Float,
    private val engineGlass: String,
    private val engineLight: String,
    private val listener: Listener
) : GLSurfaceView.Renderer {

    interface Listener {
        fun onGpu(name: String)
        fun onFrame(scene: Scene, nowNanos: Long, cpuNanos: Long, redrawn: Float)
        fun onGpuTime(nanos: Long)
        fun onIdle()

        /** The pages began to move, or came to rest. From then on [GlassRenderer.rest] may be called. */
        fun onSlide(moving: Boolean)

        /** A small blurred copy of a new wallpaper, for the pages that open over the home screen. */
        /** The wallpaper has changed. [soft] is small and blurred, [sharp] is a half or a quarter as large as the screen. */
        fun onBackdrop(soft: Bitmap, sharp: Bitmap)
    }

    /** 2 is full glass, 1 is lite, 0 is flat colour. */
    @Volatile var quality = 2

    /** 0 is clearer glass than the theme's, 1 is the theme's own, 2 is more frosted. */
    @Volatile var clarity = 1

    /** The light on the glass. It can change in every frame. */
    val light = Light()

    /** While true, asks the graphics chip how long each frame took. This does not slow it down. */
    @Volatile var timing = false

    /** Frames per second the screen can show. Used to keep motion even. */
    /** How often the screen refreshes: what the phone says, unless the pictures come in another rhythm. */
    val rhythm = Rhythm()
    var refreshHz: Float
        get() = rhythm.hz
        set(value) {
            rhythm.told = value
        }

    private class Request(val stage: Stage, val done: (String?) -> Unit)

    /** Everything on the graphics chip that belongs to one page. */
    private class Drawn {
        var icons = 0

        /** What the page's glass is like at every point (see glass.glsl), and how many of the [PARTS] strips are painted. */
        var frame = 0
        var lens = 0
        var over = 0
        var parts = 0

        /** The names and texts of the page, for while it moves. */
        var front = 0
        var frontTall = 1f
    }

    /** Everything on the graphics chip that belongs to one theme. */
    private class Loaded(val stage: Stage, val glassSource: String, val lightSource: String) {
        val glass = HashMap<Int, Glass>()
        val lamps = HashMap<Int, Lamp>()
        val drawn = IdentityHashMap<HomePage, Drawn>()
        var wall = 0

        /** A small blurred copy of the wallpaper, for the sheet with all apps. */
        var soft = 0

        /** Your picture as it is, while you try it as a wallpaper, and how it lies on [wall] right now. */
        var photo = 0
        var photoWide = 1
        var photoHigh = 1
        var look: WallLook? = null
    }

    /** A row of the list of apps that is on the graphics chip. */
    private class RowDrawn(val number: Int, val look: String, val scene: Scene, var shelf: Shelf)

    /**
     * Room for one row of the list on the graphics chip. Each has pictures of its own, because a picture that the chip
     * is still drawing from cannot be changed without waiting for it.
     */
    private class Place(val lens: Int, val over: Int, val front: Int, val icons: Int, val frame: Int) {
        /** The last picture that shows this row. */
        var usedAt = -9L

        /** Something is written above the names: a badge. */
        var badged = false
    }

    /**
     * The rows of the list that are on screen, and a few more. Row 0 comes first, and after the last place the next row
     * takes the first one again, so scrolling only ever paints the rows that come into view.
     */
    private class Ring(val theme: Theme, val width: Int, val rowHeight: Int, val columns: Int, val places: List<Place>) {
        val size = places.size
        private val rows = arrayOfNulls<RowDrawn>(size)

        // The finger asks for rows on another thread than the drawing.
        @Synchronized operator fun get(number: Int): RowDrawn? = rows[number % size]?.takeIf { it.number == number }
        @Synchronized fun put(row: RowDrawn) { rows[row.number % size] = row }
        @Synchronized fun clear(place: Int) { rows[place] = null }

        /** The row that is on its way to the graphics chip, or null. */
        var making: Making? = null

        /** Rows that are being drawn in the background, by their numbers. */
        val asked = HashMap<Int, Asked>()

        @Synchronized fun forget() {
            rows.fill(null)
            making = null
        }
    }

    private class Asked(val look: String, val shelf: Shelf, val result: Future<RowPictures>)

    /** A row with everything drawn. What is left are three short steps on the graphics chip, one for each picture. */
    private class Making(val number: Int, val look: String, val shelf: Shelf, val pictures: RowPictures) {
        var step = 0
    }

    /** Icons and names take the processor a while, so they are drawn here and not between two pictures. */
    private val artist = Executors.newSingleThreadExecutor { job -> 
        Thread(job, "rows").apply {
            priority = Thread.NORM_PRIORITY - 1
            isDaemon = true
        }
    }

    val pager = Pager()

    /** Keeps showing the moving picture after a swipe, until the still one is ready behind it. */
    @Volatile private var holding = false
    private var wasMoving = false

    /** True while pages move or are being painted ahead, so the drawing should not stop. */
    @Volatile var busy = false
        private set

    /** Swipes without stopping, for the speed test. */
    @Volatile var slideTest = false
        set(value) {
            field = value
            testTime = 0f
        }

    /** Scrolls the list of all apps up and down without stopping, for the speed test. */
    @Volatile var listTest = false
        set(value) {
            field = value
            testTime = 0f
        }
    private var listTested = false
    private var testTime = 0f

    private fun scrollTest(apps: Shelf, dt: Float) {
        testTime += dt
        sheet.top = (110 * density).toInt()
        val end = apps.rows * ShelfBlock.rowPixels(apps, heightPx) + sheet.top - heightPx
        sheet.scroll = (0.5f - 0.5f * cos(testTime * 1.3f)) * end.coerceAtLeast(0) / density
        sheet.share = 1f
        sheet.out = heightPx / density
    }
    private val fronts = ConcurrentHashMap<HomePage, Bitmap>()
    private val fronted: MutableSet<HomePage> = Collections.newSetFromMap(ConcurrentHashMap())
    @Volatile private var guest: Pair<HomePage, Bitmap>? = null

    /** The texts of a page as a picture. Its row 0 is the top of the screen. */
    fun front(page: HomePage, picture: Bitmap) {
        fronts[page] = picture
        fronted.add(page)
    }

    /** False once the texts of a page have to be given again. */
    fun hasFront(page: HomePage) = page in fronted

    /** The picture of a droplet that is about to visit a page. */
    fun guest(page: HomePage, picture: Bitmap) {
        guest = page to picture
    }

    /** The still texts are on screen again, so the moving picture can go. */
    fun rest() {
        holding = false
    }

    @Volatile private var request: Request? = null
    private var loaded: Loaded? = null
    private var drawnQuality = -1
    private var drawnClarity = -1

    /** The page that was on screen in the frame before. */
    private var shown: Scene? = null
    private var clocks = IntArray(0)
    private var clockNext = 0
    private var clockWaiting = 0
    private var buffer = 0
    private var array = 0

    /** Rectangles of the screen, for the light. */
    private var areaBuffer = 0
    private var areaArray = 0
    private var corners: FloatBuffer = floats(0)
    private var plainWall = 0
    private var widthPx = 0
    private var heightPx = 0
    private var lastFrame = 0L
    private var staging: FloatBuffer = floats(0)

    /**
     * Shows a theme from the next frame on. [done] gets null if it worked.
     * If it gets a message instead, the theme before it stays on screen.
     */
    fun show(stage: Stage, done: (String?) -> Unit) {
        val skipped = synchronized(waitingRoom) { request.also { request = Request(stage, done) } }
        // A newer one came before this could be drawn. Whoever waits for it can go on.
        skipped?.done?.invoke(null)
    }

    // ---- for the page with all apps ----

    /** What is on that page, and where the page is. */
    @Volatile var shelf: Shelf? = null
    val sheet = Sheet()
    @Volatile private var ring: Ring? = null

    /** The droplets of a row of that page, if they are ready. */
    fun shelfRow(number: Int): Scene? = ring?.get(number)?.scene

    /** Counts the pictures that page asked for, and the last one after which nothing moved any more. */
    @Volatile private var asked = 0
    @Volatile private var restedAt = 0

    /** False while something still moves by itself, so another picture is needed. */
    val rested: Boolean get() = restedAt == asked

    /** Call before asking for a picture. */
    fun expect() {
        asked++
    }

    private val waitingRoom = Any()

    /** True while a theme or another look of the wallpaper is waiting for the next frame. */
    val waiting: Boolean get() = request != null || trial !== tried || copying != null

    /** Gets the wallpaper as it is on screen, with the next picture. It is called on the drawing thread. */
    @Volatile private var copying: ((Bitmap) -> Unit)? = null

    fun copyWallpaper(then: (Bitmap) -> Unit) {
        copying = then
    }

    /** While true, a theme with a picture of yours keeps the whole picture at hand, so [trial] can move it at once. */
    @Volatile var trying = false

    /** How the picture should lie from the next frame on, or null for the way the theme has it. */
    @Volatile var trial: WallLook? = null
    @Volatile private var tried: WallLook? = null

    private fun tryLook(show: Loaded) {
        val wish = trial
        tried = wish
        if (wish == null || show.photo == 0 || wish == show.look) return
        show.look = wish
        paintPhoto(show, show.stage.theme)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Anything made earlier is gone, so load the current theme again.
        val before = loaded
        loaded = null
        ring = null
        photoProgram = 0
        fronts.clear()
        fronted.clear()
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
        GLES30.glGenBuffers(1, ids, 0)
        areaBuffer = ids[0]
        GLES30.glGenVertexArrays(1, ids, 0)
        areaArray = ids[0]
        GLES30.glBindVertexArray(areaArray)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, areaBuffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        plainWall = program("the wallpaper", AREA_VERTEX, PLAIN_FRAGMENT)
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
        val r = synchronized(waitingRoom) { request.also { request = null } } ?: return
        val theme = r.stage.theme
        val fresh = Loaded(r.stage, theme.glassSource?.takeIf { isNew(it) } ?: engineGlass, theme.lightSource ?: engineLight)
        val old = loaded
        try {
            // With the same glass as now there is nothing to compile.
            old?.takeIf { it.glassSource == fresh.glassSource }?.let { fresh.glass.putAll(it.glass) }
            old?.takeIf { it.lightSource == fresh.lightSource }?.let { fresh.lamps.putAll(it.lamps) }
            compile(fresh, quality)
            // Pages that did not change keep their pictures.
            for (page in r.stage.pages) {
                val before = old?.drawn?.get(page)
                if (before != null) {
                    fresh.drawn[page] = before
                    continue
                }
                synchronized(page.scene) { page.scene.resize(widthPx / density, heightPx / density) }
                // The droplets go on from where they are now.
                old?.stage?.pages?.getOrNull(r.stage.pages.indexOf(page))?.let { from ->
                    if (from in r.stage.pages) return@let
                    synchronized(from.scene) { synchronized(page.scene) { page.scene.continueFrom(from.scene) } }
                }
            }
            val same = old?.takeIf { sameWallpaper(it, r.stage.theme) }
            if (same != null) fresh.wall = same.wall else paintWallpaper(fresh, r.stage.theme)
            fresh.look = theme.wallpaperLook
            // While a picture is being tried, only the wallpaper itself follows. The blurred copies do now.
            val backdrop = if (same == null || same.photo != 0) readBackdrop(fresh.wall) else null
            fresh.soft = if (backdrop != null) softCopy(backdrop) else same!!.soft
            drawn(fresh, r.stage.pages[pager.page.coerceAtMost(r.stage.pages.size - 1)])
            // Glass on the home screen shows the wallpaper a little blurred, and so does glass on the pages.
            backdrop?.let { listener.onBackdrop(it, readBack(fresh.wall, if (theme.glass.blur > 1.5f) 300 else 600)) }
        } catch (e: Exception) {
            old?.let {
                fresh.glass.values.removeAll(it.glass.values)
                fresh.lamps.values.removeAll(it.lamps.values)
                fresh.drawn.values.removeAll(it.drawn.values)
                if (fresh.wall == it.wall) fresh.wall = 0
                if (fresh.soft == it.soft) fresh.soft = 0
            }
            release(fresh)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            r.done(e.message ?: e.toString())
            return
        }
        old?.let {
            it.glass.values.removeAll(fresh.glass.values)
            it.lamps.values.removeAll(fresh.lamps.values)
            it.drawn.values.removeAll(fresh.drawn.values)
            if (it.wall == fresh.wall) it.wall = 0
            if (it.soft == fresh.soft) it.soft = 0
            release(it)
        }
        loaded = fresh
        pager.width = widthPx / density
        pager.count = r.stage.pages.size
        for (page in fronts.keys) if (page !in r.stage.pages) fronts.remove(page)
        lastFrame = 0L
        r.done(null)
    }

    private fun release(old: Loaded) {
        for (g in old.glass.values) GLES30.glDeleteProgram(g.program)
        for (l in old.lamps.values) GLES30.glDeleteProgram(l.program)
        old.glass.clear()
        old.lamps.clear()
        for ((page, d) in old.drawn) {
            dropPictures(page, d)
            if (d.icons != 0) GLES30.glDeleteTextures(1, intArrayOf(d.icons), 0)
        }
        old.drawn.clear()
        for (id in intArrayOf(old.wall, old.soft, old.photo)) if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
    }

    private fun dropPictures(page: HomePage, d: Drawn) {
        fronted.remove(page)
        fronts.remove(page)
        if (d.frame != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(d.frame), 0)
        for (id in intArrayOf(d.lens, d.over, d.front)) if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
        d.frame = 0
        d.lens = 0
        d.over = 0
        d.front = 0
        d.parts = 0
    }

    /** The page's things on the graphics chip, made now if they are not there yet. */
    private fun drawn(of: Loaded, page: HomePage): Drawn {
        val d = of.drawn.getOrPut(page) { Drawn() }
        if (d.icons == 0) d.icons = loadIcons(page.icons)
        if (d.frame == 0) makePicture(d)
        return d
    }

    override fun onDrawFrame(gl: GL10?) {
        val turn = asked
        answerRequest()
        val now = System.nanoTime()
        val show = loaded
        if (show == null) {
            GLES30.glClearColor(0.047f, 0.188f, 0.22f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            restedAt = turn
            listener.onIdle()
            return
        }
        copying?.let {
            copying = null
            it(readBack(show.wall, Int.MAX_VALUE))
        }
        val pages = show.stage.pages
        val here = pages[pager.page.coerceIn(pages.indices)]
        val scene = here.scene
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
        val clear = clarity
        if (q != drawnQuality || clear != drawnClarity) {
            drawnQuality = q
            drawnClarity = clear
            for (d in show.drawn.values) d.parts = 0
            ring?.forget()
        }
        tryLook(show)
        val drawn = drawn(show, here)
        guest?.let { (page, picture) ->
            guest = null
            show.drawn[page]?.let { putGuest(it, picture) }
        }
        // The water in the dock is on every page, so it goes on from where it is.
        shown?.let { before -> if (before !== scene) synchronized(before) { synchronized(scene) { scene.takeWater(before) } } }
        shown = scene
        light.push(if (slideTest) 20f * sin(testTime * 2.6f) else if (pager.moving) pager.bend else 0f)
        val lit = light.advance(dt * 1000f)
        synchronized(scene) {
            scene.tip(light.sway)
            if (drawn.parts < PARTS) {
                drawn.parts = PARTS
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
        // Update only the changed part of the saved picture.
        if (tiles > 0) paintTiles(show, drawn.frame, drawn.icons, q, plain, tiles, box)

        val moves = slideTest || listTest || pager.advance(dt * 1000f)
        if (wasMoving && !moves) holding = true
        val sliding = moves || holding
        val apps = shelf?.takeIf { it.theme === show.stage.theme }
        if (listTest && apps != null) {
            listTested = true
            scrollTest(apps, dt)
        } else if (listTested) {
            // Nobody has pulled this page out, so it goes away as it came.
            listTested = false
            sheet.out = 0f
            sheet.share = 0f
            sheet.scroll = 0f
        }
        val covered = apps != null && sheet.out > 0f
        pictures++
        // Before the drawing begins, because a change of plans in the middle of a picture is slow on a phone's chip.
        val next = covered && !rowsMoved && shelfAhead(show, apps!!, q)
        var rowsMove = false
        if (covered) {
            share = 1f
            rowsMove = cover(show, drawn, apps!!, dt, q)
        } else if (sliding) {
            share = 1f
            slide(show, drawn, dt, q)
        } else {
            shine(show, drawn, scene, q)
        }
        if (timed) endClock()
        readClocks()

        if (moves != wasMoving) {
            wasMoving = moves
            listener.onSlide(moves)
        }

        listener.onFrame(scene, now, System.nanoTime() - now, share)
        // With nothing else to do, paint what may come next, a little at a time.
        val ahead = if (covered) {
            next || rowsMoved
        } else {
            !stillMoving && !sliding && (paintAhead(show, q) || apps != null && shelfAhead(show, apps, q))
        }
        rowsMoved = rowsMove
        busy = sliding || ahead || lit || rowsMove
        if (!stillMoving && !busy) restedAt = turn
        if (stillMoving || busy) {
            lastFrame = now
        } else {
            lastFrame = 0L
            listener.onIdle()
        }
    }

    /** Draws a page that is at rest: the wallpaper, bent and lit by what is saved about its glass. */
    private fun shine(show: Loaded, page: Drawn, scene: Scene, q: Int) {
        val lamp = show.lamps.getValue(q * MODES + STILL)
        begin(lamp, show, page)
        // A theme with a light of its own may change the bare wallpaper too, so it gets the whole screen.
        if (show.lightSource !== engineLight) return finish()
        val glass: Int
        val plain: Int
        synchronized(scene) {
            place(scene.split(), scene.glassAreas + scene.plainAreas)
            glass = scene.glassAreas * 6
            plain = scene.plainAreas * 6
        }
        if (glass > 0) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, glass)
        if (plain > 0) {
            GLES30.glUseProgram(plainWall)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(plainWall, "uSize"), widthPx / density, heightPx / density)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(plainWall, "uWall"), 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, glass, plain)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** Gets rectangles of left, top, right, bottom ready to draw. */
    private fun place(areas: FloatArray, count: Int) {
        val need = count * 12
        if (corners.capacity() < need) corners = floats(need)
        corners.clear()
        for (i in 0 until count) {
            val l = areas[i * 4]
            val t = areas[i * 4 + 1]
            val r = areas[i * 4 + 2]
            val b = areas[i * 4 + 3]
            corners.put(l).put(t).put(r).put(t).put(l).put(b)
            corners.put(l).put(b).put(r).put(t).put(r).put(b)
        }
        corners.flip()
        GLES30.glBindVertexArray(areaArray)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, areaBuffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, need * 4, corners, GLES30.GL_STREAM_DRAW)
    }

    private val whole = FloatArray(4)

    /** Sets everything that does not depend on whether the pages move. */
    private fun begin(lamp: Lamp, show: Loaded, here: Drawn) {
        val g = show.stage.theme.glass
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, widthPx, heightPx)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(lamp.program)
        GLES30.glUniform2f(lamp.size, widthPx / density, heightPx / density)
        GLES30.glUniform4f(lamp.glass, g.bend, g.blur * BLUR[drawnClarity], g.rainbow, g.edge)
        synchronized(light) {
            GLES30.glUniform4fv(lamp.light, 1, light.look, 0)
            GLES30.glUniform2f(lamp.lean, light.lean[0], light.lean[1])
            GLES30.glUniform4fv(lamp.touch, 2, light.touch, 0)
        }
        bind(0, show.wall)
        bind(1, here.lens)
        bind(2, here.over)
        for ((i, place) in lamp.pictures.withIndex()) if (place >= 0) GLES30.glUniform1i(place, i)
    }

    private fun finish() {
        whole[2] = widthPx / density
        whole[3] = heightPx / density
        place(whole, 1)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** Paints tiles into a saved picture, or only into the part of it that begins at [bottom] and is [tall] pixels high. */
    private fun paintTiles(
        show: Loaded, frame: Int, icons: Int, q: Int, plain: Int, tiles: Int, box: IntArray, bottom: Int = 0, tall: Int = heightPx
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
        GLES30.glViewport(0, bottom, widthPx, tall)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(box[0], box[1], box[2], box[3])
        GLES30.glDisable(GLES30.GL_BLEND)
        bind(1, icons)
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
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun bind(unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    }

    // ---- pages that move ----

    /** Paints strips [from] until [to] of a page that is not on screen. */
    private fun paintStrips(show: Loaded, page: HomePage, d: Drawn, q: Int, from: Int, to: Int) {
        val scene = page.scene
        val tiles: Int
        val plain: Int
        synchronized(scene) {
            if (from == 0) {
                scene.repaintAll()
                scene.advance(0f)
            }
            tiles = scene.vertexCount
            plain = scene.plainVertices
            if (tiles == 0) {
                // Someone else moved this page on in the meantime, so begin again.
                d.parts = 0
                return
            }
            upload(scene, tiles * Scene.FLOATS_PER_VERTEX)
            for (pool in 0..1) setUniforms(show.glass.getValue(q * 2 + pool), scene)
        }
        val y0 = heightPx * from / PARTS
        val y1 = heightPx * to / PARTS
        paintTiles(show, d.frame, d.icons, q, plain, tiles, intArrayOf(0, y0, widthPx, y1 - y0))
        d.parts = to
    }

    /** Paints what changed on a page that is ready but not on screen. False if nothing did. */
    private fun touchUp(show: Loaded, page: HomePage, d: Drawn, q: Int): Boolean {
        val scene = page.scene
        val tiles: Int
        val plain: Int
        val box: IntArray
        synchronized(scene) {
            if (!scene.active) return false
            scene.advance(0.016f)
            tiles = scene.vertexCount
            plain = scene.plainVertices
            if (tiles == 0) return true
            box = pixelBox(scene)
            upload(scene, tiles * Scene.FLOATS_PER_VERTEX)
            for (pool in 0..1) setUniforms(show.glass.getValue(q * 2 + pool), scene)
        }
        paintTiles(show, d.frame, d.icons, q, plain, tiles, box)
        return true
    }

    /** One small step towards having the neighbours ready. False if there is nothing left to do. */
    private fun paintAhead(show: Loaded, q: Int): Boolean {
        val pages = show.stage.pages
        if (pages.size < 2) return false
        for ((i, page) in pages.withIndex()) {
            val d = show.drawn[page]
            if (abs(i - pager.page) > 1) {
                // Far away pages give their memory back.
                if (d != null && d.frame != 0) dropPictures(page, d)
                continue
            }
            if (d == null || d.frame == 0) {
                drawn(show, page)
                return true
            }
            if (d.parts < PARTS) {
                paintStrips(show, page, d, q, d.parts, d.parts + 1)
                return true
            }
            if (takeFront(page, d)) return true
            if (i != pager.page && touchUp(show, page, d, q)) return true
        }
        return false
    }

    private fun takeFront(page: HomePage, d: Drawn): Boolean {
        val picture = fronts.remove(page) ?: return false
        if (d.front != 0) GLES30.glDeleteTextures(1, intArrayOf(d.front), 0)
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        d.front = ids[0]
        d.frontTall = picture.height / heightPx.toFloat()
        bind(0, d.front)
        plainEdges()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, picture, 0)
        return true
    }

    private fun putGuest(d: Drawn, picture: Bitmap) {
        if (d.icons == 0) return
        bind(0, d.icons)
        val at = IconSheet.CELL
        GLUtils.texSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, Scene.GUEST_CELL % IconSheet.SIDE * at, Scene.GUEST_CELL / IconSheet.SIDE * at, picture
        )
        // Its shadow comes from the smaller copies of the sheet.
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }

    /** Draws the two pages that a swipe shows, next to each other over the still wallpaper. */
    private fun slide(show: Loaded, here: Drawn, dt: Float, q: Int) {
        val pages = show.stage.pages
        var at = pager.at
        var bend = pager.bend
        if (slideTest) {
            testTime += dt
            at = 0.5f - 0.5f * cos(testTime * 2.6f)
            bend = 20f * sin(testTime * 2.6f)
        }
        val first = floor(at).toInt()
        val sides = Array(2) { side ->
            // With a single page, the speed test shows that page twice.
            val page = pages.getOrNull(first + side) ?: if (slideTest) pages[0] else null
            page?.let {
                val d = drawn(show, it)
                if (d.parts < PARTS) paintStrips(show, it, d, q, 0, PARTS) else if (d !== here) touchUp(show, it, d, q)
                takeFront(it, d)
                d
            }
        }
        val theme = show.stage.theme
        val lamp = show.lamps.getValue(q * MODES + SLIDE)
        begin(lamp, show, here)
        GLES30.glUniform4f(lamp.slide, at - first, bend, pager.fingerY, theme.home.split * heightPx / density / theme.home.height)
        GLES30.glUniform4f(
            lamp.has, if (sides[0] != null) 1f else 0f, if (sides[1] != null) 1f else 0f,
            sides[0]?.takeIf { it.front != 0 }?.let { 1f / it.frontTall } ?: 0f,
            sides[1]?.takeIf { it.front != 0 }?.let { 1f / it.frontTall } ?: 0f
        )
        for ((i, side) in sides.withIndex()) {
            bind(3 + i * 3, side?.lens ?: here.lens)
            bind(4 + i * 3, side?.over ?: here.over)
            bind(5 + i * 3, side?.front?.takeIf { it != 0 } ?: here.over)
        }
        finish()
    }

    /** One compiled version of light.glsl, with the places of its inputs. */
    private class Lamp(val program: Int) {
        private fun find(name: String) = GLES30.glGetUniformLocation(program, name)
        val size = find("uSize")
        val glass = find("uGlass")
        val light = find("uLight")
        val lean = find("uLean")
        val touch = find("uTouch")
        val slide = find("uSlide")
        val has = find("uHas")
        val pictures = listOf(
            "uWall", "uLens", "uOver", "uLensA", "uOverA", "uFrontA", "uLensB", "uOverB", "uFrontB", "uSoft"
        ).map { find(it) }

        // For the page with all apps.
        val px = find("uPx")
        val edge = find("uEdge")
        val shade = find("uShade")
        val list = find("uList")
        val rows = find("uRows")
    }

    /** Time since the last frame, rounded to whole screen refreshes so small timing noise does not show. */
    private fun frameTime(now: Long): Float {
        val one = 1f / refreshHz
        if (lastFrame == 0L) return one
        val dt = (now - lastFrame) / 1e9f
        rhythm.add(now - lastFrame)
        val refreshes = Math.round(dt / one).coerceAtLeast(1)
        return if (abs(dt - refreshes * one) < one * 0.3f) refreshes * one else dt
    }

    private fun pixelBox(scene: Scene, tall: Int = heightPx): IntArray {
        val x0 = floor(scene.dirtyLeft * density).toInt().coerceIn(0, widthPx)
        val y0 = floor(scene.dirtyTop * density).toInt().coerceIn(0, tall)
        val x1 = ceil(scene.dirtyRight * density).toInt().coerceIn(0, widthPx)
        val y1 = ceil(scene.dirtyBottom * density).toInt().coerceIn(0, tall)
        return intArrayOf(x0, tall - y1, x1 - x0, y1 - y0)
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
        val sway = find("uSway")
        val tint = find("uTint")
        val edge = find("uEdge")
        val glyphs = find("uGlyphs")
    }

    /** Compiles the versions of the glass and the light that a quality needs, unless they are ready. */
    private fun compile(into: Loaded, quality: Int) {
        for (mode in 0 until MODES) {
            if (quality * MODES + mode in into.lamps) continue
            val switches = "#define QUALITY $quality\n#define SLIDE ${if (mode == SLIDE) 1 else 0}\n#define LIST ${if (mode == LIST) 1 else 0}\n"
            into.lamps[quality * MODES + mode] = Lamp(program("light.glsl", AREA_VERTEX, switch(into.lightSource, switches)))
        }
        for (pool in 0..1) {
            if (quality * 2 + pool in into.glass) continue
            val full = switch(into.glassSource, "#define QUALITY $quality\n#define POOL $pool\n#define MAX_BLOBS ${Scene.MAX}\n")
            into.glass[quality * 2 + pool] = Glass(program("glass.glsl", TILE_VERTEX, full))
        }
    }

    /** Puts the app's settings after the first line. Line numbers in error messages stay the same as in the file. */
    private fun switch(source: String, settings: String): String {
        val firstLine = source.indexOf('\n') + 1
        return source.substring(0, firstLine) + settings + "#line 2\n" + source.substring(firstLine)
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
        GLES30.glUniform1f(u.sway, scene.sway)
        GLES30.glUniform1f(u.tint, (g.tint * TINT[drawnClarity]).coerceAtMost(1f))
        GLES30.glUniform1f(u.edge, g.edge)
        GLES30.glUniform1i(u.glyphs, 1)
    }

    // ---- the page with all apps ----

    /** Makes room for the rows of this list, or keeps the room there is. */
    private fun ringFor(shelf: Shelf): Ring {
        val high = ShelfBlock.rowPixels(shelf, heightPx)
        val size = heightPx / high + 4
        ring?.let {
            if (it.theme === shelf.theme && it.width == widthPx && it.rowHeight == high && it.columns == shelf.columns && it.size == size) return it
            ring = null
            for (p in it.places) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(p.frame), 0)
                GLES30.glDeleteTextures(4, intArrayOf(p.lens, p.over, p.front, p.icons), 0)
            }
        }
        val nothing = Bitmap.createBitmap(widthPx, high, Bitmap.Config.ARGB_8888)
        val places = List(size) {
            val lens = plainPicture(GLES30.GL_RGB10_A2, high)
            val over = plainPicture(GLES30.GL_RGBA8, high)
            val front = plainPicture(GLES30.GL_RGBA8, high)
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, nothing)
            Place(lens, over, front, stripPicture(shelf.columns), frameFor(lens, over))
        }
        nothing.recycle()
        return Ring(shelf.theme, widthPx, high, shelf.columns, places).also { ring = it }
    }

    /** Room for the icons of one row. */
    private fun stripPicture(columns: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        bind(0, ids[0])
        smooth()
        // The glass reads icons in full size, and their shadows from the third smaller copy.
        GLES30.glTexStorage2D(
            GLES30.GL_TEXTURE_2D, RowPictures.SIZES, GLES30.GL_RGBA8, IconSheet.stripWide(columns), IconSheet.stripHigh(columns)
        )
        return ids[0]
    }

    /** Has a row drawn in the background, unless that is happening already. */
    private fun ask(ring: Ring, shelf: Shelf, number: Int, look: String): Asked {
        ring.asked[number]?.takeIf { it.look == look }?.let { return it }
        val place = number % ring.size
        val badged = ring.places[place].badged
        val wide = widthPx / density
        val high = ring.rowHeight / density
        val job = artist.submit(Callable {
            val began = System.nanoTime()
            val worked = Debug.threadCpuTimeNanos()
            RowPictures.draw(shelf, number, wide, high, density, badged).also {
                val took = System.nanoTime() - began
                rowNanos += took
                rowCount++
                if (timing) rowTimes.drew(took, Debug.threadCpuTimeNanos() - worked, Process.getThreadPriority(Process.myTid()), core())
            }
        })
        return Asked(look, shelf, job).also { ring.asked[number] = it }
    }

    /** Paints a row that is seen already, however long that takes. */
    private fun fillRow(show: Loaded, ring: Ring, shelf: Shelf, number: Int, look: String, q: Int): RowDrawn {
        hurried++
        val began = System.nanoTime()
        waited = 0L
        val making = ring.making?.takeIf { it.number == number && it.look == look } ?: run {
            // Nothing else matters now, so everything that has not begun has to wait.
            val others = ring.asked.filterKeys { it != number }
            for ((other, job) in others) if (job.result.cancel(false)) ring.asked.remove(other)
            startRow(ring, number, ask(ring, shelf, number, look))
        }
        while (true) makeRow(show, ring, making, q)?.let {
            rowTimes.filled(waited, System.nanoTime() - began)
            return it
        }
    }

    /** Takes a finished row. What was in its place before is out of sight, and is gone from now on. */
    private fun startRow(ring: Ring, number: Int, from: Asked): Making {
        ring.asked.remove(number)
        ring.clear(number % ring.size)
        val began = System.nanoTime()
        val pictures = from.result.get()
        waited = System.nanoTime() - began
        return Making(number, from.look, from.shelf, pictures).also { ring.making = it }
    }

    /** Does the next step of a row, and returns it once it is done. */
    private fun makeRow(show: Loaded, ring: Ring, m: Making, q: Int): RowDrawn? {
        val place = ring.places[m.number % ring.size]
        val scene = m.pictures.scene
        if (m.step++ == 0) {
            val began = System.nanoTime()
            bind(0, place.icons)
            for ((level, picture) in m.pictures.icons.withIndex()) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, level, 0, 0, picture)
            bind(0, place.front)
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, m.pictures.top, m.pictures.words)
            if (timing) rowTimes.sent(System.nanoTime() - began)
            place.badged = m.pictures.badged
            m.pictures.recycle()
            synchronized(scene) {
                scene.repaintAll()
                scene.advance(0f)
            }
            return null
        }
        // The glass in two halves, so that neither picture has to wait for it.
        val half = widthPx / 2
        val left = m.step == 2
        paintRow(show, place, ring.rowHeight, scene, q, if (left) 0 else half, if (left) half else widthPx)
        if (left) return null
        ring.making = null
        return RowDrawn(m.number, m.look, scene, m.shelf).also { ring.put(it) }
    }

    /** Paints what has changed in a row, between two places from left to right. */
    private fun paintRow(show: Loaded, place: Place, high: Int, scene: Scene, q: Int, from: Int = 0, to: Int = widthPx) {
        val tiles: Int
        val plain: Int
        val box: IntArray
        synchronized(scene) {
            tiles = scene.vertexCount
            plain = scene.plainVertices
            if (tiles == 0) return
            box = pixelBox(scene, high)
            upload(scene, tiles * Scene.FLOATS_PER_VERTEX)
            for (pool in 0..1) setUniforms(show.glass.getValue(q * 2 + pool), scene)
        }
        val right = minOf(box[0] + box[2], to)
        box[0] = maxOf(box[0], from)
        box[2] = right - box[0]
        if (box[2] > 0) {
            paintTiles(show, place.frame, place.icons, q, plain, tiles, box, 0, high)
        }
    }

    /** The row as this list has it, or null if it has to be painted first. */
    private fun readyRow(ring: Ring, shelf: Shelf, number: Int): RowDrawn? {
        val row = ring[number] ?: return null
        if (row.shelf !== shelf) {
            // Typing a letter makes a new list, but many rows stay the same.
            if (row.look != shelf.look(number)) return null
            row.shelf = shelf
        }
        return row
    }

    private fun listTop(): Int = sheet.top + Math.round(0.30f * (heightPx - sheet.out * density).coerceAtLeast(0f))
    private fun listScroll(): Int = Math.round(sheet.scroll * density)

    /** The rows that can be seen when the list begins at [top]. */
    private fun seen(ring: Ring, shelf: Shelf, top: Int): IntRange {
        val scroll = listScroll()
        val first = scroll / ring.rowHeight
        val last = (scroll + heightPx - top).coerceAtLeast(0) / ring.rowHeight
        return first..minOf(last, shelf.rows - 1, first + ring.size - 1)
    }

    /** Draws the page with all apps, as far as it is out, over the home page. True while a droplet on it still moves. */
    private fun cover(show: Loaded, here: Drawn, shelf: Shelf, dt: Float, q: Int): Boolean {
        val ring = ringFor(shelf)
        val top = listTop()
        var moves = false
        for (number in seen(ring, shelf, top)) {
            val row = readyRow(ring, shelf, number) ?: fillRow(show, ring, shelf, number, shelf.look(number), q)
            if (row.scene.active) {
                synchronized(row.scene) { row.scene.advance(dt) }
                paintRow(show, ring.places[number % ring.size], ring.rowHeight, row.scene, q)
            }
            if (row.scene.active) moves = true
        }
        val lamp = show.lamps.getValue(q * MODES + LIST)
        begin(lamp, show, here)
        GLES30.glUniform1f(lamp.px, density)
        GLES30.glUniform4f(
            lamp.edge, heightPx / density - sheet.out, sheet.bulge, sheet.across * widthPx / density, sheet.share
        )
        val c = shelf.theme.panelColor
        GLES30.glUniform4f(
            lamp.shade, (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, (c ushr 24) / 255f
        )
        // To the shader, each row is in the first and only place of its pictures.
        GLES30.glUniform4f(lamp.list, top.toFloat(), listScroll().toFloat(), ring.rowHeight.toFloat(), 1f)
        GLES30.glUniform1f(lamp.rows, shelf.rows.toFloat())
        bind(9, show.soft)
        whole[2] = widthPx / density
        whole[3] = heightPx / density
        place(whole, 1)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        /** Draws from one line of the screen to another, both counted from the top, with the pictures of one row. */
        fun band(from: Int, to: Int, row: Place) {
            if (to <= from) return
            row.usedAt = pictures
            bind(3, row.lens)
            bind(4, row.over)
            bind(5, row.front)
            GLES30.glScissor(0, heightPx - to, widthPx, to - from)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        }
        val seen = seen(ring, shelf, top)
        var y = top.coerceIn(0, heightPx)
        val begin = top - listScroll()
        band(0, y, ring.places[seen.first % ring.size])
        for (number in seen) {
            val end = (begin + (number + 1) * ring.rowHeight).coerceIn(y, heightPx)
            band(y, end, ring.places[number % ring.size])
            y = end
        }
        // Below the last row there is only the page. No row's pictures are looked at there.
        band(y, heightPx, ring.places[seen.first % ring.size])
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return moves
    }

    /** Counts the pictures that were drawn. */
    private var pictures = 0L

    private var scrolledTo = 0
    private var downwards = true

    /** A droplet of the list moved in the last picture. That has enough to do then. */
    private var rowsMoved = false

    /** How many rows were needed before they were ready. */
    @Volatile private var hurried = 0

    // How long the background thread needs for them. Only that thread counts.
    @Volatile private var rowNanos = 0L
    @Volatile private var rowCount = 0

    /** The same in more detail, for one part of the speed test. */
    val rowTimes = RowTimes()

    /** How long the last row that was started kept the GL thread waiting. */
    private var waited = 0L

    /** The processor core this thread is on, or -1 if the phone does not tell. */
    private fun core(): Int = try {
        // The name can have spaces, so count from the bracket behind it.
        File("/proc/thread-self/stat").readText().substringAfterLast(')').trim().split(' ')[36].toInt()
    } catch (e: Exception) {
        -1
    }

    /** How the list keeps up, for the speed test's report. */
    fun rowReport() = "$rowCount rows, ${rowNanos / 1_000_000 / rowCount.coerceAtLeast(1)} ms each, $hurried late"

    /** Does one short step for the rows that are about to be seen. False if there is nothing left to do. */
    private fun shelfAhead(show: Loaded, shelf: Shelf, q: Int): Boolean {
        if (shelf.rows == 0) return false
        val ring = ringFor(shelf)
        val seen = seen(ring, shelf, sheet.top)
        // First the rows in the direction it moves, then the others, as many as there is room for.
        val scroll = listScroll()
        if (scroll != scrolledTo) downwards = scroll > scrolledTo
        scrolledTo = scroll
        val below = listOf(seen.last + 1, seen.last + 2)
        val above = listOf(seen.first - 1, seen.first - 2)
        val near = if (downwards) listOf(below[0], below[1], above[0]) else listOf(above[0], above[1], below[0])
        val want = seen.toMutableList()
        for (row in near) if (want.size < ring.size && row in 0 until shelf.rows) want.add(row)
        val missing = want.filter { readyRow(ring, shelf, it) == null }
        // Whatever nobody wants any more makes room for the others.
        ring.asked.entries.removeAll { it.key !in missing && (it.value.result.isDone || it.value.result.cancel(false)) }
        if (missing.isEmpty()) return false
        ring.making?.let { m ->
            if (m.number in missing && m.look == shelf.look(m.number)) {
                makeRow(show, ring, m, q)
                return true
            }
        }
        for (number in missing) {
            val asked = ask(ring, shelf, number, shelf.look(number))
            // The chip may still be busy with the row that was here before.
            if (!asked.result.isDone || ring.places[number % ring.size].usedAt > pictures - 3) continue
            makeRow(show, ring, startRow(ring, number, asked), q)
            break
        }
        return true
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

    /** What is saved about the glass of a whole page. Only its changed parts are worked out again. */
    private fun makePicture(d: Drawn) {
        // The bending needs finer steps than a colour, or curved lines would show stairs.
        d.lens = plainPicture(GLES30.GL_RGB10_A2, heightPx)
        d.over = plainPicture(GLES30.GL_RGBA8, heightPx)
        d.parts = 0
        d.frame = frameFor(d.lens, d.over)
    }

    private fun frameFor(lens: Int, over: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, lens, 0
        )
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, over, 0
        )
        GLES30.glDrawBuffers(2, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1), 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Screen picture failed (code $status)" }
        return ids[0]
    }

    private fun plainPicture(kind: Int, tall: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        bind(0, ids[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, kind, widthPx, tall)
        plainEdges()
        return ids[0]
    }

    private fun plainEdges() {
        val t = GLES30.GL_TEXTURE_2D
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    /** Paints the wallpaper once, then makes the smaller copies that the glass uses for blur. */
    private fun paintWallpaper(into: Loaded, theme: Theme) {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val wall = ids[0]
        try {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, wall)
            smooth()
            val source = theme.wallpaperSource
            val look = theme.wallpaperLook
            if (source != null) {
                drawWallpaper(source, wall)
            } else if (look != null) {
                loadPhoto(into, theme.wallpaperImage!!)
                into.wall = wall
                into.look = look
                roomForWallpaper(wall)
                paintPhoto(into, theme)
                if (!trying) {
                    GLES30.glDeleteTextures(1, intArrayOf(into.photo), 0)
                    into.photo = 0
                }
                return
            } else {
                pictureWallpaper(theme.wallpaperImage!!)
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, wall)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        } catch (e: Exception) {
            GLES30.glDeleteTextures(1, ids, 0)
            into.wall = 0
            throw e
        }
        into.wall = wall
    }

    private fun sameWallpaper(old: Loaded, b: Theme): Boolean {
        val a = old.stage.theme
        // To try a picture, all of it has to be at hand.
        if (trying && b.wallpaperLook != null && old.photo == 0) return false
        return a.wallpaperSource == b.wallpaperSource && old.look == b.wallpaperLook && a.wallpaperImage.contentEquals(b.wallpaperImage)
    }

    // ---- a picture of yours ----

    /** Puts the whole picture on the graphics chip, with smaller copies for blur. */
    private fun loadPhoto(into: Loaded, file: ByteArray) {
        val picture = try {
            BitmapFactory.decodeByteArray(file, 0, file.size)
        } catch (e: OutOfMemoryError) {
            null
        } ?: throw ThemeProblem("wallpaper", "your picture could not be opened")
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        into.photo = ids[0]
        into.photoWide = picture.width
        into.photoHigh = picture.height
        bind(0, into.photo)
        smooth()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, picture, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        picture.recycle()
    }

    /** Draws the picture the way it should lie, and makes the smaller copies that the glass needs. */
    private fun paintPhoto(show: Loaded, theme: Theme) {
        val look = show.look ?: return
        if (photoProgram == 0) photoProgram = program("the wallpaper", FULL_VERTEX, PHOTO_FRAGMENT)
        val wide = widthPx / density
        val high = heightPx / density
        val part = look.part(show.photoWide / show.photoHigh.toFloat(), widthPx / heightPx.toFloat())
        // Dots of the picture for one of the screen.
        val dots = part[3] * show.photoHigh / heightPx
        val reach = look.blur * look.blur * MOST_BLUR
        onto(show.wall) {
            GLES30.glUseProgram(photoProgram)
            fun at(name: String) = GLES30.glGetUniformLocation(photoProgram, name)
            GLES30.glUniform2f(at("uSize"), wide, high)
            GLES30.glUniform4f(at("uPart"), part[0], part[1], part[2], part[3])
            GLES30.glUniform2f(at("uReach"), reach * part[2] / wide, reach * part[3] / high)
            // With blur, each point stands for a small area, so it comes from a smaller copy.
            val area = maxOf(dots, dots * density * reach * 0.42f)
            GLES30.glUniform1f(at("uLevel"), (ln(area) / ln(2f)).coerceAtLeast(0f))
            val light = Wallpapers.brightness(theme.textColor) > 0.5f
            GLES30.glUniform2f(at("uShade"), look.shade * 0.85f, if (light) 0f else 1f)
            GLES30.glUniform1i(at("uPhoto"), 0)
            bind(0, show.photo)
        }
        bind(0, show.wall)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }

    private var photoProgram = 0

    /** Makes room for a wallpaper as large as the screen, and for its smaller copies. */
    private fun roomForWallpaper(wall: Int) {
        bind(0, wall)
        var levels = 1
        while (maxOf(widthPx, heightPx) shr levels > 0) levels++
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, widthPx, heightPx)
    }

    /** Draws over the whole of a texture that is as large as the screen. [prepare] chooses what. */
    private fun onto(wall: Int, prepare: () -> Unit) {
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, wall, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glViewport(0, 0, widthPx, heightPx)
            GLES30.glDisable(GLES30.GL_BLEND)
            prepare()
            GLES30.glBindVertexArray(0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteFramebuffers(1, ids, 0)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Wallpaper surface failed (code $status)" }
    }

    /** Reads one of the smaller copies of the wallpaper back from the graphics chip, no wider than [most] pixels. */
    private fun readBack(wall: Int, most: Int): Bitmap {
        var level = 0
        while (widthPx shr level > most) level++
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
        // A bitmap keeps its colours in the same order as the graphics chip does.
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(bytes)
            setHasAlpha(false)
        }
    }

    /** A small, blurred copy of the wallpaper. */
    private fun readBackdrop(wall: Int): Bitmap {
        val b = readBack(wall, 150)
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        repeat(3) { Blur.soften(pixels, b.width, b.height, 4) }
        b.setPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return b
    }

    private fun drawWallpaper(source: String, wall: Int) {
        val painter = program("wallpaper.glsl", FULL_VERTEX, source)
        try {
            roomForWallpaper(wall)
            onto(wall) {
                GLES30.glUseProgram(painter)
                GLES30.glUniform2f(GLES30.glGetUniformLocation(painter, "uSize"), widthPx / density, heightPx / density)
            }
        } finally {
            GLES30.glDeleteProgram(painter)
        }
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

    private fun softCopy(picture: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        bind(0, ids[0])
        plainEdges()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, picture, 0)
        return ids[0]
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

        /** How far the blur of a picture reaches at most, in dp. */
        private const val MOST_BLUR = 34f

        /** What light.glsl draws: a page at rest, pages that move, or the page with all apps over a page. */
        private const val STILL = 0
        private const val SLIDE = 1
        private const val LIST = 2
        private const val MODES = 3

        /** A page that is painted ahead takes this many frames. */
        private const val PARTS = 8

        /** How much blur and colour the three kinds of clarity leave. */
        private val BLUR = floatArrayOf(0.35f, 1f, 1.7f)
        private val TINT = floatArrayOf(0.45f, 1f, 1.25f)

        /** Glass that a theme brought along before Droplet 0.8 drew its own picture, and that no longer works. */
        fun isNew(glass: String) = "outLens" in glass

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

        const val AREA_VERTEX = """#version 300 es
layout(location = 0) in highp vec2 aPos;
uniform highp vec2 uSize;
out highp vec2 vPos;
void main() {
    vPos = aPos;
    gl_Position = vec4(aPos.x / uSize.x * 2.0 - 1.0, 1.0 - aPos.y / uSize.y * 2.0, 0.0, 1.0);
}
"""

        /** A picture of yours as the wallpaper: a part of it, softer and darker if you like. */
        const val PHOTO_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vPos;
uniform vec2 uSize;
uniform sampler2D uPhoto;
uniform vec4 uPart;      // the part on screen: left, top, width and height
uniform vec2 uReach;     // how far the blur reaches
uniform float uLevel;    // which smaller copy to read
uniform vec2 uShade;     // how much darker, or lighter if the second number is 1
out vec4 outColor;
void main() {
    vec2 at = uPart.xy + vPos / uSize * uPart.zw;
    vec3 c = vec3(0.0);
    if (uReach.x <= 0.0) {
        c = textureLod(uPhoto, at, uLevel).rgb;
    } else {
        // Points on a spiral, close together in the middle, which count less towards the end.
        float sum = 0.0;
        for (int i = 0; i < 24; i++) {
            float r = sqrt((float(i) + 0.5) / 24.0);
            float a = float(i) * 2.39996;
            float much = 1.0 - 0.75 * r * r;
            c += textureLod(uPhoto, at + vec2(cos(a), sin(a)) * r * uReach, uLevel).rgb * much;
            sum += much;
        }
        c /= sum;
    }
    c = mix(c, vec3(uShade.y), uShade.x);
    // A little noise, so that soft skies do not show steps.
    float noise = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);
    outColor = vec4(c + (noise - 0.5) / 255.0, 1.0);
}
"""

        /** The wallpaper where nothing lies on it. */
        const val PLAIN_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vPos;
uniform vec2 uSize;
uniform sampler2D uWall;
out vec4 outColor;
void main() {
    outColor = vec4(textureLod(uWall, vPos / uSize, 0.0).rgb, 1.0);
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

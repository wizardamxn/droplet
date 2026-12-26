package dev.droplet.launcher

import kotlin.math.hypot

/** Tells when something is held at the side of the screen for long enough to turn the page. */
class EdgeHold {
    private var side = 0
    private var since = 0L

    /** -1 or 1 once, when it is time to turn to the page on that side. Otherwise 0. */
    fun check(x: Float, width: Float, now: Long): Int {
        val at = if (x < NEAR) -1 else if (x > width - NEAR) 1 else 0
        if (at != side) {
            side = at
            since = now
            return 0
        }
        if (at == 0 || now - since < WAIT) return 0
        since = now + 500
        return at
    }

    /** The page is there now. The next one needs a little longer, so that this one can be seen first. */
    fun arrived(now: Long) {
        since = now + 250
    }

    fun reset() {
        side = 0
    }

    companion object {
        const val NEAR = 22f
        const val WAIT = 420L
    }
}

/**
 * Carries an icon over the home pages, or an app out of the list. On a page it is a real drop of glass that joins the
 * others. While the pages move, or the list is still closing, a picture of it follows the finger instead.
 * It knows nothing about Android, so it can be tested alone. Lengths are in dp.
 */
class Carry(private val host: Host) {

    /** What is being carried. [from] is the place it leaves, or null for something new. */
    class Load(
        val content: Content, val label: String, val key: String, val picture: Any?, val rgb: FloatArray,
        val from: String? = null,
        /** The folder it comes out of. */
        val folder: String? = null,
        /** Takes it away from where it was. Called just before it gets its new place. */
        val take: () -> Unit = {}
    )

    interface Host {
        val pager: Pager
        val places: Places
        fun stage(): Stage?
        fun board(page: Int): Board

        /** Something still lies over the home pages, such as the list of apps that is closing. */
        fun covered(): Boolean

        /** Shows the floating picture at a place, or hides it for null. */
        fun ghost(load: Load?, x: Float, y: Float)

        /** Gets the picture onto the sheet of a page. Called right before the drop appears there. */
        fun guest(page: HomePage, load: Load)
        fun rings(slots: List<Slot>)

        /** True if icons may also go between the theme's places. */
        val freely: Boolean

        /** Adds a page at the end and calls back when it is there. False if there cannot be more. */
        fun addPage(then: () -> Unit): Boolean

        /** The names of the icons on the pages are different now. */
        fun namesChanged()

        /** The places were changed. */
        fun changed()

        /** Something landed on something else: they changed places, or are a folder now. [undo] puts it all back. */
        fun tell(words: String, undo: (() -> Unit)?)
        fun buzz()
        fun wake()
    }

    var load: Load? = null
        private set
    val active: Boolean get() = load != null

    private var droplet: Droplet? = null
    private var on: HomePage? = null
    private var x = 0f
    private var y = 0f
    private var over: Droplet? = null
    private var overSince = 0L
    private var armed = false
    private var letGo = false
    private var adding = false
    private val edge = EdgeHold()

    /** The finger moves an icon that it already holds on this page. */
    fun lift(load: Load, d: Droplet, page: HomePage, x: Float, y: Float) {
        begin(load)
        this.x = x
        this.y = y
        droplet = d
        on = page
        host.rings(host.board(host.pager.page).free)
    }

    /** The finger takes something that is not on a page yet. */
    fun float(load: Load, x: Float, y: Float) {
        begin(load)
        this.x = x
        this.y = y
        host.ghost(load, x, y)
    }

    private fun begin(load: Load) {
        cancel()
        this.load = load
        letGo = false
        adding = false
        edge.reset()
    }

    fun move(x: Float, y: Float) {
        this.x = x
        this.y = y
        val scene = on?.scene
        if (scene == null || droplet == null) {
            host.ghost(load, x, y)
            return
        }
        synchronized(scene) { scene.touchMove(x, y) }
    }

    /** Watches which icon the moving one is over. */
    private fun look(scene: Scene, d: Droplet, now: Long) {
        val under = synchronized(scene) { scene.droppedOn(d) }
        if (under === over) return
        over = under
        overSince = now
        armed = false
        synchronized(scene) { scene.target = null }
    }

    /** Call for every picture on the screen. True while something is being carried. */
    fun tick(now: Long): Boolean {
        val load = load ?: return false
        val pages = host.stage()?.pages ?: return true
        // Something else may have changed the page in the meantime.
        if (droplet != null && on !in pages) {
            droplet = null
            on = null
            over = null
        }
        if (droplet == null) {
            host.ghost(load, x, y)
            if (!adding && !host.covered() && !host.pager.moving) {
                land(load, pages)
                edge.arrived(now)
            }
            if (droplet == null) return true
        }
        if (letGo) {
            finish(load)
            return false
        }
        val scene = on!!.scene
        // The drop follows a little behind the finger, so this can change without a touch.
        look(scene, droplet!!, now)
        val o = over
        if (o != null && !armed && now - overSince > 380 && load.content !is Content.Widget) {
            armed = true
            host.buzz()
            synchronized(scene) { scene.target = o }
            host.wake()
        }
        val side = edge.check(x, scene.width, now)
        if (side != 0) turn(load, side, pages.size)
        return true
    }

    private fun turn(load: Load, side: Int, count: Int) {
        val to = host.pager.page + side
        if (to < 0) return
        if (to < count) {
            leave(load)
            host.pager.go(to)
            host.wake()
            return
        }
        // A second empty page would be of no use.
        if (host.board(host.pager.page).holdsOnly(load.from)) return
        adding = true
        if (host.addPage {
            host.pager.go(to)
            adding = false
            host.wake()
        }) leave(load) else adding = false
    }

    /** Becomes a picture again, because the page moves away. */
    private fun leave(load: Load) {
        val scene = on?.scene ?: return
        val own = droplet?.icon?.slot?.app == load.from
        synchronized(scene) {
            scene.target = null
            if (!own) scene.dismiss()
        }
        if (own) for (page in host.stage()?.pages.orEmpty()) synchronized(page.scene) {
            // An icon of the dock is on every page.
            page.scene.droplets.firstOrNull { it.icon.slot.app == load.from }?.let { page.scene.hide(it, true) }
        }
        droplet = null
        on = null
        over = null
        armed = false
        host.rings(emptyList())
        host.ghost(load, x, y)
        host.namesChanged()
        host.buzz()
    }

    /** Becomes a drop of glass on the page that is on screen now. */
    private fun land(load: Load, pages: List<HomePage>) {
        val page = pages.getOrNull(host.pager.page) ?: return
        val scene = page.scene
        val own = load.from?.let { from -> scene.droplets.firstOrNull { it.icon.slot.app == from } }
        if (own == null) host.guest(page, load)
        synchronized(scene) {
            droplet = if (own != null) own.also { scene.carryOn(it, x, y) } else scene.invite(load.key, load.rgb, x, y)
        }
        on = page
        host.ghost(null, x, y)
        host.rings(host.board(host.pager.page).free)
        host.wake()
    }

    /** The finger let go. */
    fun drop() {
        val load = load ?: return
        letGo = true
        if (droplet != null && on in host.stage()?.pages.orEmpty()) finish(load)
    }

    /** Decides where it goes: into a free place, onto another icon, or back where it came from. */
    private fun finish(load: Load) {
        val scene = on!!.scene
        val d = droplet!!
        val number = host.pager.page
        val board = host.board(number)
        val own = d.icon.slot.app == load.from
        val onto = over
        val sx = scene.width / scene.theme.home.width
        val sy = scene.height / scene.theme.home.height
        val goal = if (host.freely) {
            board.settle(d.x / sx, d.y / sy, board.slots.firstOrNull { it.app == load.from })
        } else {
            val near = board.free.minByOrNull { hypot(it.x * sx - d.x, it.y * sy - d.y) }
            // An icon that is moved on its own page goes back home when it is let go between places.
            near?.takeIf { !own || hypot(it.x * sx - d.x, it.y * sy - d.y) < d.radius * 1.2f }?.let { Board.Goal(it, it.x, it.y) }
        }
        // Beside another icon there is room, but right on top of it there is only one meaning.
        val aside = host.freely && !armed && onto != null && hypot(onto.homeX - d.x, onto.homeY - d.y) > onto.radius * 0.45f
        val outline = if (own) scene.outline(d) else 0
        stop()

        if (onto != null && !aside && onto.icon.slot.app != load.folder) {
            val into = onto.icon.slot.app
            if (armed) {
                if (join(load, into, onto.icon.label)) {
                    synchronized(scene) { scene.moveHome(d, onto.homeX, onto.homeY) }
                    host.changed()
                } else {
                    host.tell("A folder can hold ${Places.MOST} apps.", null)
                    back(scene)
                }
                return
            }
            if (load.from != null) {
                val undo = remember(load.from, into)
                host.places.swap(load.from, into)
                synchronized(scene) {
                    val hx = onto.homeX
                    val hy = onto.homeY
                    if (own) scene.moveHome(onto, d.homeX, d.homeY)
                    scene.moveHome(d, hx, hy)
                }
                host.changed()
                host.tell("${load.label} and ${onto.icon.label} changed places", undo)
                return
            }
        }
        // Something that already lies loose on this page keeps its name.
        val name = goal?.slot?.app ?: goal?.let { load.from?.takeIf { from -> own && d.icon.slot.loose && from == d.icon.slot.app } ?: host.places.newLoose(number) }
        if (goal == null || name == null || goal.slot != null && name == load.from) {
            back(scene)
            if (!own) host.tell("This page is full.", null)
            return
        }
        if (goal.slot != null) {
            if (load.from != null) {
                host.places.swap(load.from, name)
            } else {
                load.take()
                host.places.put(name, load.content)
            }
        } else {
            val content = if (load.from != null) host.places.at(load.from) else load.content
            if (load.from == null) load.take() else if (load.from != name) host.places.put(load.from, Content.Empty)
            val home = scene.theme.home
            host.places.place(name, content, Spot(goal.x / home.width, goal.y / home.height, outline))
        }
        synchronized(scene) { scene.moveHome(d, goal.x * sx, goal.y * sy) }
        host.changed()
    }

    private fun join(load: Load, into: String, name: String): Boolean {
        val undo = remember(load.from ?: load.folder ?: into, into)
        val folder = host.places.at(into) is Content.Folder
        if (load.from != null) {
            if (!host.places.join(load.from, into)) return false
        } else {
            if (!host.places.add(load.content, into)) return false
            load.take()
        }
        host.tell(if (folder) "Added to $name" else "New folder", undo)
        return true
    }

    private fun remember(a: String, b: String): () -> Unit {
        val first = host.places.at(a)
        val second = host.places.at(b)
        return {
            host.places.put(a, first)
            host.places.put(b, second)
            host.changed()
        }
    }

    /** Nothing changed, so everything goes back to where it was. */
    private fun back(scene: Scene) {
        synchronized(scene) {
            scene.dismiss()
            scene.touchUp()
        }
        var names = false
        for (page in host.stage()?.pages.orEmpty()) synchronized(page.scene) {
            for (d in page.scene.droplets) if (d.hidden) {
                page.scene.hide(d, false)
                names = true
            }
        }
        if (names) host.namesChanged()
        host.wake()
        host.changed()
    }

    private fun stop() {
        load = null
        droplet = null
        on = null
        over = null
        host.ghost(null, x, y)
        host.rings(emptyList())
    }

    fun cancel() {
        if (load == null) return
        val scene = on?.scene ?: host.stage()?.pages?.getOrNull(0)?.scene
        stop()
        scene?.let { back(it) }
    }
}

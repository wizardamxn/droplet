package dev.droplet.launcher

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** A mistake in a theme file, worded so that the person editing it can fix it. */
class ThemeProblem(val file: String, detail: String) : Exception("$file: $detail")

/** The files of one theme, wherever they are kept. */
interface ThemeFiles {
    val id: String
    fun bytes(name: String): ByteArray?
}

class FolderFiles(private val folder: File) : ThemeFiles {
    override val id: String get() = folder.name
    override fun bytes(name: String): ByteArray? = File(folder, name).takeIf { it.isFile }?.readBytes()
}

class MemoryFiles(override val id: String, private val files: Map<String, ByteArray>) : ThemeFiles {
    override fun bytes(name: String): ByteArray? = files[name]
}

/** Numbers that shape the glass. Lengths are in dp. */
class GlassSpec(
    val merge: Float,
    val bend: Float,
    val blur: Float,
    val rainbow: Float,
    val tint: Float,
    val edge: Float
)

/** A place for one app. [app] is a role such as "phone", or a package such as "com.whatsapp". */
class Slot(
    val app: String,
    val icon: String?,
    val label: String?,
    val rgb: FloatArray,
    val x: Float,
    val y: Float,
    val showLabel: Boolean,
    /** Stays in place while the pages move. */
    val dock: Boolean = false,
    /** Which block of icons it belongs to, and where it is in there. */
    val group: Int = 0,
    val column: Int = 0,
    val row: Int = 0,
    /** Which outline of the theme it has, or -1 for the one that belongs to its place. */
    val outline: Int = -1
) {
    /** Somewhere between the theme's places, where it was put by hand. A widget has its upper left corner there. */
    val loose: Boolean get() = group == Home.LOOSE
}

/** Rows and columns of places. Positions are in the design's own units. */
class Grid(
    val x: Float, val y: Float, val width: Float, val columns: Int, val rows: Int, val rowHeight: Float, val labels: Boolean
) {
    val cell: Float get() = width / columns
}

class TextSpec(
    val kind: String,
    val x: Float,
    val y: Float,
    val size: Float,
    val weight: Int,
    val spacing: Float,
    val align: String,
    val format: String,
    val color: Int,
    /** Drawn as lamps, on the same grid as those of a theme like Dots. */
    val dots: Boolean = false
)

/** What the panel shows when you swipe down, and in which order. */
class PanelSpec(
    val title: String,
    val items: List<String>,
    val controls: List<String>,
    /** Switches in one row. Two rows show at first, the others after a tap. */
    val columns: Int,
    val onColor: Int?,
    val corners: List<FloatArray>
)

class PoolSpec(val y: Float, val bump: Float, val bumpX: Float, val bumpWidth: Float)
class SearchSpec(val x: Float, val y: Float, val size: Float)

/** What goes where. Positions are in the design's own units and are scaled to the phone. */
class Home(
    val width: Float,
    val height: Float,
    val slots: List<Slot>,
    val texts: List<TextSpec>,
    val pool: PoolSpec?,
    val search: SearchSpec?,
    /** The blocks of icons on the first page, by [Slot.group]. */
    val groups: List<Grid>,
    /** The places on every page after the first. */
    val more: Grid,
    /** Everything below this line stays in place while the pages move. */
    val split: Float
) {
    private val dock = slots.filter { it.dock }
    private val others = HashMap<Int, List<Slot>>()

    /** The places on a page, counted from 0. The first page is the theme's own, and all pages share the dock. */
    @Synchronized fun slots(page: Int): List<Slot> = if (page == 0) slots else others.getOrPut(page) {
        List(more.columns * more.rows) { i ->
            val column = i % more.columns
            val row = i / more.columns
            Slot(
                app = name(page, i), icon = null, label = null, rgb = Theme.CLEAR,
                x = more.x + more.cell * (column + 0.5f), y = more.y + more.rowHeight * row,
                showLabel = more.labels, dock = false, group = MORE, column = column, row = row
            )
        } + dock
    }

    /** The block of places that a slot belongs to. */
    fun grid(slot: Slot): Grid = if (slot.group == MORE) more else groups[slot.group]

    companion object {
        const val PAGE = "page "
        const val MORE = -1
        const val LOOSE = -2

        /** The name of a place on a page after the first, both counted from 0. */
        fun name(page: Int, place: Int) = "$PAGE${page + 1}/$place"

        /** The name of something on a page that has no place of the theme, but one of its own. */
        fun looseName(page: Int, number: Int) = "$PAGE${page + 1}/free $number"
    }
}

class Theme(
    val id: String,
    val name: String,
    val glass: GlassSpec,
    val radius: Float,
    val outlines: List<FloatArray>,
    val textColor: Int,
    val shadowColor: Int,
    val panelColor: Int,
    val darkStatusIcons: Boolean,
    val fontName: String?,
    val font: ByteArray?,
    val glyphs: Map<String, String>,
    val home: Home,
    val glassSource: String?,
    val lightSource: String?,
    val wallpaperSource: String?,
    val wallpaperImage: ByteArray?,
    val badgeColor: Int,
    val panel: PanelSpec,
    /** How [wallpaperImage] lies on the screen if it is a picture of yours. */
    val wallpaperLook: WallLook? = null,
    /** What pages, cards and menus are made of, if not of glass. */
    val paneSource: String? = null,
    /** App icons on pages, and widgets, lose their colours. */
    val grey: Boolean = false
) {
    /** True if it has another wallpaper than the one in its files. */
    var isDressed = false
        private set

    /** The same theme with another wallpaper, and pages and menus in a colour that suits it. */
    fun dressed(source: String?, image: ByteArray?, look: WallLook?, panelColor: Int) = Theme(
        id, name, glass, radius, outlines, textColor, shadowColor, panelColor, darkStatusIcons, fontName, font, glyphs, home,
        glassSource, lightSource, source, image, badgeColor, panel, look, paneSource, grey
    ).also { it.isDressed = true }

    companion object {
        const val MAX_ICONS = 28
        private val IMAGES = listOf("wallpaper.webp", "wallpaper.png", "wallpaper.jpg", "wallpaper.jpeg")
        /** Colour of a droplet that shows an app's own icon. */
        val CLEAR = floatArrayOf(0.75f, 0.84f, 0.88f)
        val PANEL_ITEMS = listOf("controls", "brightness", "volume", "music", "notifications")
        /** Every switch there is, in the order used for those that a theme does not mention. */
        val CONTROLS = listOf(
            "wifi", "data", "bluetooth", "airplane", "torch", "sound", "dnd", "rotate", "dark", "saver", "location", "hotspot",
            "auto", "sync", "awake", "nfc", "alarm", "timer", "camera", "calculator", "cast", "settings"
        )

        /** Reads the drawings that every theme can use without having its own. */
        fun readGlyphs(text: String): Map<String, String> {
            val all = JSONObject(text)
            return all.keys().asSequence().associateWith { all.getString(it) }
        }

        fun read(files: ThemeFiles, engineGlyphs: Map<String, String>): Theme {
            val look = open(files, "theme.json")
            look.allow("name", "glass", "droplet", "text", "panel", "darkStatusIcons", "font", "colors", "glyphs", "badge", "grey")

            val g = look.child("glass")
            g.allow("merge", "bend", "blur", "rainbow", "tint", "edge")
            val glass = GlassSpec(
                merge = g.number("merge", 1f, 60f),
                bend = g.number("bend", 0f, 120f),
                blur = g.number("blur", 0f, 8f),
                rainbow = g.number("rainbow", 0f, 1f),
                tint = g.number("tint", 0f, 1f),
                edge = g.number("edge", 2f, 60f)
            )

            val drop = look.child("droplet")
            drop.allow("radius", "outlines")
            val radius = drop.number("radius", 12f, 70f)
            val outlines = outlines(drop)

            val text = look.child("text")
            text.allow("color", "shadow")

            val colors = LinkedHashMap<String, FloatArray>()
            look.optionalChild("colors")?.let { c ->
                for (key in c.keys()) colors[key] = rgb(c.color(key))
            }
            val glyphs = LinkedHashMap<String, String>(engineGlyphs)
            look.optionalChild("glyphs")?.let { c ->
                for (key in c.keys()) {
                    val path = c.text(key)
                    try {
                        SvgPath.read(path, SvgPath.Nothing)
                    } catch (e: RuntimeException) {
                        throw ThemeProblem("theme.json", "the drawing \"$key\" in glyphs is not valid. ${e.message ?: ""}".trim())
                    }
                    glyphs[key] = path
                }
            }

            val fontName = look.text("font", "").ifEmpty { null }
            val font = fontName?.let {
                files.bytes(it) ?: throw ThemeProblem("theme.json", "the font file \"$it\" is not in this theme's folder")
            }
            val textColor = text.color("color")

            val wallpaper = files.bytes("wallpaper.glsl")?.let { decode(it) }
            val image = if (wallpaper == null) IMAGES.firstNotNullOfOrNull { files.bytes(it) } else null
            if (wallpaper == null && image == null) {
                throw ThemeProblem("wallpaper", "add wallpaper.glsl, wallpaper.webp, wallpaper.png or wallpaper.jpg")
            }

            return Theme(
                id = files.id,
                name = look.text("name"),
                glass = glass,
                radius = radius,
                outlines = outlines,
                textColor = textColor,
                shadowColor = text.color("shadow"),
                panelColor = look.color("panel"),
                darkStatusIcons = look.flag("darkStatusIcons", false),
                fontName = fontName,
                font = font,
                glyphs = glyphs,
                home = home(open(files, "home.json"), colors, glyphs, textColor),
                glassSource = files.bytes("glass.glsl")?.let { decode(it) },
                lightSource = files.bytes("light.glsl")?.let { decode(it) },
                wallpaperSource = wallpaper,
                wallpaperImage = image,
                badgeColor = if (look.has("badge")) look.color("badge") else 0xFFD93A4A.toInt(),
                panel = panel(files),
                paneSource = files.bytes("pane.agsl")?.let { decode(it) },
                grey = look.flag("grey", false)
            )
        }

        private fun panel(files: ThemeFiles): PanelSpec {
            if (files.bytes("panel.json") == null) return PanelSpec("Notifications", PANEL_ITEMS, CONTROLS, 5, null, ROUND)
            val root = open(files, "panel.json")
            root.allow("title", "items", "controls", "columns", "onColor", "corners")
            val corners = root.list("corners", false).mapIndexed { i, item ->
                val row = item as? JSONArray
                val numbers = row?.let { r -> List(r.length()) { r.optDouble(it, Double.NaN).toFloat() } }
                if (numbers == null || numbers.size != 8 || numbers.any { it.isNaN() || it < 0f || it > 60f }) {
                    throw root.problem("corners item ${i + 1} must be a list of 8 numbers from 0 to 60")
                }
                numbers.toFloatArray()
            }
            return PanelSpec(
                title = root.text("title", "Notifications"),
                items = names(root, "items", PANEL_ITEMS),
                controls = names(root, "controls", CONTROLS),
                columns = root.number("columns", 3f, 6f, 5f).toInt(),
                onColor = if (root.has("onColor")) root.color("onColor") else null,
                corners = corners.ifEmpty { ROUND }
            )
        }

        private fun names(root: Node, key: String, known: List<String>): List<String> {
            if (!root.has(key)) return known
            return root.list(key, true).map { item ->
                if (item !in known) throw root.problem("\"$item\" cannot be used in \"$key\". Use ${known.joinToString(", ")}")
                item as String
            }.distinct()
        }

        private val ROUND = listOf(FloatArray(8) { 28f })

        private fun outlines(drop: Node): List<FloatArray> {
            val out = ArrayList<FloatArray>()
            for ((i, item) in drop.list("outlines", false).withIndex()) {
                val row = item as? JSONArray
                val numbers = row?.let { r -> List(r.length()) { r.optDouble(it, Double.NaN).toFloat() } }
                if (numbers == null || numbers.size != 4 || numbers.any { it.isNaN() || it < -0.12f || it > 0.12f }) {
                    throw drop.problem("outlines[$i] must be a list of 4 numbers from -0.12 to 0.12")
                }
                out.add(numbers.toFloatArray())
            }
            return out.ifEmpty { listOf(FloatArray(4)) }
        }

        private fun home(
            root: Node, colors: Map<String, FloatArray>, glyphs: Map<String, String>, textColor: Int
        ): Home {
            root.allow("width", "height", "items", "pages")
            val width = root.number("width", 100f, 2000f)
            val height = root.number("height", 100f, 4000f)
            val slots = ArrayList<Slot>()
            val groups = ArrayList<Grid>()
            val docks = ArrayList<Boolean?>()
            val texts = ArrayList<TextSpec>()
            var pool: PoolSpec? = null
            var search: SearchSpec? = null
            for (item in root.children("items")) {
                when (val type = item.text("type")) {
                    "clock", "date", "battery", "text" -> texts.add(text(item, type, textColor))
                    "icons" -> {
                        docks.add(if (item.has("dock")) item.flag("dock", false) else null)
                        icons(item, colors, glyphs, slots, groups)
                    }
                    "pool" -> {
                        if (pool != null) throw item.problem("there can be only one pool")
                        item.allow("type", "y", "bump", "bumpX", "bumpWidth")
                        pool = PoolSpec(
                            y = item.number("y", 0f, height),
                            bump = item.number("bump", 0f, 200f, 0f),
                            bumpX = item.number("bumpX", 0f, width, width / 2f),
                            bumpWidth = item.number("bumpWidth", 10f, 200f, 40f)
                        )
                    }
                    "search" -> {
                        if (search != null) throw item.problem("there can be only one search")
                        item.allow("type", "x", "y", "size")
                        search = SearchSpec(
                            item.number("x", 0f, width), item.number("y", 0f, height), item.number("size", 8f, 60f, 18f)
                        )
                    }
                    else -> throw item.problem(
                        "the type \"$type\" is not known. Use clock, date, battery, text, icons, pool or search"
                    )
                }
            }
            if (slots.size > MAX_ICONS) {
                throw ThemeProblem("home.json", "there are ${slots.size} icons, and the limit is $MAX_ICONS")
            }
            val dock = dock(groups, docks, pool)
            val placed = slots.map { s ->
                if (s.group != dock) s
                else Slot(s.app, s.icon, s.label, s.rgb, s.x, s.y, s.showLabel, true, s.group, s.column, s.row)
            }
            val fixed = placed.filter { it.dock }
            val more = morePages(root.optionalChild("pages"), groups.filterIndexed { i, _ -> i != dock }, fixed.size, width, height)
            // The line between what moves and what stays lies between the last row and the dock.
            val ceiling = listOfNotNull(
                fixed.minOfOrNull { it.y - 60f }, pool?.let { it.y - it.bump - 26f }, search?.takeIf { dock >= 0 }?.let { it.y - 30f }
            ).minOrNull()
            val floor = more.y + more.rowHeight * (more.rows - 1) + 62f
            val split = if (dock < 0 || ceiling == null) height * 2f else if (floor < ceiling) (floor + ceiling) / 2f else ceiling
            return Home(width, height, placed, texts, pool, search, groups, more, split)
        }

        /** Which block of icons is the dock: the one that says so, or else the lowest one if it has no names. -1 for none. */
        private fun dock(groups: List<Grid>, said: List<Boolean?>, pool: PoolSpec?): Int {
            val chosen = said.indexOf(true)
            if (chosen >= 0 || groups.size < 2) return chosen
            val low = groups.indices.maxByOrNull { groups[it].y } ?: return -1
            if (said[low] == false) return -1
            return if (!groups[low].labels || pool != null && groups[low].y > pool.y) low else -1
        }

        /** The places on the pages after the first: as the theme says, or else its biggest block, continued up to the top. */
        private fun morePages(item: Node?, blocks: List<Grid>, dock: Int, width: Float, height: Float): Grid {
            val main = blocks.maxByOrNull { it.columns * it.rows } ?: Grid(18f, 130f, width - 36f, 4, 5, 113f, true)
            var top = main.y
            while (top - main.rowHeight >= 96f) top -= main.rowHeight
            val rows = main.rows + Math.round((main.y - top) / main.rowHeight)
            item?.allow("x", "y", "width", "columns", "rows", "rowHeight", "labels")
            val columns = item?.number("columns", 1f, 8f, main.columns.toFloat())?.toInt() ?: main.columns
            val fits = ((MAX_ICONS - dock) / columns).coerceAtLeast(1)
            val asked = item?.number("rows", 1f, 12f, minOf(rows, fits).toFloat())?.toInt() ?: minOf(rows, fits)
            if (asked > fits) throw item!!.problem("$asked rows of $columns are too many. With the dock, a page can hold $MAX_ICONS icons")
            return Grid(
                x = item?.number("x", -500f, 4000f, main.x) ?: main.x,
                y = item?.number("y", -500f, height, top) ?: top,
                width = item?.number("width", 20f, 4000f, main.width) ?: main.width,
                columns = columns, rows = asked,
                rowHeight = item?.number("rowHeight", 20f, 600f, main.rowHeight) ?: main.rowHeight,
                labels = item?.flag("labels", main.labels) ?: main.labels
            )
        }

        private fun text(item: Node, kind: String, themeColor: Int): TextSpec {
            item.allow("type", "x", "y", "size", "weight", "spacing", "align", "format", "text", "color", "dots")
            val align = item.text("align", "left")
            if (align !in listOf("left", "center", "right")) throw item.problem("\"align\" must be left, center or right")
            val format = when (kind) {
                "clock" -> item.text("format", "auto")
                "date" -> item.text("format", "EEEE, d MMMM")
                "text" -> item.text("text")
                else -> ""
            }
            if (kind == "date" || (kind == "clock" && format != "auto")) {
                try {
                    SimpleDateFormat(format, Locale.US)
                } catch (e: IllegalArgumentException) {
                    throw item.problem("\"$format\" is not a time format. An example is \"EEEE, d MMMM\"")
                }
            }
            return TextSpec(
                kind = kind,
                x = item.number("x", -2000f, 4000f),
                y = item.number("y", -2000f, 6000f),
                size = item.number("size", 6f, 400f),
                weight = item.number("weight", 100f, 900f, 400f).toInt(),
                spacing = item.number("spacing", -0.3f, 1f, 0f),
                align = align,
                format = format,
                color = if (item.has("color")) item.color("color") else themeColor,
                dots = item.flag("dots", false)
            )
        }

        private fun icons(
            item: Node, colors: Map<String, FloatArray>, glyphs: Map<String, String>, out: ArrayList<Slot>,
            groups: ArrayList<Grid>
        ) {
            item.allow("type", "x", "y", "width", "columns", "rowHeight", "labels", "dock", "apps")
            val x = item.number("x", -500f, 4000f)
            val y = item.number("y", -500f, 6000f)
            val width = item.number("width", 20f, 4000f)
            val columns = item.number("columns", 1f, 10f).toInt()
            val rowHeight = item.number("rowHeight", 20f, 600f, 113f)
            val labels = item.flag("labels", true)
            val apps = item.children("apps")
            groups.add(Grid(x, y, width, columns, ((apps.size + columns - 1) / columns).coerceAtLeast(1), rowHeight, labels))
            for ((i, app) in apps.withIndex()) {
                app.allow("app", "icon", "label", "color")
                val name = app.text("app")
                val icon = app.text("icon", if (name in glyphs) name else "").ifEmpty { null }
                if (icon != null && icon !in glyphs) {
                    throw app.problem("there is no drawing called \"$icon\" in the glyphs of theme.json")
                }
                val color = app.text("color", "")
                out.add(
                    Slot(
                        app = name,
                        icon = icon,
                        label = app.text("label", "").ifEmpty { null },
                        rgb = when {
                            color.isEmpty() -> CLEAR
                            color.startsWith("#") -> rgb(app.color("color"))
                            else -> colors[color]
                                ?: throw app.problem("there is no colour called \"$color\" in the colors of theme.json")
                        },
                        x = x + width / columns * (i % columns + 0.5f),
                        y = y + rowHeight * (i / columns),
                        showLabel = labels,
                        group = groups.size - 1,
                        column = i % columns,
                        row = i / columns
                    )
                )
            }
        }

        private fun rgb(color: Int) =
            floatArrayOf((color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f)

        private fun decode(bytes: ByteArray) = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")

        private fun open(files: ThemeFiles, name: String): Node {
            val text = decode(files.bytes(name) ?: throw ThemeProblem(name, "this file is missing"))
            try {
                return Node(JSONObject(text), name, "")
            } catch (e: JSONException) {
                throw ThemeProblem(name, explain(e.message ?: "not valid JSON", text))
            }
        }

        /** Turns "Unterminated array at character 812 of ..." into a line number. */
        private fun explain(message: String, text: String): String {
            val found = Regex("(.*?) at character (\\d+)", RegexOption.DOT_MATCHES_ALL).find(message)
                ?: return "this is not valid JSON. Check that the file starts with { and is not empty"
            val at = found.groupValues[2].toInt().coerceIn(0, text.length)
            val line = text.substring(0, at).count { it == '\n' } + 1
            return "mistake near line $line. ${found.groupValues[1]}. Look for a missing comma, quote or bracket"
        }
    }
}

/** A JSON object that knows where it is in the file, so mistakes can be pointed out. */
class Node(private val data: JSONObject, private val file: String, private val path: String) {

    fun problem(detail: String) = ThemeProblem(file, if (path.isEmpty()) detail else "in $path, $detail")

    fun has(key: String) = data.has(key) && !data.isNull(key)
    fun keys(): List<String> = data.keys().asSequence().filter { it != "note" }.toList()

    /** Catches spelling mistakes, which would otherwise be ignored without a word. */
    fun allow(vararg names: String) {
        for (key in keys()) {
            if (key !in names) throw problem("\"$key\" is not a setting here. The settings are ${names.joinToString(", ")}")
        }
    }

    fun number(key: String, min: Float, max: Float, default: Float? = null): Float {
        if (!has(key)) return default ?: throw problem("\"$key\" is missing")
        val value = (data.get(key) as? Number)?.toFloat()
        if (value == null || value.isNaN() || value < min || value > max) {
            throw problem("\"$key\" must be a number from ${tidy(min)} to ${tidy(max)}")
        }
        return value
    }

    fun text(key: String, default: String? = null): String {
        if (!has(key)) return default ?: throw problem("\"$key\" is missing")
        return data.get(key) as? String ?: throw problem("\"$key\" must be text in quotes")
    }

    fun flag(key: String, default: Boolean): Boolean {
        if (!has(key)) return default
        return data.get(key) as? Boolean ?: throw problem("\"$key\" must be true or false")
    }

    /** Reads #RRGGBB, or #AARRGGBB where AA is how solid the colour is. */
    fun color(key: String): Int {
        val hex = text(key).removePrefix("#")
        val value = if (hex.all { it in "0123456789abcdefABCDEF" }) hex.toLongOrNull(16) else null
        return when {
            value != null && hex.length == 6 -> (value or 0xFF000000L).toInt()
            value != null && hex.length == 8 -> value.toInt()
            else -> throw problem("\"$key\" must be a colour like \"#CE680E\"")
        }
    }

    fun optionalChild(key: String): Node? {
        if (!has(key)) return null
        val o = data.get(key) as? JSONObject ?: throw problem("\"$key\" must be a group in { }")
        return Node(o, file, place(key))
    }

    fun child(key: String): Node = optionalChild(key) ?: throw problem("\"$key\" is missing")

    fun list(key: String, required: Boolean): List<Any> {
        if (!has(key)) return if (required) throw problem("\"$key\" is missing") else emptyList()
        val a = data.get(key) as? JSONArray ?: throw problem("\"$key\" must be a list in [ ]")
        val out = ArrayList<Any>()
        // A comma after the last item reads as an empty item. That is harmless, so skip it.
        for (i in 0 until a.length()) if (!a.isNull(i)) out.add(a.get(i))
        return out
    }

    fun children(key: String): List<Node> = list(key, true).mapIndexed { i, item ->
        val o = item as? JSONObject ?: throw problem("item ${i + 1} of \"$key\" must be a group in { }")
        val name = (o.opt("type") ?: o.opt("app"))?.let { " ($it)" } ?: ""
        Node(o, file, place("$key item ${i + 1}$name"))
    }

    private fun place(key: String) = if (path.isEmpty()) key else "$path, $key"
    private fun tidy(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
}

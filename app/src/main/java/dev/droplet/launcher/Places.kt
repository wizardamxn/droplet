package dev.droplet.launcher

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What sits in one place on the home screen. */
sealed class Content {
    /** What the theme says: a role such as "phone", or a package name. */
    class Role(val name: String) : Content()

    /** An app picked by hand. With [drawing] it uses that drawing of the theme, otherwise its own icon. */
    class App(val key: String, val drawing: String?) : Content()

    class Folder(val name: String, val items: List<Content>) : Content()

    /** A widget, [wide] places wide and [tall] places high. It is remembered at its upper left place. */
    class Widget(val id: Int, val wide: Int, val tall: Int) : Content()

    object Empty : Content()

    fun write(): JSONObject = when (this) {
        is Role -> JSONObject().put("role", name)
        is App -> JSONObject().put("app", key).apply { drawing?.let { put("drawing", it) } }
        is Folder -> JSONObject().put("folder", name).put("items", JSONArray().apply { for (i in items) put(i.write()) })
        is Widget -> JSONObject().put("widget", id).put("wide", wide).put("tall", tall)
        Empty -> JSONObject().put("empty", true)
    }

    companion object {
        fun read(o: JSONObject): Content = when {
            o.has("role") -> Role(o.getString("role"))
            o.has("app") -> App(o.getString("app"), if (o.has("drawing")) o.getString("drawing") else null)
            o.has("folder") -> {
                val list = o.getJSONArray("items")
                Folder(o.getString("folder"), List(list.length()) { read(list.getJSONObject(it)) })
            }
            o.has("widget") -> Widget(o.getInt("widget"), o.getInt("wide"), o.getInt("tall"))
            else -> Empty
        }
    }
}

/**
 * Remembers how you arranged your home screen. Places are named after the theme's slots,
 * so the arrangement stays when the theme changes.
 */
class Places(private val store: Store) {

    interface Store {
        fun get(slot: String): String?
        fun put(slot: String, value: String?)
    }

    /** Places on the pages after the first belong to no role, so they start empty. */
    private fun first(slot: String) = if (slot.startsWith(Home.PAGE)) Content.Empty else Content.Role(slot)

    fun at(slot: String): Content {
        val text = store.get(slot) ?: return first(slot)
        if (!text.startsWith("{")) {
            // Saved by version 0.4.
            return Content.App(text.substringBefore('|'), if (text.endsWith("|own")) null else slot)
        }
        return try {
            Content.read(JSONObject(text))
        } catch (e: JSONException) {
            first(slot)
        }
    }

    fun put(slot: String, content: Content) {
        val plain = if (slot.startsWith(Home.PAGE)) content == Content.Empty else content is Content.Role && content.name == slot
        store.put(slot, if (plain) null else content.write().toString())
    }

    fun isChanged(slot: String) = store.get(slot) != null

    fun swap(a: String, b: String) {
        val first = at(a)
        put(a, at(b))
        put(b, first)
    }

    /** Puts what is in [from] together with what is in [into]. False if the folder is full. */
    fun join(from: String, into: String): Boolean {
        val moving = at(from)
        val there = at(into)
        if (moving is Content.Widget || there is Content.Widget) return false
        val all = parts(there) + parts(moving)
        if (all.size > MOST) return false
        val name = (there as? Content.Folder ?: moving as? Content.Folder)?.name ?: "Folder"
        put(into, Content.Folder(name, all))
        put(from, Content.Empty)
        return true
    }

    fun rename(slot: String, name: String) {
        val folder = at(slot) as? Content.Folder ?: return
        put(slot, Content.Folder(name, folder.items))
    }

    /** Takes one item out of a folder. A folder with a single item left turns back into that item. */
    fun takeOut(slot: String, index: Int): Content? {
        val folder = at(slot) as? Content.Folder ?: return null
        val item = folder.items.getOrNull(index) ?: return null
        val rest = folder.items.filterIndexed { i, _ -> i != index }
        put(slot, when (rest.size) {
            0 -> Content.Empty
            1 -> rest[0]
            else -> Content.Folder(folder.name, rest)
        })
        return item
    }

    /** Puts something new together with what is in [into]. False if the folder is full. */
    fun add(content: Content, into: String): Boolean {
        val there = at(into)
        if (content is Content.Widget || there is Content.Widget) return false
        val all = parts(there) + parts(content)
        if (all.size > MOST) return false
        val name = (there as? Content.Folder ?: content as? Content.Folder)?.name ?: "Folder"
        put(into, Content.Folder(name, all))
        return true
    }

    /** Takes page [page] out. The pages after it move up, so all [count] pages have to be known. Counted from 0. */
    fun removePage(page: Int, count: Int) {
        for (p in page until count) for (i in 0 until Theme.MAX_ICONS) {
            put(Home.name(p, i), if (p + 1 < count) at(Home.name(p + 1, i)) else Content.Empty)
        }
    }

    private fun parts(c: Content): List<Content> = when (c) {
        is Content.Folder -> c.items
        Content.Empty -> emptyList()
        else -> listOf(c)
    }

    companion object {
        const val MOST = 16
    }
}

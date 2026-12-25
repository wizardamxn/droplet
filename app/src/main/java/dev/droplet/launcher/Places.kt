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

    object Empty : Content()

    fun write(): JSONObject = when (this) {
        is Role -> JSONObject().put("role", name)
        is App -> JSONObject().put("app", key).apply { drawing?.let { put("drawing", it) } }
        is Folder -> JSONObject().put("folder", name).put("items", JSONArray().apply { for (i in items) put(i.write()) })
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

    fun at(slot: String): Content {
        val text = store.get(slot) ?: return Content.Role(slot)
        if (!text.startsWith("{")) {
            // Saved by version 0.4.
            return Content.App(text.substringBefore('|'), if (text.endsWith("|own")) null else slot)
        }
        return try {
            Content.read(JSONObject(text))
        } catch (e: JSONException) {
            Content.Role(slot)
        }
    }

    fun put(slot: String, content: Content) {
        val plain = content is Content.Role && content.name == slot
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

    private fun parts(c: Content): List<Content> = when (c) {
        is Content.Folder -> c.items
        Content.Empty -> emptyList()
        else -> listOf(c)
    }

    companion object {
        const val MOST = 16
    }
}

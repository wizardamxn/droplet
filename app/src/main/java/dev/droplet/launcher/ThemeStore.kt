package dev.droplet.launcher

import android.content.Context
import java.io.File
import java.io.FileNotFoundException

/** Themes that come with the app, plus edited or new ones sent from a computer. */
class ThemeStore(private val context: Context) {

    private val folder = File(context.filesDir, "themes")

    private inner class BuiltIn(override val id: String) : ThemeFiles {
        override fun bytes(name: String): ByteArray? = try {
            context.assets.open("themes/$id/$name").use { it.readBytes() }
        } catch (e: FileNotFoundException) {
            null
        }
    }

    /** Line drawings that every theme can use. */
    val engineGlyphs: Map<String, String> by lazy {
        Theme.readGlyphs(context.assets.open("engine/glyphs.json").bufferedReader().use { it.readText() })
    }

    fun read(files: ThemeFiles): Theme = Theme.read(files, engineGlyphs)

    fun builtIn(): List<String> = context.assets.list("themes")!!.toList().sorted()
    fun isEdited(id: String) = File(folder, id).isDirectory

    fun ids(): List<String> {
        val own = folder.list()?.filter { isEdited(it) && isSafe(it) } ?: emptyList()
        return (builtIn() + own).distinct().sorted()
    }

    fun files(id: String): ThemeFiles = if (isEdited(id)) FolderFiles(File(folder, id)) else BuiltIn(id)
    fun original(id: String): ThemeFiles = BuiltIn(id)

    /** Replaces the saved copy of a theme in one move, so a half-written theme can never be left behind. */
    fun save(id: String, files: Map<String, ByteArray>) {
        folder.mkdirs()
        val fresh = File(folder, ".new")
        val old = File(folder, ".old")
        fresh.deleteRecursively()
        old.deleteRecursively()
        fresh.mkdirs()
        for ((name, bytes) in files) File(fresh, name).writeBytes(bytes)
        val home = File(folder, id)
        if (home.exists()) home.renameTo(old)
        check(fresh.renameTo(home)) { "The phone could not save the theme" }
        old.deleteRecursively()
    }

    /** Removes the copy from the computer. A theme that came with the app returns to its original. */
    fun forget(id: String) {
        File(folder, id).deleteRecursively()
    }

    companion object {
        /** Folder and file names may only use plain characters, so nothing can be written elsewhere. */
        fun isSafe(name: String) = name.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}"))
    }
}

package dev.droplet.launcher

/**
 * Finds out which widget stopped the home screen, so that it does not happen again at every start.
 * A widget is watched from the moment it is built until it has been on screen for a while.
 * It knows nothing about Android, so it can be tested alone.
 */
class Suspects(private val store: Store) {

    interface Store {
        fun get(name: String): String

        /** Has to be on disk when it returns, because the next moment may be the last one. */
        fun put(name: String, value: String)
    }

    private fun read(name: String) = store.get(name).split(' ').mapNotNull { it.toIntOrNull() }.toSet()
    private fun write(name: String, ids: Set<Int>) {
        if (read(name) != ids) store.put(name, ids.joinToString(" "))
    }

    /** Call this right before a widget is built. */
    fun begin(id: Int) = write(WATCHED, read(WATCHED) + id)

    /** These widgets have been on screen for a while and all is well. */
    fun survived(ids: Set<Int>) {
        write(WATCHED, read(WATCHED) - ids)
        write(PROVEN, read(PROVEN) + ids)
        if (read(WATCHED).isEmpty()) write(STRIKES, emptySet())
    }

    /** Call this at the start. [crashed] tells how the last run ended. Returns the widgets that are turned off now. */
    fun start(crashed: Boolean): Set<Int> {
        val watched = read(WATCHED)
        write(WATCHED, emptySet())
        if (!crashed || watched.isEmpty()) return emptySet()
        val new = watched - read(PROVEN)
        val again = read(STRIKES).isNotEmpty()
        // One that has worked before is blamed only if it happens twice in a row.
        val blamed = if (new.isNotEmpty()) new else if (again) watched else emptySet()
        write(STRIKES, if (blamed.isEmpty()) setOf(1) else emptySet())
        write(OFF, read(OFF) + blamed)
        return blamed
    }

    fun isOff(id: Int) = id in read(OFF)

    /** Gives it another chance. */
    fun retry(id: Int) {
        write(OFF, read(OFF) - id)
        write(PROVEN, read(PROVEN) - id)
    }

    fun forget(id: Int) {
        retry(id)
        write(WATCHED, read(WATCHED) - id)
    }

    private companion object {
        const val WATCHED = "watched"
        const val PROVEN = "proven"
        const val OFF = "off"
        const val STRIKES = "strikes"
    }
}

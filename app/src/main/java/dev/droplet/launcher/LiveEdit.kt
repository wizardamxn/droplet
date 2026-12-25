package dev.droplet.launcher

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * Receives theme folders from a computer over USB.
 *
 * It listens on a socket inside the phone, which no network can reach. The computer gets to it through
 * "adb forward". Only adb is answered: other apps on the phone are turned away.
 */
class LiveEdit(private val apply: (id: String, files: Map<String, ByteArray>) -> String) {

    @Volatile private var running = false
    private var server: LocalServerSocket? = null

    @Synchronized fun start() {
        if (running) return
        running = true
        thread(name = "live-edit", isDaemon = true) { listen() }
    }

    @Synchronized fun stop() {
        if (!running) return
        running = false
        // Closing alone does not wake a waiting accept(), so knock once.
        try {
            LocalSocket().use { it.connect(LocalSocketAddress(NAME)) }
        } catch (e: IOException) {
            // Nobody was waiting.
        }
    }

    private fun listen() {
        val socket = open() ?: return
        try {
            while (running) {
                try {
                    socket.accept().use { client ->
                        val uid = client.peerCredentials.uid
                        if (running && (uid == SHELL || uid == ROOT)) {
                            client.soTimeout = 10_000
                            serve(client.inputStream, client.outputStream, apply)
                        }
                    }
                } catch (e: IOException) {
                    // The cable was pulled or the script stopped. Wait for the next one.
                }
            }
        } finally {
            socket.close()
        }
    }

    /** The name can stay taken for a moment after a restart, so try for a few seconds. */
    private fun open(): LocalServerSocket? {
        repeat(20) {
            if (!running) return null
            try {
                return LocalServerSocket(NAME)
            } catch (e: IOException) {
                Thread.sleep(300)
            }
        }
        running = false
        return null
    }

    companion object {
        const val NAME = "droplet-live"
        private const val ROOT = 0
        private const val SHELL = 2000
        private const val MOST_FILES = 60
        private const val MOST_BYTES = 32 * 1024 * 1024

        /**
         * One exchange. The computer sends one line of JSON that lists the files, then their contents.
         * The phone answers with one line of JSON that says whether the theme is on screen.
         */
        fun serve(input: InputStream, output: OutputStream, apply: (String, Map<String, ByteArray>) -> String) {
            val answer = JSONObject()
            try {
                val data = DataInputStream(input.buffered())
                val head = JSONObject(line(data))
                val id = head.getString("theme")
                if (!ThemeStore.isSafe(id)) throw ThemeProblem("folder", "\"$id\" is not a usable theme name")
                val list = head.getJSONArray("files")
                if (list.length() > MOST_FILES) throw ThemeProblem("folder", "a theme can have at most $MOST_FILES files")
                val files = LinkedHashMap<String, ByteArray>()
                var total = 0L
                for (i in 0 until list.length()) {
                    val name = list.getJSONObject(i).getString("name")
                    val size = list.getJSONObject(i).getInt("size")
                    if (!ThemeStore.isSafe(name)) throw ThemeProblem("folder", "\"$name\" is not a usable file name")
                    total += size
                    if (size < 0 || total > MOST_BYTES) throw ThemeProblem("folder", "a theme can be at most 32 MB")
                    files[name] = ByteArray(size).also { data.readFully(it) }
                }
                answer.put("message", apply(id, files)).put("ok", true)
            } catch (e: ThemeProblem) {
                answer.put("message", e.message).put("ok", false)
            } catch (e: JSONException) {
                answer.put("message", "The phone did not understand the script. Use the script that came with this app").put("ok", false)
            } catch (e: EOFException) {
                return
            } catch (e: RuntimeException) {
                answer.put("message", "The phone could not use this theme. ${e.message ?: e}").put("ok", false)
            }
            output.write((answer.toString() + "\n").toByteArray())
            output.flush()
        }

        private fun line(data: DataInputStream): String {
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val b = data.readUnsignedByte()
                if (b == '\n'.code) return out.toString("UTF-8")
                if (out.size() > 65_536) throw JSONException("The first line is too long")
                out.write(b)
            }
        }
    }
}

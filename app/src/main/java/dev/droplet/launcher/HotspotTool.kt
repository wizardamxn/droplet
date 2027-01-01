package dev.droplet.launcher

import android.content.Context
import android.content.ContextWrapper
import android.os.IBinder
import android.os.Looper
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlin.system.exitProcess

/**
 * Turns the hotspot on or off, with the name and password it already has. It is not part of the app that you see:
 * the script in kit/phone starts it as a program of its own, with the rights of USB debugging. An app may not do this.
 * "check" only tries everything up to that point, and changes nothing.
 */
object HotspotTool {

    private const val WIFI = 0

    @JvmStatic
    fun main(args: Array<String>) {
        val said = try {
            act(args.firstOrNull() ?: "check")
        } catch (e: InvocationTargetException) {
            "failed: ${e.targetException}"
        } catch (e: Exception) {
            "failed: $e"
        }
        println(said)
        // Threads that Android started would keep the program alive.
        exitProcess(if (said.startsWith("failed")) 1 else 0)
    }

    private fun act(job: String): String {
        val kind = Class.forName("android.net.TetheringManager")
        val news = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val start = kind.getMethod("startTethering", Int::class.javaPrimitiveType, Executor::class.java, news)
        val stop = kind.getMethod("stopTethering", Int::class.javaPrimitiveType)
        val manager = manager(kind)
        when (job) {
            "off" -> {
                stop.invoke(manager, WIFI)
                // The request travels on another thread.
                Thread.sleep(800)
                return "asked to stop"
            }
            "on" -> {
                val done = CountDownLatch(1)
                var result = "failed: no answer"
                val answer = Proxy.newProxyInstance(HotspotTool::class.java.classLoader, arrayOf(news)) { me, method, with ->
                    when (method.name) {
                        "onTetheringStarted" -> { result = "started"; done.countDown(); null }
                        "onTetheringFailed" -> { result = "failed: code ${with?.firstOrNull()}"; done.countDown(); null }
                        "hashCode" -> System.identityHashCode(me)
                        "equals" -> me === with?.firstOrNull()
                        "toString" -> "HotspotTool"
                        else -> null
                    }
                }
                start.invoke(manager, WIFI, Executor { it.run() }, answer)
                done.await(8, TimeUnit.SECONDS)
                return result
            }
            else -> return "ready, hotspot supported: ${kind.getMethod("isTetheringSupported").invoke(manager)}"
        }
    }

    private fun manager(kind: Class<*>): Any {
        if (Looper.getMainLooper() == null) @Suppress("DEPRECATION") Looper.prepareMainLooper()
        val thread = Class.forName("android.app.ActivityThread")
        val system = thread.getMethod("getSystemContext").invoke(thread.getMethod("systemMain").invoke(null)) as Context
        // Requests have to carry the name that belongs to these rights.
        val shell = object : ContextWrapper(system) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
            override fun getAttributionTag(): String? = null
            override fun getApplicationContext(): Context = this
        }
        val service = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
        val door = Supplier { service.invoke(null, "tethering") as IBinder? }
        return kind.getConstructor(Context::class.java, Supplier::class.java).newInstance(shell, door)
    }
}

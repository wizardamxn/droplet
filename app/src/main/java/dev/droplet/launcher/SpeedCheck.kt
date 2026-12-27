package dev.droplet.launcher

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.view.WindowManager
import java.util.Locale

/** Runs the speed test: 6 runs of 6 seconds with droplets, whole pages or the list of apps moving non-stop. */
class SpeedCheck(
    private val activity: Activity,
    private val renderer: GlassRenderer,
    private val ui: Handler,
    private val scene: () -> Scene?,
    private val say: (String) -> Unit,
    private val wake: () -> Unit,
    /** Shows the results. */
    private val show: (String) -> Unit
) {
    @Volatile private var log: TestRun? = null
    private var tested: Scene? = null
    private var before = 2

    val running: Boolean get() = tested != null

    fun frame(now: Long, cpu: Long, redrawn: Float) {
        val late = renderer.rowTimes.lateInPicture()
        log?.frame(now, cpu, redrawn, late)
    }

    fun gpu(nanos: Long) {
        log?.gpu(nanos)
    }

    fun start(about: () -> String) {
        if (running) return
        val s = scene() ?: return
        tested = s
        before = renderer.quality
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val runs = listOf(
            TestRun("Full glass, one droplet moving", 2, 1),
            TestRun("Full glass, three droplets moving", 2, 3),
            TestRun("Full glass, swiping pages", 2, 0),
            TestRun("Full glass, scrolling all apps", 2, TestRun.LIST),
            TestRun("Lite glass, three droplets moving", 1, 3),
            TestRun("Flat, three droplets moving", 0, 3)
        )
        run(runs, 0, about)
    }

    private fun run(runs: List<TestRun>, at: Int, about: () -> String) {
        if (at == runs.size) {
            stop()
            report(runs, about())
            return
        }
        val s = tested ?: return
        val current = runs[at]
        renderer.quality = current.quality
        renderer.timing = true
        // No droplets means that the pages move instead.
        renderer.slideTest = current.droplets == 0
        renderer.listTest = current.droplets == TestRun.LIST
        synchronized(s) { if (current.droplets > 0) s.startDemo(current.droplets) else s.stopDemo() }
        say("Test ${at + 1} of ${runs.size}, keep the screen open")
        wake()
        // Let the phone settle for a second before counting.
        ui.postDelayed({
            if (!running) return@postDelayed
            renderer.rowTimes.reset()
            log = current
            ui.postDelayed({
                log = null
                current.refreshHz = renderer.refreshHz
                if (current.droplets == TestRun.LIST) current.rows = renderer.rowTimes.report()
                if (running) run(runs, at + 1, about)
            }, 5000)
        }, 1000)
    }

    fun stop() {
        val s = tested ?: return
        tested = null
        log = null
        renderer.timing = false
        renderer.slideTest = false
        renderer.listTest = false
        renderer.quality = before
        synchronized(s) { s.stopDemo() }
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        say("")
        wake()
    }

    private fun report(runs: List<TestRun>, about: String) {
        val b = StringBuilder()
        for (r in runs) {
            val gpuTime = r.gpuMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "not available"
            b.append(
                String.format(
                    Locale.US,
                    "%s: %s\n%.1f fps, %.1f%% late frames, longest wait %.0f ms\n" +
                        "Processor %.1f ms, graphics %s, %.0f%% of screen redrawn\n\n",
                    r.name, r.verdict, r.fps, r.latePercent, r.worstMs, r.cpuMs, gpuTime, r.sharePercent
                )
            )
        }
        b.append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n$about")
        // The window cuts off long texts, so the details come last. They are in the copied results.
        for (r in runs) {
            b.append("\n\n${r.name}\n${r.detail()}")
            if (r.rows.isNotEmpty()) b.append("\n${r.rows}")
        }
        show(b.toString())
    }
}

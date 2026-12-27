package dev.droplet.launcher

import java.util.Locale

/**
 * One part of the speed test: a glass quality, with some droplets moving non-stop.
 * Without droplets the pages move, and with [LIST] the list of all apps does.
 */
class TestRun(val name: String, val quality: Int, val droplets: Int) {
    /** How often the screen refreshed during this run. */
    var refreshHz = 60f

    private var first = 0L
    private var last = 0L
    private var frames = 0
    private val gaps = ArrayList<Long>()
    private var cpuTotal = 0L
    private var shareTotal = 0f
    private var gpuTotal = 0L
    private var gpuFrames = 0
    private var worst = 0L

    // For every gap: how long the picture before it took on the processor, and how many rows were late in it.
    private val cpus = ArrayList<Long>()
    private val lates = ArrayList<Int>()
    private var lastCpu = 0L
    private var lastLate = 0
    private var gpuWorst = 0L

    /** How the rows of the list got ready, or empty. */
    var rows = ""

    @Synchronized fun frame(now: Long, cpu: Long, share: Float, lateRows: Int = 0) {
        if (first == 0L) {
            first = now
        } else {
            val gap = now - last
            frames++
            cpuTotal += cpu
            shareTotal += share
            if (gap > worst) worst = gap
            gaps.add(gap)
            cpus.add(lastCpu)
            lates.add(lastLate)
        }
        last = now
        lastCpu = cpu
        lastLate = lateRows
    }

    @Synchronized fun gpu(nanos: Long) {
        gpuTotal += nanos
        gpuFrames++
        if (nanos > gpuWorst) gpuWorst = nanos
    }

    val fps: Float get() = if (last > first) frames * 1e9f / (last - first) else 0f

    /** Late means the screen had to repeat the previous picture. */
    val latePercent: Float @Synchronized get() = if (frames > 0) gaps.count { it > 1.5e9 / refreshHz } * 100f / frames else 0f
    val cpuMs: Float get() = if (frames > 0) cpuTotal / 1e6f / frames else 0f
    val gpuMs: Float? get() = if (gpuFrames > 0) gpuTotal / 1e6f / gpuFrames else null
    val sharePercent: Float get() = if (frames > 0) shareTotal * 100f / frames else 0f
    val worstMs: Float get() = worst / 1e6f

    /** Where the time of the late pictures went: into drawing them, or somewhere outside of that. */
    @Synchronized fun detail(): String {
        val slow = gaps.indices.filter { gaps[it] > 1.5e9 / refreshHz }
        val inside = slow.sumOf { minOf(cpus[it], gaps[it]) }
        val all = slow.sumOf { gaps[it] }
        val sorted = cpus.sorted()
        return String.format(
            Locale.US,
            "Pictures: middle %.1f ms, longest %.1f. Graphics longest %.1f\n" +
                "Late gaps %d: %.0f ms in all, %.0f of it drawing, %.0f outside. After a late row: %d. Late rows without a late gap: %d",
            (sorted.getOrNull(sorted.size / 2) ?: 0L) / 1e6, (sorted.lastOrNull() ?: 0L) / 1e6, gpuWorst / 1e6,
            slow.size, all / 1e6, inside / 1e6, (all - inside) / 1e6, slow.count { lates[it] > 0 },
            gaps.indices.count { lates[it] > 0 && gaps[it] <= 1.5e9 / refreshHz }
        )
    }

    val verdict: String get() = when {
        fps >= refreshHz * 0.95f && latePercent < 3f -> "smooth"
        fps >= 55f && latePercent < 12f -> "fine"
        else -> "too slow"
    }

    companion object {
        const val LIST = -1
    }
}

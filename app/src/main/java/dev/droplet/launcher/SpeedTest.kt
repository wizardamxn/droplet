package dev.droplet.launcher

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

    @Synchronized fun frame(now: Long, cpu: Long, share: Float) {
        if (first == 0L) {
            first = now
        } else {
            val gap = now - last
            frames++
            cpuTotal += cpu
            shareTotal += share
            if (gap > worst) worst = gap
            gaps.add(gap)
        }
        last = now
    }

    @Synchronized fun gpu(nanos: Long) {
        gpuTotal += nanos
        gpuFrames++
    }

    val fps: Float get() = if (last > first) frames * 1e9f / (last - first) else 0f

    /** Late means the screen had to repeat the previous picture. */
    val latePercent: Float @Synchronized get() = if (frames > 0) gaps.count { it > 1.5e9 / refreshHz } * 100f / frames else 0f
    val cpuMs: Float get() = if (frames > 0) cpuTotal / 1e6f / frames else 0f
    val gpuMs: Float? get() = if (gpuFrames > 0) gpuTotal / 1e6f / gpuFrames else null
    val sharePercent: Float get() = if (frames > 0) shareTotal * 100f / frames else 0f
    val worstMs: Float get() = worst / 1e6f

    val verdict: String get() = when {
        fps >= refreshHz * 0.95f && latePercent < 3f -> "smooth"
        fps >= 55f && latePercent < 12f -> "fine"
        else -> "too slow"
    }

    companion object {
        const val LIST = -1
    }
}

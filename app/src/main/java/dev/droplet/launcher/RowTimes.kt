package dev.droplet.launcher

import java.util.Locale

/** Measures how the rows of the list get ready, for one part of the speed test. Knows nothing about Android. Times in nanoseconds. */
class RowTimes {
    // Drawing icons and names, on the background thread.
    private var drawn = 0
    private var took = 0L
    private var tookMost = 0L
    private var worked = 0L
    private var nice = 0
    private val cores = sortedMapOf<Int, Int>()

    // Rows that were seen before they were ready, on the GL thread.
    private var late = 0
    private var waited = 0L
    private var waitedMost = 0L
    private var filled = 0L
    private var filledMost = 0L
    private var lateNow = 0

    // Handing pictures to the graphics chip, on the GL thread.
    private var sent = 0
    private var sending = 0L
    private var sendingMost = 0L

    @Synchronized fun reset() {
        drawn = 0; took = 0; tookMost = 0; worked = 0
        cores.clear()
        late = 0; waited = 0; waitedMost = 0; filled = 0; filledMost = 0
        sent = 0; sending = 0; sendingMost = 0
    }

    /** A row was drawn. It [took] this long by the clock, and the thread really [worked] for this long. A [core] below 0 is unknown. */
    @Synchronized fun drew(took: Long, worked: Long, nice: Int, core: Int) {
        drawn++
        this.took += took
        tookMost = maxOf(tookMost, took)
        this.worked += worked
        this.nice = nice
        cores[core] = (cores[core] ?: 0) + 1
    }

    /** A row was late. The GL thread [waited] for its pictures, and needed [all] this time for everything. */
    @Synchronized fun filled(waited: Long, all: Long) {
        late++
        lateNow++
        this.waited += waited
        waitedMost = maxOf(waitedMost, waited)
        filled += all
        filledMost = maxOf(filledMost, all)
    }

    /** The icons and names of a row were handed over. */
    @Synchronized fun sent(took: Long) {
        sent++
        sending += took
        sendingMost = maxOf(sendingMost, took)
    }

    /** How many rows were late in the picture that was just drawn. */
    @Synchronized fun lateInPicture(): Int = lateNow.also { lateNow = 0 }

    @Synchronized fun report(): String {
        val rows = drawn.coerceAtLeast(1)
        return String.format(
            Locale.US,
            "Rows drawn %d: %.1f ms each, longest %.1f, of that %.1f working. Priority %d, cores %s\n" +
                "Rows late %d: waited %.1f ms in all, longest %.1f. With painting %.1f in all, longest %.1f\n" +
                "Rows sent %d: %.1f ms each, longest %.1f",
            drawn, ms(took) / rows, ms(tookMost), ms(worked) / rows, nice,
            cores.entries.joinToString(" ") { "${if (it.key < 0) "?" else it.key.toString()}:${it.value}" }.ifEmpty { "-" },
            late, ms(waited), ms(waitedMost), ms(filled), ms(filledMost),
            sent, ms(sending) / sent.coerceAtLeast(1), ms(sendingMost)
        )
    }

    private fun ms(nanos: Long) = nanos / 1e6
}

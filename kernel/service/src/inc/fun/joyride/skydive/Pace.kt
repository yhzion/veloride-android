package inc.`fun`.joyride.skydive

/** What a request goes through, in the order in which it is told. */
internal enum class Stage {
    /** The microphone took the sentence for finished. */
    ENDED,
    RECOGNIZED,
    /** Sorted, and the sentences before it are disposed of. */
    SORTED,
    /** Put together with the request that it corrects or continues. */
    JOINED,
    ROUTED,
    /** The goal is written. */
    GOAL,
    /** The app to open is found among those installed. */
    APP,
    /** The first look at the screen is there. */
    LOOKED,
    /** The model answered with its first step. */
    PLANNED,
    /** The first input left for the phone. */
    ACTED,
    /** The result was checked. */
    CONFIRMED,
}

/**
 * How long after its last sound one sentence reached each [Stage], written as one line when it is over. A correction
 * is a sentence with a pace of its own. The line holds durations and kinds only, never words, names or screens.
 *
 * [source] is how the request came in, and [since] how many milliseconds ago it ended. Any thread.
 */
internal class Pace(private val source: String, since: Long = 0, private val clock: () -> Long = System::nanoTime,
    private val write: (String) -> Unit) {
    private val began = clock() - since * 1_000_000
    private val reached = arrayOfNulls<Long>(Stage.entries.size)
    private var kind = "unrouted"
    private var opened = false
    /** How it ended, and when. */
    private var over: Pair<String, Long>? = null
    /** An order is with the phone. What it did is told only once it returns, which may be after the end. */
    private var ordering = false

    private fun now() = (clock() - began) / 1_000_000

    /** Only the first time counts: what is done over after an interruption was reached before. */
    @Synchronized fun reached(stage: Stage, ago: Long = 0) {
        if (over == null && reached[stage.ordinal] == null) reached[stage.ordinal] = now() - ago
    }

    @Synchronized fun routed(route: RequestRoute) {
        if (over != null || reached[Stage.ROUTED.ordinal] != null) return
        reached(Stage.ROUTED)
        kind = when (route) {
            is RequestRoute.App -> "open"
            RequestRoute.MediaPanel -> "media"
            RequestRoute.Task -> "screen"
        }
    }

    /** An input left for the phone [ago] milliseconds ago. With [open] it was to open an app, as a step of more. */
    @Synchronized fun acted(ago: Long, open: Boolean) {
        val at = now() - ago
        val end = over
        // Of an order that was under way at the end, only what had left before it counts.
        if (end != null && (!ordering || at > end.second)) return
        if (reached[Stage.ACTED.ordinal] == null) reached[Stage.ACTED.ordinal] = at
        if (open) opened = true
    }

    @Synchronized fun ordered() {
        // A line that is out already is not written again.
        ordering = over == null
    }

    @Synchronized fun returned() {
        if (!ordering) return
        ordering = false
        over?.let(::tell)
    }

    /** The first end counts. Its line is written once, after the order that is under way has returned. */
    @Synchronized fun over(how: String) {
        if (over != null) return
        over = (how to now()).also { if (!ordering) tell(it) }
    }

    private fun tell(end: Pair<String, Long>) {
        val stages = Stage.entries.mapNotNull { stage -> reached[stage.ordinal]?.let { "${stage.name.lowercase()} $it" } }
        write("pace $source ${if (opened && kind == "screen") "open+screen" else kind}: ${(stages + "${end.first} ${end.second}").joinToString()} ms")
    }
}

/** Gives the phone an order. A line that ends meanwhile waits for what came of it. */
internal inline fun <T> Pace?.ordering(order: () -> T): T {
    this?.ordered()
    try {
        return order()
    } finally {
        this?.returned()
    }
}

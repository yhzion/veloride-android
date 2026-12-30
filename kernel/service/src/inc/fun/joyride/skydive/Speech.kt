package inc.`fun`.joyride.skydive

/**
 * What the microphone hears, while it hears it. An utterance begins with [Onset] and ends with [Final] or [Abort];
 * a [Reset] ends all there was before it. The sound of each is a copy that nobody changes.
 */
internal sealed interface Speech {
    val id: Long

    data class Onset(override val id: Long) : Speech
    /** The utterance so far. A later one makes it of no use. */
    data class Partial(override val id: Long, val pcm: ShortArray) : Speech
    /** [truncated]: cut at the longest length while he still spoke, so it is not all he meant to say. */
    data class Final(override val id: Long, val pcm: ShortArray, val truncated: Boolean = false) : Speech
    /** It was no speech after all, or it was cut off. */
    data class Abort(override val id: Long) : Speech
    /**
     * What was heard before counts no more, as when playback blocks the microphone. With the id [SpeechQueue.LOST]
     * it was not meant to go: he is to be told to say it again.
     */
    data class Reset(override val id: Long = 0) : Speech
}

/**
 * Holds what the reading thread has for the main thread, so that a busy main thread cannot make it pile up.
 * The utterances of one queue are numbered in the order in which they are spoken.
 */
internal class SpeechQueue {
    private val waiting = ArrayDeque<Speech>()
    private var newest = 0L
    /** Utterances up to this number were given up: nothing more of them is taken. */
    private var lost = 0L

    /** True if [take] has to be arranged for, since nothing was waiting. */
    @Synchronized fun add(event: Speech): Boolean {
        val idle = waiting.isEmpty()
        if (event is Speech.Reset) {
            // A later reset of the usual kind must not hide a loss that has not been taken yet.
            val loss = Speech.Reset(LOST).takeIf { it in waiting }
            waiting.clear()
            loss?.let { waiting += it }
            if (event != loss) waiting += event
            return idle
        }
        if (event.id <= lost) return false
        // Only the latest partial is of any use, and none once the utterance is over.
        waiting.removeAll { it is Speech.Partial && it.id == event.id }
        if (waiting.size >= MOST) {
            // Too far behind to be acted on. The reset lets go of whatever was already passed on.
            waiting.clear()
            waiting += Speech.Reset(LOST)
            // One that only begins now is whole.
            lost = if (event is Speech.Onset) newest else maxOf(newest, event.id)
            if (event !is Speech.Onset) return idle
        }
        newest = maxOf(newest, event.id)
        waiting += event
        return idle
    }

    @Synchronized fun take(): Speech? = waiting.removeFirstOrNull()

    companion object {
        const val LOST = -1L
        private const val MOST = 12
    }
}

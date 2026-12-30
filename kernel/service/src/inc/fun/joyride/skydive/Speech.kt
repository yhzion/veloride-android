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
    /** What was heard before counts no more, as when playback blocks the microphone. */
    data class Reset(override val id: Long = 0) : Speech
}

/** Holds what the reading thread has for the main thread, so that a busy main thread cannot make it pile up. */
internal class SpeechQueue {
    private val waiting = ArrayDeque<Speech>()

    /** True if [take] has to be arranged for, since nothing was waiting. */
    @Synchronized fun add(event: Speech): Boolean {
        val idle = waiting.isEmpty()
        if (event is Speech.Reset) waiting.clear()
        // Only the latest partial is of any use, and none once the utterance is over.
        waiting.removeAll { it is Speech.Partial && it.id == event.id }
        if (waiting.size >= MOST) {
            // Too far behind to be acted on. The reset lets go of whatever was already passed on.
            waiting.clear()
            waiting += Speech.Reset()
            if (event !is Speech.Onset) return idle
        }
        waiting += event
        return idle
    }

    @Synchronized fun take(): Speech? = waiting.removeFirstOrNull()

    private companion object {
        const val MOST = 12
    }
}

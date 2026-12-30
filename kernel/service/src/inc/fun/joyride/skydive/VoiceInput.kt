package inc.`fun`.joyride.skydive

internal class VoiceInput {
    private var utterances = Utterances()
    private var blocked = false
    /** A block that [feed] has not told of yet, and the utterance it cut off, 0 for none. */
    private var reset = false
    private var cutOff = 0L

    fun setBlocked(value: Boolean): Boolean {
        if (blocked == value) return false
        blocked = value
        if (blocked) {
            reset = true
            if (utterances.announced != 0L) cutOff = utterances.announced
        }
        utterances = utterances.restarted()
        return blocked
    }

    fun add(frame: ShortArray): ShortArray? = if (blocked) null else utterances.add(frame)

    /** The live path. A block is told of with the next frame, even when nothing was being said. */
    fun feed(frame: ShortArray, emit: (Speech) -> Unit) {
        if (reset) {
            if (cutOff != 0L) emit(Speech.Abort(cutOff))
            emit(Speech.Reset())
            reset = false
            cutOff = 0
        }
        if (!blocked) utterances.feed(frame, emit)
    }
}

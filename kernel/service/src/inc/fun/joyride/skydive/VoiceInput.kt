package inc.`fun`.joyride.skydive

internal class VoiceInput {
    private var utterances = Utterances()
    private var blocked = false

    fun setBlocked(value: Boolean): Boolean {
        if (blocked == value) return false
        blocked = value
        utterances = Utterances()
        return blocked
    }

    fun add(frame: ShortArray): ShortArray? = if (blocked) null else utterances.add(frame)
}

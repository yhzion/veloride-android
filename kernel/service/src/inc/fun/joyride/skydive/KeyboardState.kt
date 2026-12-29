package inc.`fun`.joyride.skydive

internal enum class KeyboardState {
    SHOWN, HIDDEN, UNKNOWN;

    companion object {
        @JvmStatic
        fun observed(frontFound: Boolean, complete: Boolean, visibleIme: Boolean, changedDuringRead: Boolean): KeyboardState =
            if (!frontFound || !complete || changedDuringRead) UNKNOWN
            else if (visibleIme) SHOWN else HIDDEN
    }
}

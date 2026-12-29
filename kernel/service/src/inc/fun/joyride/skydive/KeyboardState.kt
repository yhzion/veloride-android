package inc.`fun`.joyride.skydive

internal enum class KeyboardState {
    SHOWN, HIDDEN, UNKNOWN;

    companion object {
        @JvmStatic
        fun observed(frontFound: Boolean, complete: Boolean, visibleIme: Boolean, changedDuringRead: Boolean): KeyboardState =
            if (changedDuringRead) UNKNOWN
            else if (visibleIme) SHOWN else if (frontFound && complete) HIDDEN else UNKNOWN
    }
}

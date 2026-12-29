package inc.`fun`.joyride.skydive

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardStateTest {
    @Test
    fun validOutcomes() {
        assertEquals(KeyboardState.SHOWN, KeyboardState.observed(true, true, true, false))
        assertEquals(KeyboardState.HIDDEN, KeyboardState.observed(true, true, false, false))
    }

    @Test
    fun aVisibleImeIsShownWithoutTheFrontWindow() {
        assertEquals(KeyboardState.SHOWN, KeyboardState.observed(false, true, true, false))
        assertEquals(KeyboardState.UNKNOWN, KeyboardState.observed(false, true, false, false))
    }

    @Test
    fun anIncompleteListCanShowButNotHideTheKeyboard() {
        assertEquals(KeyboardState.SHOWN, KeyboardState.observed(true, false, true, false))
        assertEquals(KeyboardState.UNKNOWN, KeyboardState.observed(true, false, false, false))
    }

    @Test
    fun changeDuringReadIsUnknown() {
        assertEquals(KeyboardState.UNKNOWN, KeyboardState.observed(true, true, true, true))
        assertEquals(KeyboardState.UNKNOWN, KeyboardState.observed(true, true, false, true))
    }
}

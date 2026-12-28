package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class HandsTest {
    private val width = 100
    private fun screen(paint: (Int, Int) -> Int) = ByteArray(width * 200) { paint(it % width, it / width).toByte() }

    @Test fun aPointCountsAsMovedOnlyWhenSomethingElseIsThere() {
        // Rows of a list, each of its own brightness, above a map that never stands still.
        val before = screen { x, y -> if (y < 100) y / 20 * 40 + 20 else (x * 7 + y * 13) % 256 }
        val map = screen { x, y -> if (y < 100) y / 20 * 40 + 20 else (x * 11 + y * 5 + 90) % 256 }
        val scrolled = screen { x, y -> if (y < 100) (y + 20) / 20 * 40 + 20 else (x * 7 + y * 13) % 256 }
        assertFalse(Hands.moved(before, map, width, 50, 50, 12))
        assertTrue(Hands.moved(before, map, width, 50, 150, 12))
        assertTrue(Hands.moved(before, scrolled, width, 50, 50, 12))
        // At the edges of the screen, too.
        assertFalse(Hands.moved(before, before, width, 0, 199, 12))
        assertFalse(Hands.moved(before, map, width, 99, 0, 12))
    }
}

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

    @Test fun aListOfTextCountsAsMovedWhenAnotherRowIsThere() {
        // Rows of 20 with a few strokes on the left and nothing else: most of what is there is empty.
        fun list(from: Int) = screen { x, y -> if (x in 5..34 && y % 20 in 7..13 && (x * 31 + (y / 20 + from) * 17 + y % 20 * 5) % 7 < 3) 30 else 250 }
        for (x in listOf(15, 50, 90)) {
            assertTrue("$x", Hands.moved(list(0), list(1), width, x, 70, 12))
            assertFalse("$x", Hands.moved(list(0), list(0), width, x, 70, 12))
        }
    }

    @Test fun onlyTheTimeInALabelMayGoOn() {
        for ((before, after) in listOf("재생 1:23 / 4:56" to "재생 1:25 / 4:56", "광고 · 5초 후 건너뛰기" to "광고 · 3초 후 건너뛰기", "1:59" to "2:00", "146 · 3분 후" to "146 · 2분 후", "OK" to "OK"))
            assertTrue("$before $after", Hands.ticked(before, after, 2000))
        for ((before, after) in listOf("146 · 3분 후" to "341 · 5분 후", "146 · 3분 후" to "146 · 9분 후", "14:00" to "15:00", "14:00" to "14:10", "1" to "2", "101호" to "102호", "1:23" to "다음 1:23", "5초" to "50초"))
            assertFalse("$before $after", Hands.ticked(before, after, 2000))
        assertTrue(Hands.renumbered("나침반. 방위 5도", "나침반. 방위 17도"))
        for ((before, after) in listOf("1" to "7", "나침반. 방위 5도" to "축척 5도")) assertFalse(Hands.renumbered(before, after))
    }
}

package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class UtterancesTest {
    private val noise = Random(7)

    /** [frames] of sound at [level] of full scale over a quiet room; [level] is asked for each frame. */
    private fun sound(frames: Int, room: Double = .0005, level: (Int) -> Double) = List(frames) { f ->
        ShortArray(Utterances.FRAME) { i ->
            val tone = level(f) * sin(2 * PI * 220 * (f * Utterances.FRAME + i) / Utterances.RATE)
            ((tone + room * (noise.nextDouble() * 2 - 1)) * 32767).toInt().toShort()
        }
    }

    private fun cut(vararg parts: List<ShortArray>): List<ShortArray> {
        val utterances = Utterances()
        return parts.toList().flatten().mapNotNull(utterances::add)
    }

    /** Syllables: 120 ms of sound, 80 ms almost without. */
    private fun speech(level: Double) = sound(30) { if (it % 5 < 3) level else level / 20 }
    private fun silence(frames: Int) = sound(frames) { 0.0 }

    @Test fun silenceIsNoUtterance() = assertEquals(0, cut(silence(500)).size)

    @Test fun eachSentenceIsPassedOnWholeAndOnce() {
        val found = cut(silence(20), speech(.1), silence(40), speech(.1), silence(40))
        assertEquals(2, found.size)
        for (one in found) assertTrue("${one.size}", one.size >= 30 * Utterances.FRAME)
    }

    @Test fun aShortFirstSyllableIsKept() {
        val found = cut(silence(20), sound(2) { .05 }, silence(8), speech(.1), silence(40))
        assertTrue("${found.single().size}", found.single().size >= (2 + 8 + 30) * Utterances.FRAME)
    }

    @Test fun quietSpeechIsHeard() = assertEquals(1, cut(silence(20), speech(.01), silence(40)).size)

    @Test fun speechThatGoesOnForLongIsNotLost() {
        for (shift in 0 until 5) {
            val found = cut(silence(20), sound(700) { if ((it + shift) % 5 < 3) .1 else .005 }, silence(40))
            assertTrue("${found.map { it.size }}", found.sumOf { it.size } >= 700 * Utterances.FRAME)
        }
    }

    @Test fun steadyHumThatBeginsLaterIsNoUtterance() = assertEquals(0, cut(silence(20), sound(700) { .02 }).size)

    @Test fun aClickIsNoUtterance() = assertEquals(0, cut(silence(20), sound(2) { .3 }, silence(60)).size)

    @Test fun blockedPlaybackDropsThePartialUtteranceAndRecognitionResumes() {
        val input = VoiceInput()
        val initial = silence(20) + speech(.10)
        assertTrue(initial.mapNotNull(input::add).isEmpty())
        assertTrue(input.setBlocked(true))
        assertFalse(input.setBlocked(true))
        assertTrue((silence(20) + speech(.10) + silence(40)).mapNotNull(input::add).isEmpty())
        input.setBlocked(false)
        assertTrue(silence(40).mapNotNull(input::add).isEmpty())
        assertEquals(1, (speech(.10) + silence(40)).mapNotNull(input::add).size)
    }

    @Test fun wavSaysHowLongItIs() {
        val file = wav(shortArrayOf(1, -2, 3))
        assertEquals(50, file.size)
        assertEquals("RIFF", String(file, 0, 4))
        assertEquals(listOf<Byte>(1, 0, -2, -1, 3, 0), file.drop(44))
    }
}

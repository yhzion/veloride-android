package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** The live path, fed frame by frame: a frame is 40 ms. */
class SpeechFramesTest {
    private val noise = Random(7)

    private fun sound(frames: Int, level: (Int) -> Double) = List(frames) { f ->
        ShortArray(Utterances.FRAME) { i ->
            val tone = level(f) * sin(2 * PI * 220 * (f * Utterances.FRAME + i) / Utterances.RATE)
            ((tone + .0005 * (noise.nextDouble() * 2 - 1)) * 32767).toInt().toShort()
        }
    }

    /** Syllables: 120 ms of sound, 80 ms almost without. */
    private fun speech(frames: Int) = sound(frames) { if (it % 5 < 3) .1 else .005 }
    private fun silence(frames: Int) = sound(frames) { 0.0 }

    /** Each event with the number of the frame that brought it. */
    private fun heard(input: VoiceInput, frames: List<ShortArray>): List<Pair<Int, Speech>> {
        val events = mutableListOf<Pair<Int, Speech>>()
        frames.forEachIndexed { i, frame -> input.feed(frame) { events += i to it } }
        return events
    }

    private fun events(frames: List<ShortArray>) = heard(VoiceInput(), frames).map { it.second }

    private fun joined(frames: List<ShortArray>) =
        frames.flatMap { it.asIterable() }.toShortArray()

    @Test fun silenceBringsNothing() = assertEquals(emptyList<Speech>(), events(silence(500)))

    @Test fun aShortClickNeverHolds() {
        for (length in 1..3) {
            val frames = silence(20) + sound(length) { .3 } + silence(60)
            assertEquals(emptyList<Speech>(), events(frames))
        }
    }

    @Test fun aSteadyHumIsGivenUpOnceAndNoneOfItGoesOut() {
        val events = events(silence(20) + sound(700) { .02 })
        assertEquals(2, events.size)
        val onset = events[0] as Speech.Onset
        assertEquals(Speech.Abort(onset.id), events[1])
    }

    @Test fun speechIsToldOfWhileItLasts() {
        val frames = silence(20) + speech(50) + silence(40)
        val heard = heard(VoiceInput(), frames)
        val (began, onset) = heard.first()
        // The fourth frame with voice in it: the three of the first syllable, then the first of the next.
        assertEquals(25, began)
        assertTrue(onset is Speech.Onset)
        assertTrue(heard.all { it.second.id == onset.id })
        assertTrue(heard.drop(1).dropLast(1).all { it.second is Speech.Partial })

        val partials = heard.filter { it.second is Speech.Partial }
        assertTrue("first ${partials.first().first}", partials.first().first - 20 < 15)
        // While he speaks on, neither often nor seldom. The last one is for the pause at the end.
        partials.dropLast(1).zipWithNext { a, b -> assertTrue("${b.first - a.first}", b.first - a.first in 12..18) }

        val (ended, event) = heard.last()
        val final = event as Speech.Final
        assertFalse(final.truncated)
        assertTrue(partials.last().first < ended)
        // The whole of it, with the 15 frames up to the one that made it sure to be speech.
        assertArrayEquals(joined(frames.subList(8, ended + 1)), final.pcm)
        for ((_, partial) in partials) {
            val pcm = (partial as Speech.Partial).pcm
            assertArrayEquals(final.pcm.copyOf(pcm.size), pcm)
        }
    }

    @Test fun aShortPauseBringsAPartialBeforeTheEnd() {
        val heard = heard(VoiceInput(), silence(20) + speech(10) + silence(30))
        assertEquals(3, heard.size)
        assertTrue(heard[0].second is Speech.Onset)
        assertTrue(heard[1].second is Speech.Partial)
        assertTrue(heard[2].second is Speech.Final)
        assertEquals(7, heard[2].first - heard[1].first)
    }

    @Test fun whatIsCutAtTheLongestLengthIsNotFollowedByItsTail() {
        val events = events(silence(20) + speech(700) + silence(40) + speech(30) + silence(40))
        val ends = events.filterNot { it is Speech.Partial }
        assertEquals(4, ends.size)
        val first = ends[1] as Speech.Final
        val second = ends[3] as Speech.Final
        assertEquals(Speech.Onset(first.id), ends[0])
        assertTrue(first.truncated)
        assertEquals(500 * Utterances.FRAME, first.pcm.size)
        assertEquals(Speech.Onset(second.id), ends[2])
        assertFalse(second.truncated)
        assertNotEquals(first.id, second.id)
        assertTrue(events.filterIsInstance<Speech.Partial>().all { it.pcm.size <= 250 * Utterances.FRAME })
    }

    @Test fun aLongTailIsSuppressedUntilHeStopsAndTheNextCommandIsClean() {
        // Several times the longest length. With the two soft frames before it, each pause is one short of the end.
        val tail = speech(1200) + silence(10) + speech(1200) + silence(10) + speech(600)
        val input = VoiceInput()
        val long = heard(input, silence(20) + tail).map { it.second }.filterNot { it is Speech.Partial }
        assertEquals(2, long.size)
        val cut = long[1] as Speech.Final
        assertEquals(Speech.Onset(cut.id), long[0])
        assertTrue(cut.truncated)

        assertEquals(emptyList<Pair<Int, Speech>>(), heard(input, silence(13)))
        val next = heard(input, speech(30) + silence(40)).map { it.second }
        val final = next.last() as Speech.Final
        assertEquals(Speech.Onset(final.id), next.first())
        assertFalse(final.truncated)
        assertTrue("${final.pcm.size}", final.pcm.size <= 60 * Utterances.FRAME)
    }

    @Test fun blockingDoesNotMakeACommandOfACutTail() {
        val input = VoiceInput()
        heard(input, silence(20) + speech(600))
        input.setBlocked(true)
        assertEquals(listOf<Speech>(Speech.Reset()), heard(input, speech(30)).map { it.second })
        input.setBlocked(false)
        assertEquals(emptyList<Pair<Int, Speech>>(), heard(input, speech(100)))
        val next = heard(input, silence(40) + speech(30) + silence(40)).map { it.second }
        assertFalse((next.last() as Speech.Final).truncated)
    }

    @Test fun aShortBurstOfHumIsNotSent() {
        val events = events(silence(20) + sound(30) { .02 } + silence(40))
        assertEquals(2, events.size)
        val onset = events[0] as Speech.Onset
        assertEquals(Speech.Abort(onset.id), events[1])
    }

    @Test fun aLossIsNoSilentResetAndNothingOfItFollows() {
        val queue = SpeechQueue()
        for (id in 1L..12L) queue.add(Speech.Onset(id))
        queue.add(Speech.Final(12, ShortArray(1)))
        // Playback that begins before the main thread gets to it does not hide the loss.
        queue.add(Speech.Reset())
        queue.add(Speech.Partial(12, ShortArray(1)))
        queue.add(Speech.Final(12, ShortArray(1)))
        val left = generateSequence(queue::take).toList()
        assertEquals(listOf<Speech>(Speech.Reset(-1L), Speech.Reset()), left)
        assertNotEquals(Speech.Reset(), left.first())
        assertFalse(queue.add(Speech.Final(3, ShortArray(1))))
        assertNull(queue.take())
        assertTrue(queue.add(Speech.Onset(13)))
        assertEquals(Speech.Onset(13), queue.take())
    }

    @Test fun blockingCutsOffAndResetsOnceAndRecognitionResumes() {
        val input = VoiceInput()
        val onset = heard(input, silence(20) + speech(30)).first().second
        input.setBlocked(true)
        assertEquals(listOf(Speech.Abort(onset.id), Speech.Reset()),
            heard(input, speech(30) + silence(40)).map { it.second })
        input.setBlocked(false)
        assertEquals(emptyList<Pair<Int, Speech>>(), heard(input, silence(40)))
        val after = heard(input, speech(30) + silence(40)).map { it.second }
        assertTrue(after.last() is Speech.Final)
        assertTrue(after.first().id > onset.id)
    }

    @Test fun blockingWithNothingSaidStillResets() {
        val input = VoiceInput()
        input.setBlocked(true)
        // Even when playback was over before the next frame came.
        input.setBlocked(false)
        assertEquals(listOf<Speech>(Speech.Reset()), heard(input, silence(10)).map { it.second })
    }

    @Test fun onlyTheLatestPartialWaitsAndNoneAfterTheEnd() {
        val queue = SpeechQueue()
        val latest = Speech.Partial(1, shortArrayOf(2))
        assertTrue(queue.add(Speech.Onset(1)))
        assertFalse(queue.add(Speech.Partial(1, shortArrayOf(1))))
        assertFalse(queue.add(latest))
        assertEquals(listOf(Speech.Onset(1), latest), generateSequence(queue::take).toList())
        queue.add(Speech.Partial(1, shortArrayOf(3)))
        val final = Speech.Final(1, shortArrayOf(4))
        queue.add(final)
        assertEquals(listOf<Speech>(final), generateSequence(queue::take).toList())
    }

    @Test fun aResetOrAStalledReaderLeavesNoPile() {
        val queue = SpeechQueue()
        queue.add(Speech.Onset(1))
        queue.add(Speech.Reset())
        assertEquals(listOf<Speech>(Speech.Reset()), generateSequence(queue::take).toList())
        for (id in 1L..100L) {
            queue.add(Speech.Onset(id))
            queue.add(Speech.Final(id, ShortArray(1)))
        }
        val left = generateSequence(queue::take).toList()
        assertTrue("${left.size}", left.size <= 12)
        assertEquals(Speech.Reset(-1L), left.first())
        assertEquals(1, left.count { it is Speech.Reset })
    }
}

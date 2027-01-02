package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class LiveSpeechTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Recognition(val sound: Int, val preview: Boolean, val calls: VoiceCall, val trace: Replay.Trace?) {
        val words = CompletableDeferred<String>()
    }

    private class Sorting(val words: String, val context: SpeechContext, val calls: VoiceCall, val trace: Replay.Trace?) {
        val meaning = CompletableDeferred<Heard>()
    }

    private class Done(val words: String, val meaning: Heard, val context: SpeechContext)

    /** Every answer is given by the test, so the order of all that happens is the test's. */
    private class Rig(local: Boolean = false, private val replay: Replay? = null,
                      /** Calls return only when answered, however long ago they were given up. */
                      private val stubborn: Boolean = false, previewed: Boolean = false) {
        val request = Asked("find shoes")
        var context = SpeechContext(1, request, request.revision, true, Any(), local)
        val recognitions = mutableListOf<Recognition>()
        val sortings = mutableListOf<Sorting>()
        val commits = mutableListOf<Done>()
        val failures = mutableListOf<Throwable?>()
        val heldAtFailure = mutableListOf<Int>()
        /** Keeps a commit of these words suspended. */
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        var onCommit: (String) -> Unit = {}
        var onFailure: () -> Unit = {}
        /** Commits and failures in the order in which they came. */
        val log = mutableListOf<String>()
        val previewSortings = mutableListOf<Sorting>()
        var held = 0
        /** Milliseconds, moved on by the test alone. */
        var now = 0L
        val paces = mutableListOf<Pace>()
        val told = mutableListOf<String>()
        var releases = 0

        private val previewer: suspend (String, SpeechContext, VoiceCall) -> Heard = { words, context, calls ->
            answered(Sorting(words, context, calls, null).also { previewSortings += it }.meaning)
        }

        private suspend fun <T> answered(answer: Deferred<T>): T =
            if (stubborn) withContext(NonCancellable) { answer.await() } else answer.await()

        val speech = LiveSpeech(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), { context },
            {
                held++
                var released = false
                val release: () -> Unit = {
                    check(!released) { "released twice" }
                    released = true
                    held--
                    releases++
                }
                release
            },
            { sound, preview, calls, trace ->
                answered(Recognition(sound[0].toInt(), preview, calls, trace).also { recognitions += it }.words)
            },
            { words, context, calls, trace -> answered(Sorting(words, context, calls, trace).also { sortings += it }.meaning) },
            { replay?.open() },
            { words, meaning, context, _, _, pace ->
                paces += pace
                gates[words]?.await()
                currentCoroutineContext().ensureActive()
                commits += Done(words, meaning, context)
                log += words
                onCommit(words)
            },
            {
                heldAtFailure += held
                failures += it
                log += "failed"
                onFailure()
            },
            timing = { told += it },
            previewClassify = previewer.takeIf { previewed },
            clock = { now * 1_000_000 },
        )

        fun onset(id: Long) = speech.accept(Speech.Onset(id))
        fun partial(id: Long, sound: Int = id.toInt()) = speech.accept(Speech.Partial(id, shortArrayOf(sound.toShort())))
        fun end(id: Long, truncated: Boolean = false) = speech.accept(Speech.Final(id, shortArrayOf(id.toShort()), truncated))
        fun say(id: Long) {
            onset(id)
            end(id)
        }

        /** Answers the newest recognition and the sorting that follows. */
        fun understood(words: String, meaning: Heard) {
            recognitions.last().words.complete(words)
            sortings.last().meaning.complete(meaning)
        }

        val taken get() = commits.map { it.words to it.meaning }
    }

    @Test fun finalStartsWhilePreviewIsStillOut() {
        val rig = Rig()
        rig.onset(1)
        assertEquals(1, rig.held)
        rig.partial(1)
        rig.end(1)
        val (preview, last) = rig.recognitions
        assertTrue(preview.preview)
        assertFalse(last.preview)
        assertTrue(preview.calls.cancelled)
        assertFalse(last.calls.cancelled)
        assertFalse(preview.words.isCompleted)
        rig.understood("black ones", Heard.MORE)
        assertEquals(listOf("black ones" to Heard.MORE), rig.taken)
        assertEquals(0, rig.held)
        // The late preview changes nothing.
        preview.words.complete("stop")
        assertEquals(1, rig.commits.size)
        assertEquals(1, rig.sortings.size)
    }

    @Test fun blockedPreviewCallDoesNotDelayFinal() {
        val executor = Executors.newSingleThreadExecutor()
        val serial = executor.asCoroutineDispatcher()
        val previewing = CountDownLatch(1)
        val recognizing = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val entered = AtomicLong()
        var sent = 0L
        val speech = LiveSpeech(
            CoroutineScope(SupervisorJob() + serial), { SpeechContext(1, null, null, true, null) }, { {} },
            { _, preview, _, _ ->
                if (!preview) entered.set(System.nanoTime())
                withContext(Dispatchers.IO) {
                    if (preview) {
                        previewing.countDown()
                        answer.await(10, TimeUnit.SECONDS)
                        returned.countDown()
                    } else recognizing.countDown()
                    ""
                }
            },
            { _, _, _, _ -> Heard.NONE }, { null }, { _, _, _, _, _, _ -> }, {},
        )
        try {
            runBlocking(serial) {
                speech.accept(Speech.Onset(1))
                speech.accept(Speech.Partial(1, ShortArray(1)))
            }
            assertTrue(previewing.await(5, TimeUnit.SECONDS))
            runBlocking(serial) {
                sent = System.nanoTime()
                speech.accept(Speech.Final(1, ShortArray(1)))
            }
            assertTrue(recognizing.await(5, TimeUnit.SECONDS))
            assertEquals(1L, returned.count)
            // Reported, not asserted: a loaded build machine says nothing about the phone.
            println("final dispatched in ${(entered.get() - sent) / 1_000_000.0} ms with the preview blocked (plan: < 150 ms)")
        } finally {
            answer.countDown()
            executor.shutdown()
        }
    }

    @Test fun onePreviewIsOutAndOnlyTheNewestWaits() {
        val rig = Rig()
        rig.onset(1)
        for (sound in 1..3) rig.partial(1, sound)
        assertEquals(1, rig.recognitions.size)
        rig.recognitions[0].words.completeExceptionally(IOException("synthetic"))
        assertEquals(listOf(1, 3), rig.recognitions.map { it.sound })
        assertTrue(rig.failures.isEmpty())
        assertEquals(1, rig.held)
        // A discarded utterance's call keeps its place until it returns.
        rig.speech.accept(Speech.Abort(1))
        assertEquals(0, rig.held)
        rig.onset(2)
        rig.partial(2)
        assertEquals(2, rig.recognitions.size)
        rig.recognitions[1].words.complete("noise")
        assertEquals(listOf(1, 3, 2), rig.recognitions.map { it.sound })
        assertTrue(rig.commits.isEmpty())
    }

    @Test fun nothingIsPreviewedWithoutWork() {
        val rig = Rig(local = true)
        rig.context = rig.context.copy(working = false)
        rig.onset(1)
        rig.partial(1)
        assertTrue(rig.recognitions.isEmpty())
        assertEquals(1, rig.held)
    }

    /** A preview of "stop" on an own model, with its sorting answered. */
    private fun guessed(rig: Rig) {
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("stop")
        rig.sortings.last().meaning.complete(Heard.STOP)
        assertTrue(rig.commits.isEmpty())
    }

    @Test fun readyGuessForTheSameWordsAndWorkIsUsed() {
        val rig = Rig(local = true)
        guessed(rig)
        rig.end(1)
        rig.recognitions.last().words.complete("stop")
        assertEquals(1, rig.sortings.size)
        assertEquals(listOf("stop" to Heard.STOP), rig.taken)
    }

    @Test fun otherFinalWordsAreSortedAgain() {
        val rig = Rig(local = true)
        guessed(rig)
        rig.end(1)
        rig.understood("stop the music", Heard.NEW)
        assertEquals(2, rig.sortings.size)
        assertEquals(listOf("stop the music" to Heard.NEW), rig.taken)
    }

    @Test fun changedRequestIsSortedAgain() {
        val rig = Rig(local = true)
        guessed(rig)
        rig.request.change("black ones", "find black shoes")
        rig.context = rig.context.copy(revision = rig.request.revision)
        rig.end(1)
        rig.understood("stop", Heard.STOP)
        assertEquals(2, rig.sortings.size)
        assertSame(rig.request.revision, rig.commits.single().context.revision)
    }

    @Test fun unreadyGuessIsNotWaitedFor() {
        val rig = Rig(local = true)
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("stop")
        rig.end(1)
        assertTrue(rig.sortings.single().calls.cancelled)
        rig.understood("stop", Heard.STOP)
        assertEquals(2, rig.sortings.size)
        assertEquals(listOf("stop" to Heard.STOP), rig.taken)
    }

    @Test fun otherModelsSeeNoUnfinishedWords() {
        val rig = Rig(local = false)
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("stop")
        assertTrue(rig.sortings.isEmpty())
    }

    @Test fun newerStopWaitsForNeitherAStuckCommitNorARecognition() {
        val rig = Rig()
        rig.gates["black ones"] = CompletableDeferred()
        rig.say(1)
        rig.understood("black ones", Heard.MORE)
        rig.say(2)
        rig.say(3)
        rig.understood("enough", Heard.STOP)
        assertEquals(listOf("enough" to Heard.STOP), rig.taken)
        assertEquals(0, rig.held)
        assertEquals(3, rig.releases)
        assertTrue(rig.recognitions[0].calls.cancelled)
        assertTrue(rig.recognitions[1].calls.cancelled)
        rig.gates.getValue("black ones").complete(Unit)
        rig.recognitions[1].words.complete("late")
        assertEquals(1, rig.commits.size)
        assertEquals(1, rig.sortings.count { it.words == "enough" })
        assertTrue(rig.failures.isEmpty())
    }

    @Test fun laterCorrectionWaitsAndIsSortedAgainAgainstTheNewRequest() {
        val rig = Rig()
        val next = Asked("open the camera")
        rig.onCommit = { if (it == "open the camera") rig.context = SpeechContext(1, next, next.revision, true, Any()) }
        rig.say(1)
        rig.say(2)
        rig.understood("the front one", Heard.MORE)
        assertTrue(rig.commits.isEmpty())
        assertEquals(2, rig.held)
        rig.recognitions[0].words.complete("open the camera")
        rig.sortings.last().meaning.complete(Heard.NEW)
        assertEquals(1, rig.commits.size)
        assertEquals("the front one", rig.sortings.last().words)
        assertSame(next, rig.sortings.last().context.request)
        rig.sortings.last().meaning.complete(Heard.MORE)
        assertEquals(listOf("open the camera" to Heard.NEW, "the front one" to Heard.MORE), rig.taken)
        assertSame(next, rig.commits.last().context.request)
        assertEquals(0, rig.held)
    }

    @Test fun contextThatKeepsChangingIsGivenUp() {
        val rig = Rig()
        rig.say(1)
        rig.recognitions[0].words.complete("black ones")
        repeat(3) {
            rig.context = rig.context.copy(owner = Any())
            rig.sortings.last().meaning.complete(Heard.MORE)
        }
        assertEquals(3, rig.sortings.size)
        assertEquals(listOf<Throwable?>(null), rig.failures)
        assertTrue(rig.commits.isEmpty())
        assertEquals(0, rig.held)
    }

    @Test fun fifthWaitingSentenceGivesUpAllFiveOnce() {
        val rig = Rig()
        for (id in 1L..5L) rig.say(id)
        assertEquals(4, rig.recognitions.size)
        assertEquals(listOf<Throwable?>(null), rig.failures)
        assertEquals(listOf(5), rig.heldAtFailure)
        assertEquals(5, rig.releases)
        assertEquals(0, rig.held)
        assertTrue(rig.recognitions.all { it.calls.cancelled })
        rig.recognitions.forEach { it.words.complete("stop") }
        assertTrue(rig.sortings.isEmpty())
        assertTrue(rig.commits.isEmpty())
        // The next sentence is heard as usual.
        rig.say(6)
        rig.understood("open the camera", Heard.NEW)
        assertEquals(listOf("open the camera" to Heard.NEW), rig.taken)
    }

    @Test fun cutOffSentenceAsksOnceToSayItAgain() {
        val rig = Rig()
        rig.onset(1)
        rig.end(1, truncated = true)
        assertTrue(rig.recognitions.isEmpty())
        assertEquals(listOf<Throwable?>(null), rig.failures)
        assertEquals(listOf(1), rig.heldAtFailure)
        assertEquals(0, rig.held)
    }

    private fun cutOff(rig: Rig, id: Long) {
        rig.onset(id)
        rig.end(id, truncated = true)
    }

    @Test fun cutOffSentenceWaitsForAStalledOlderOne() {
        val rig = Rig()
        rig.say(1)
        cutOff(rig, 2)
        assertTrue(rig.failures.isEmpty())
        assertEquals(1, rig.recognitions.size)
        assertFalse(rig.recognitions[0].calls.cancelled)
        assertEquals(2, rig.held)
        rig.understood("black ones", Heard.MORE)
        assertEquals(listOf("black ones", "failed"), rig.log)
        // The older one lets go only after the question has been put.
        assertEquals(listOf(2), rig.heldAtFailure)
        assertEquals(0, rig.held)
        assertEquals(2, rig.releases)
    }

    @Test fun severalCutOffSentencesAreAskedForOnce() {
        val rig = Rig()
        rig.say(1)
        cutOff(rig, 2)
        cutOff(rig, 3)
        assertEquals(1, rig.releases)
        rig.understood("black ones", Heard.MORE)
        assertEquals(listOf("black ones", "failed"), rig.log)
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun laterStopOrNewTakesThePlaceOfTheQuestion() {
        for (meaning in listOf(Heard.STOP, Heard.NEW)) {
            val rig = Rig()
            rig.say(1)
            cutOff(rig, 2)
            rig.say(3)
            rig.understood("enough", meaning)
            assertEquals(listOf("enough" to meaning), rig.taken)
            rig.recognitions[0].words.complete("late")
            assertTrue(rig.failures.isEmpty())
            assertEquals(3, rig.releases)
            assertEquals(0, rig.held)
        }
    }

    @Test fun cutOffSentencesTakeNoPlaceAmongThoseWaiting() {
        val rig = Rig()
        for (id in 1L..4L) rig.say(id)
        cutOff(rig, 5)
        assertTrue(rig.failures.isEmpty())
        assertTrue(rig.recognitions.none { it.calls.cancelled })
        rig.say(6)
        assertEquals(listOf<Throwable?>(null), rig.failures)
        assertEquals(6, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun stopOrNewIsSortedAgainWhenTheRequestChangesMeanwhile() {
        for (meaning in listOf(Heard.STOP, Heard.NEW)) {
            val rig = Rig()
            rig.say(1)
            rig.recognitions[0].words.complete("enough")
            rig.request.change("black ones", "find black shoes")
            rig.context = rig.context.copy(revision = rig.request.revision)
            rig.sortings[0].meaning.complete(meaning)
            assertTrue(rig.commits.isEmpty())
            assertEquals(2, rig.sortings.size)
            assertSame(rig.request.revision, rig.sortings[1].context.revision)
            rig.sortings[1].meaning.complete(meaning)
            assertSame(rig.request.revision, rig.commits.single().context.revision)
        }
    }

    @Test fun stopSortedForAnEndedSessionIsDropped() {
        val rig = Rig()
        rig.say(1)
        rig.recognitions[0].words.complete("enough")
        rig.context = rig.context.copy(session = 2)
        rig.sortings[0].meaning.complete(Heard.STOP)
        assertTrue(rig.commits.isEmpty())
        assertEquals(0, rig.held)
    }

    /** Nothing is asked for yet. "open the camera" starts a request once it is carried out. */
    private fun idle() = Rig().also { rig ->
        val next = Asked("open the camera")
        rig.context = SpeechContext(1, null, null, false, null)
        rig.onCommit = { if (it == "open the camera") rig.context = SpeechContext(1, next, next.revision, true, Any()) }
    }

    @Test fun quickCorrectionDoesNotReplaceAFirstRequestStillBeingHeard() {
        val rig = idle()
        rig.say(1)
        rig.say(2)
        rig.understood("the front one", Heard.NEW)
        assertTrue(rig.commits.isEmpty())
        assertFalse(rig.recognitions[0].calls.cancelled)
        rig.recognitions[0].words.complete("open the camera")
        rig.sortings.last().meaning.complete(Heard.NEW)
        assertEquals("the front one", rig.sortings.last().words)
        assertEquals("open the camera", rig.sortings.last().context.request?.words)
        rig.sortings.last().meaning.complete(Heard.MORE)
        assertEquals(listOf("open the camera" to Heard.NEW, "the front one" to Heard.MORE), rig.taken)
        assertEquals(0, rig.held)
    }

    @Test fun newOneWaitingForAnOlderSentenceStillTakesThePlaceOfTheQuestion() {
        val rig = idle()
        rig.say(1)
        cutOff(rig, 2)
        rig.say(3)
        rig.understood("open the map", Heard.NEW)
        assertTrue(rig.commits.isEmpty())
        rig.recognitions[0].words.complete("noise")
        rig.sortings.last().meaning.complete(Heard.NONE)
        assertEquals(listOf("noise" to Heard.NONE, "open the map" to Heard.NEW), rig.taken)
        assertTrue(rig.failures.isEmpty())
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun questionComesFirstWhenTheWaitingOneTurnsOutToBeACorrection() {
        val rig = idle()
        rig.say(1)
        cutOff(rig, 2)
        rig.say(3)
        rig.understood("the front one", Heard.NEW)
        rig.recognitions[0].words.complete("open the camera")
        rig.sortings.last().meaning.complete(Heard.NEW)
        assertTrue(rig.failures.isEmpty())
        rig.sortings.last().meaning.complete(Heard.MORE)
        assertEquals(listOf("open the camera", "failed", "the front one"), rig.log)
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun callsThatReturnAfterTheyWereGivenUpDoNothing() {
        val rig = Rig(stubborn = true)
        rig.say(1)
        rig.say(2)
        rig.understood("enough", Heard.STOP)
        assertEquals(listOf("enough" to Heard.STOP), rig.taken)
        assertEquals(0, rig.held)
        rig.recognitions[0].words.completeExceptionally(IOException("synthetic"))
        rig.say(3)
        rig.recognitions.last().words.complete("open the camera")
        rig.speech.reset()
        rig.sortings.last().meaning.complete(Heard.NEW)
        assertEquals(1, rig.commits.size)
        assertTrue(rig.failures.isEmpty())
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun overloadGivesUpEverythingAndAsksOnce() {
        val rig = Rig()
        rig.onset(1)
        rig.say(2)
        rig.say(3)
        rig.speech.accept(Speech.Reset(-1L))
        assertEquals(listOf<Throwable?>(null), rig.failures)
        assertEquals(listOf(3), rig.heldAtFailure)
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
        rig.recognitions.forEach { it.words.complete("stop") }
        rig.end(1)
        assertTrue(rig.sortings.isEmpty())
        // What was lost may never have got this far.
        rig.speech.accept(Speech.Reset(-1L))
        assertEquals(2, rig.failures.size)
        rig.say(4)
        rig.understood("open the camera", Heard.NEW)
        assertEquals(listOf("open the camera" to Heard.NEW), rig.taken)
    }

    @Test fun resetFromWithinTheQuestionReleasesEachHoldOnce() {
        val rig = Rig()
        rig.onFailure = { rig.speech.reset() }
        rig.say(1)
        cutOff(rig, 2)
        rig.onset(3)
        rig.understood("black ones", Heard.MORE)
        assertEquals(1, rig.failures.size)
        assertEquals(3, rig.releases)
        assertEquals(0, rig.held)
    }

    @Test fun guessUsesThePreviewClassifierAlone() {
        val rig = Rig(local = true, previewed = true)
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("stop")
        assertTrue(rig.sortings.isEmpty())
        rig.previewSortings.single().meaning.complete(Heard.STOP)
        rig.end(1)
        rig.recognitions.last().words.complete("stop")
        assertTrue(rig.sortings.isEmpty())
        assertEquals(listOf("stop" to Heard.STOP), rig.taken)
    }

    @Test fun failedPreviewClassifierHasNoFallbackAndHoldsNothingUp() {
        val rig = Rig(local = true, previewed = true)
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("stop")
        rig.previewSortings.single().meaning.completeExceptionally(IOException("synthetic"))
        assertTrue(rig.sortings.isEmpty())
        assertTrue(rig.failures.isEmpty())
        rig.end(1)
        rig.understood("stop", Heard.STOP)
        assertEquals(1, rig.sortings.size)
        assertEquals(listOf("stop" to Heard.STOP), rig.taken)
    }

    @Test fun waitingGuessIsNotAskedOnceTheModelIsNotHisOwn() {
        val rig = Rig(local = true, previewed = true)
        rig.onset(1)
        rig.partial(1)
        rig.recognitions.last().words.complete("open")
        rig.partial(1)
        rig.recognitions.last().words.complete("open the camera")
        rig.context = rig.context.copy(local = false)
        rig.previewSortings.single().meaning.complete(Heard.NEW)
        assertEquals(1, rig.previewSortings.size)
        assertTrue(rig.sortings.isEmpty())
    }

    @Test fun resetDropsEverythingAndReleasesEachHoldOnce() {
        val rig = Rig()
        rig.gates["black ones"] = CompletableDeferred()
        rig.say(1)
        rig.understood("black ones", Heard.MORE)
        rig.say(2)
        rig.onset(3)
        rig.partial(3)
        rig.speech.accept(Speech.Reset())
        rig.speech.reset()
        assertEquals(0, rig.held)
        assertEquals(3, rig.releases)
        assertTrue(rig.recognitions.all { it.calls.cancelled })
        rig.end(3)
        rig.gates.getValue("black ones").complete(Unit)
        rig.recognitions.forEach { it.words.complete("late") }
        assertTrue(rig.commits.isEmpty())
        assertTrue(rig.failures.isEmpty())
        assertEquals(1, rig.sortings.size)
    }

    @Test fun failureCountsAfterWhatWasSaidBefore() {
        val rig = Rig()
        val failure = IOException("synthetic")
        rig.say(1)
        rig.say(2)
        rig.recognitions[1].words.completeExceptionally(failure)
        assertTrue(rig.failures.isEmpty())
        assertEquals(2, rig.held)
        rig.recognitions[0].words.complete("black ones")
        rig.sortings.last().meaning.complete(Heard.MORE)
        assertEquals(1, rig.commits.size)
        assertEquals(1, rig.failures.size)
        assertEquals("synthetic", rig.failures.single()?.message)
        assertEquals(0, rig.held)
    }

    @Test fun anotherSessionsWordsAreDropped() {
        val rig = Rig()
        rig.say(1)
        rig.context = rig.context.copy(session = 2)
        rig.recognitions[0].words.complete("open the camera")
        assertTrue(rig.sortings.isEmpty())
        assertTrue(rig.commits.isEmpty())
        assertEquals(0, rig.held)
    }

    @Test fun recordingStartsAtOnsetTakesNoGuessAndIsClosedOnEveryPath() {
        var opened = 0
        var closed = 0
        val checks: Checks = { opened++; { done -> closed++; done() } }
        val replay = Replay(tmp.newFolder(), "1.0", checks, Record(tmp.newFolder()), background = { Executor { it.run() } })
        replay.on = true
        val rig = Rig(local = true, replay = replay)
        rig.onset(1)
        assertEquals(1, opened)
        rig.partial(1)
        rig.recognitions[0].words.complete("stop")
        assertNull(rig.recognitions[0].trace)
        assertTrue(rig.sortings.isEmpty())
        rig.speech.accept(Speech.Abort(1))
        assertEquals(1, closed)
        rig.say(2)
        assertNotNull(rig.recognitions.last().trace)
        rig.understood("black ones", Heard.MORE)
        assertSame(rig.recognitions.last().trace, rig.sortings.last().trace)
        assertEquals(2, closed)
        rig.say(3)
        rig.say(4)
        rig.understood("enough", Heard.STOP)
        assertEquals(4, closed)
        rig.say(5)
        rig.onset(6)
        rig.speech.reset()
        rig.onset(7)
        rig.end(7, truncated = true)
        assertEquals(7, opened)
        assertEquals(7, closed)
    }

    @Test fun theTimeIsCountedFromTheLastSoundOfTheSentence() {
        val rig = Rig()
        rig.now = 10_000
        rig.say(1)
        rig.now += 300
        rig.recognitions.last().words.complete("white ones")
        rig.now += 200
        rig.sortings.last().meaning.complete(Heard.MORE)
        rig.now += 50
        rig.paces.single().over("done")
        // The silence that ended it is 13 frames of 40 ms.
        assertEquals("pace speech unrouted: ended 520, recognized 820, sorted 1020, done 1070 ms", rig.told.last())
    }

    @Test fun waitingForAnEarlierSentenceCountsAsSorting() {
        val rig = Rig()
        rig.say(1)
        rig.say(2)
        rig.now += 100
        rig.understood("black ones", Heard.MORE)
        assertTrue(rig.paces.isEmpty())
        rig.now += 900
        rig.recognitions.first().words.complete("white ones")
        rig.sortings.last().meaning.complete(Heard.MORE)
        rig.paces.last().over("done")
        assertEquals(2, rig.paces.size)
        assertEquals("pace speech unrouted: ended 520, recognized 620, sorted 1520, done 1520 ms", rig.told.last())
    }
}

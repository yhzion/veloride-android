package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.VoiceCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private const val DEADLINE = 5_000L
private const val LOUD = 3000
/** What is left of the voice between two syllables. */
private const val FAINT = 150

/** Sentences that overlap: the real VoiceInput and LiveSpeech, with recognition and intent answered when the test says. */
class SpeechOverlapTest {
    @get:Rule val tmp = TemporaryFolder()
    private val thread = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
    private val main = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    @After fun close() {
        scope.cancel()
        thread.shutdownNow()
    }

    private fun <T> onMain(block: () -> T): T = runBlocking { withTimeout(DEADLINE) { withContext(main) { block() } } }

    /** Lets whatever an answer has set going on the main thread run. */
    private fun drain() = repeat(20) { onMain {} }

    private fun <T> Channel<T>.next(): T = runBlocking { withTimeout(DEADLINE) { receive() } }

    private class Recognition(val id: Int, val size: Int, val calls: VoiceCall, val trace: Replay.Trace?) {
        val answer = CompletableDeferred<String>()
    }

    /** With [recording], each utterance gets a real trace, which also rules out asking about unfinished words. */
    private inner class Session(local: Boolean = false, recording: Boolean = false) {
        private val replay = if (!recording) null else tmp.newFolder().let { root ->
            Replay(File(root, "replay"), "test", { _ -> { done -> done() } }, Record(root),
                background = { Executor { it.run() } }).apply { on = true }
        }
        private val request = Asked("목록 정리해 줘")
        private val context = SpeechContext(1, request, request.revision, true, Any(), local)
        val previews = Channel<Recognition>(Channel.UNLIMITED)
        val finals = Channel<Recognition>(Channel.UNLIMITED)
        val commits = Channel<Pair<String, Heard>>(Channel.UNLIMITED)
        // Only the main thread touches what follows.
        val meanings = mutableMapOf<String, Heard>()
        val changing = mutableMapOf<String, CompletableDeferred<Unit>>()
        val changeStarted = Channel<String>(Channel.UNLIMITED)
        private val classified = mutableListOf<String>()
        private val committed = mutableListOf<Pair<String, Heard>>()
        private val releases = mutableListOf<Int>()
        private val failures = mutableListOf<Throwable?>()
        private var traces = 0
        private val input = VoiceInput()
        private val events = mutableListOf<Speech>()

        val live = LiveSpeech(
            scope = scope,
            state = { context },
            hold = {
                val n = releases.size
                releases += 0
                ({ releases[n]++ })
            },
            recognize = { samples, preview, calls, trace ->
                // Stands in for the upload: a request under a trace is what a recording holds.
                trace?.call("http://server.example/transcribe", wav(samples), 200, 1, ByteArray(0))
                val recognition = Recognition(samples.last().toInt(), samples.size, calls, trace)
                (if (preview) previews else finals).trySend(recognition)
                // A reply may arrive although nobody wants it any more.
                withContext(NonCancellable) { recognition.answer.await() }
            },
            classify = { text, _, _, _ -> classified += text; meanings[text] ?: Heard.NONE },
            beginTrace = { traces++; replay?.open() },
            commit = { text, meaning, _, _, _, _ ->
                changing[text]?.let { gate ->
                    changeStarted.trySend(text)
                    withContext(NonCancellable) { gate.await() }
                }
                currentCoroutineContext().ensureActive()
                committed += text to meaning
                commits.trySend(text to meaning)
            },
            failed = { failures += it })

        fun send(event: Speech) = onMain { live.accept(event) }

        /** A whole sentence whose samples all carry its number. */
        fun say(id: Int): Recognition {
            send(Speech.Onset(id.toLong()))
            send(Speech.Final(id.toLong(), ShortArray(Utterances.FRAME) { id.toShort() }))
            return finals.next()
        }

        /** Each frame is its own turn of the main thread, as the microphone service posts them. */
        private fun hear(level: Int) = onMain {
            input.feed(ShortArray(Utterances.FRAME) { level.toShort() }) { events += it; live.accept(it) }
        }

        /** A steady sound, or silence. */
        fun feed(frames: Int, level: Int) = repeat(frames) { hear(level) }

        /** Syllables: 120 ms of voice, 80 ms almost without. */
        fun talk(frames: Int) = repeat(frames) { hear(if (it % 5 < 3) LOUD else FAINT) }

        fun events() = onMain { events.toList() }
        fun classified() = onMain { classified.toList() }
        /** What would change anything: passing over a sentence does not. */
        fun acted() = onMain { committed.filter { it.second != Heard.NONE } }
        fun releases() = onMain { releases.toList() }
        fun failures() = onMain { failures.toList() }
        fun traces() = onMain { traces }
        /** How many calls each recording holds. */
        fun recorded() = onMain { replay!!.list().map { JSONObject(it.second).getJSONArray("calls").length() } }
        fun stored() = onMain { replay!!.size() }
    }

    /** The sound of the room, then 800 ms of speech that has not ended. */
    private fun Session.speak() {
        feed(5, 0)
        talk(20)
    }

    @Test fun aHungPreviewNeitherDelaysNorDecidesTheFinishedSentence() {
        val session = Session(recording = true)
        onMain { session.meanings["멈춰"] = Heard.STOP; session.meanings["음악 멈춰 줘"] = Heard.NEW }
        session.speak()
        val preview = session.previews.next()
        assertEquals(listOf(0), session.releases())
        // The privacy checks began with the sound, but the unfinished words are under no trace.
        assertEquals(1, session.traces())
        assertNull(preview.trace)
        // More speech while the first preview hangs does not pile up requests.
        session.talk(50)
        drain()
        assertNull(session.previews.tryReceive().getOrNull())
        session.feed(14, 0)
        val whole = session.finals.next()
        assertTrue(preview.calls.cancelled)
        assertFalse(whole.calls.cancelled)
        assertNotNull(whole.trace)
        assertTrue(whole.size > preview.size)
        whole.answer.complete("음악 멈춰 줘")
        assertEquals("음악 멈춰 줘" to Heard.NEW, session.commits.next())
        preview.answer.complete("멈춰")
        drain()
        assertEquals(listOf("음악 멈춰 줘" to Heard.NEW), session.acted())
        assertEquals(listOf("음악 멈춰 줘"), session.classified())
        assertEquals(listOf(1), session.releases())
        assertNull(session.previews.tryReceive().getOrNull())
        assertEquals(1, session.traces())
        // One recording, with the call for the whole sentence alone.
        assertEquals(listOf(1), session.recorded())
    }

    @Test fun aProvisionalStopIsReplacedByWhatTheWholeSentenceSays() {
        for (local in listOf(false, true)) {
            val session = Session(local)
            onMain { session.meanings["멈춰"] = Heard.STOP; session.meanings["음악 멈춰 줘"] = Heard.NEW }
            session.speak()
            val first = session.previews.next()
            // A pause too short to end the sentence. Its preview waits for the one that is out.
            session.feed(8, 0)
            drain()
            assertNull(session.previews.tryReceive().getOrNull())
            first.answer.complete("멈춰")
            val paused = session.previews.next()
            assertTrue(paused.size > first.size)
            paused.answer.complete("멈춰")
            drain()
            assertNull(session.commits.tryReceive().getOrNull())
            assertNull(session.finals.tryReceive().getOrNull())
            assertEquals(listOf(0), session.releases())
            // Only a model on this phone may be asked about unfinished words, and once about the same ones.
            val guessed = if (local) listOf("멈춰") else emptyList()
            assertEquals(guessed, session.classified())
            // He goes on, and it turns out to be something else.
            session.talk(20)
            val continued = session.previews.next()
            assertTrue(continued.size > paused.size)
            assertNull(session.commits.tryReceive().getOrNull())
            session.feed(14, 0)
            val whole = session.finals.next()
            assertTrue(continued.calls.cancelled)
            assertTrue(whole.size > continued.size)
            whole.answer.complete("음악 멈춰 줘")
            assertEquals("음악 멈춰 줘" to Heard.NEW, session.commits.next())
            continued.answer.complete("멈춰")
            drain()
            assertEquals(listOf("음악 멈춰 줘" to Heard.NEW), session.acted())
            assertEquals(guessed + "음악 멈춰 줘", session.classified())
            assertNull(session.previews.tryReceive().getOrNull())
            val events = session.events()
            assertEquals(1, events.count { it is Speech.Onset })
            assertEquals(1, events.count { it is Speech.Final })
            assertEquals(1, session.traces())
            assertEquals(listOf(1), session.releases())
        }
    }

    @Test fun aSteadyHumThatWasTakenForSpeechIsNeverUploadedAndChangesNothing() {
        val session = Session(recording = true)
        session.feed(5, 0)
        session.feed(250, LOUD)
        drain()
        val events = session.events()
        assertEquals(1, events.count { it is Speech.Onset })
        assertEquals(1, events.count { it is Speech.Abort })
        assertEquals(0, events.count { it is Speech.Partial })
        assertEquals(0, events.count { it is Speech.Final })
        assertNull(session.previews.tryReceive().getOrNull())
        assertNull(session.finals.tryReceive().getOrNull())
        assertNull(session.commits.tryReceive().getOrNull())
        assertEquals(emptyList<String>(), session.classified())
        assertEquals(listOf(1), session.releases())
        assertEquals(emptyList<Throwable?>(), session.failures())
        // The checks began at the onset; nothing of the rejected sound was kept.
        assertEquals(1, session.traces())
        assertEquals(emptyList<Int>(), session.recorded())
        assertEquals(0L, session.stored())
    }

    @Test fun aLaterStopOrNewRequestOvertakesASentenceStillBeingRecognized() {
        for (meaning in listOf(Heard.STOP, Heard.NEW)) {
            val session = Session()
            onMain { session.meanings["조건 추가"] = Heard.MORE; session.meanings["나중 말"] = meaning }
            val older = session.say(1)
            session.say(2).answer.complete("나중 말")
            assertEquals("나중 말" to meaning, session.commits.next())
            older.answer.complete("조건 추가")
            drain()
            assertEquals(listOf("나중 말" to meaning), session.acted())
            assertEquals(listOf(1, 1), session.releases())
        }
    }

    @Test fun additionsKeepSpokenOrderAndAPassingRemarkSupersedesNothing() {
        for (later in listOf(Heard.MORE, Heard.NONE)) {
            val session = Session()
            onMain { session.meanings["첫째"] = Heard.MORE; session.meanings["둘째"] = later }
            val first = session.say(1)
            session.say(2).answer.complete("둘째")
            drain()
            assertEquals(emptyList<Pair<String, Heard>>(), session.acted())
            first.answer.complete("첫째")
            assertEquals("첫째" to Heard.MORE, session.commits.next())
            drain()
            val expected = listOf("첫째" to Heard.MORE) + if (later == Heard.MORE) listOf("둘째" to Heard.MORE) else emptyList()
            assertEquals(expected, session.acted())
            assertEquals(listOf(1, 1), session.releases())
        }
    }

    @Test fun aStopDoesNotWaitForAnEarlierChangeThatIsStillBeingWorkedOut() {
        val session = Session()
        val gate = CompletableDeferred<Unit>()
        onMain {
            session.meanings["조건 추가"] = Heard.MORE
            session.meanings["그만"] = Heard.STOP
            session.changing["조건 추가"] = gate
        }
        session.say(1).answer.complete("조건 추가")
        session.changeStarted.next()
        session.say(2).answer.complete("그만")
        assertEquals("그만" to Heard.STOP, session.commits.next())
        gate.complete(Unit)
        drain()
        assertEquals(listOf("그만" to Heard.STOP), session.acted())
        assertEquals(listOf(1, 1), session.releases())
    }

    @Test fun resetAbortAndFailureReleaseEachHoldOnceAndLaterSpeechStillWorks() {
        val session = Session()
        onMain { session.meanings["늦은 말"] = Heard.NEW; session.meanings["다시 해 줘"] = Heard.NEW }
        val muted = session.say(1)
        session.send(Speech.Reset())
        assertTrue(muted.calls.cancelled)
        assertEquals(listOf(1), session.releases())
        muted.answer.complete("늦은 말")
        drain()
        session.send(Speech.Onset(2))
        session.send(Speech.Abort(2))
        assertEquals(listOf(1, 1), session.releases())
        session.say(3).answer.completeExceptionally(ServerFailure("offline"))
        drain()
        assertEquals(1, session.failures().size)
        session.say(4).answer.complete("다시 해 줘")
        assertEquals("다시 해 줘" to Heard.NEW, session.commits.next())
        drain()
        assertEquals(listOf("다시 해 줘" to Heard.NEW), session.acted())
        assertEquals(listOf("다시 해 줘"), session.classified())
        assertEquals(listOf(1, 1, 1, 1), session.releases())
    }

    @Test fun aFifthSentenceWaitingRejectsAllOfThemOnceWithoutActing() {
        val session = Session()
        onMain { session.meanings["밀린 말"] = Heard.NEW }
        for (id in 1..5) {
            session.send(Speech.Onset(id.toLong()))
            session.send(Speech.Final(id.toLong(), ShortArray(Utterances.FRAME) { id.toShort() }))
        }
        drain()
        assertEquals(List(5) { 1 }, session.releases())
        assertEquals(1, session.failures().size)
        while (true) (session.finals.tryReceive().getOrNull() ?: break).let {
            assertTrue("sentence ${it.id}", it.calls.cancelled)
            it.answer.complete("밀린 말")
        }
        drain()
        assertEquals(emptyList<Pair<String, Heard>>(), session.acted())
        assertEquals(List(5) { 1 }, session.releases())
        assertEquals(1, session.failures().size)
    }
}

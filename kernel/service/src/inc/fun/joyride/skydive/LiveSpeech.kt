package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall
import kotlinx.coroutines.*

/**
 * What a sentence is understood against. [owner] is the job at work. [local] tells that the model in use is the
 * owner's own, so that words he has not finished may be shown to it.
 */
internal data class SpeechContext(val session: Int, val request: Asked?, val revision: Asked.Revision?, val working: Boolean,
    val owner: Any?, val local: Boolean = false)

/** Sentences that may wait to be understood. With one more, all of them are given up. */
private const val MOST_WAITING = 4
/** How often a sentence is understood again because what it may be about has changed meanwhile. */
private const val MOST_AGAIN = 2
/** The id of a [Speech.Reset] for sound that came faster than it could be taken. Any other reset is silent. */
private const val OVERLOAD = -1L

private fun Heard.cancels() = this == Heard.STOP || this == Heard.NEW

/** A request is being carried out, and what is said may still be about it. */
private val SpeechContext.live get() = working && request?.ended == false

private fun SpeechContext.same(other: SpeechContext) = session == other.session && request === other.request &&
    revision === other.revision && working == other.working && owner === other.owner

/**
 * Understands what is said while it is said, and hands on what was meant once it has ended. From its onset until it
 * is disposed of, every utterance keeps one [hold] and, while recording is on, one trace. Unfinished words are never
 * handed on, traced or logged. All of it is used on the one thread of [scope]; the callbacks do their IO elsewhere.
 */
internal class LiveSpeech(
    private val scope: CoroutineScope,
    private val state: () -> SpeechContext,
    private val hold: () -> (() -> Unit),
    private val recognize: suspend (ShortArray, Boolean, VoiceCall, Replay.Trace?) -> String,
    private val classify: suspend (String, SpeechContext, VoiceCall, Replay.Trace?) -> Heard,
    private val beginTrace: () -> Replay.Trace?,
    private val commit: suspend (String, Heard, SpeechContext, VoiceCall, Replay.Trace?, Pace) -> Unit,
    /** With null, the work is to be stopped and he is to say it again. */
    private val failed: (Throwable?) -> Unit,
    private val timing: (String) -> Unit = {},
    /** Sorts unfinished words in place of [classify]. When it fails there is no guess, and [classify] is not tried. */
    private val previewClassify: (suspend (String, SpeechContext, VoiceCall) -> Heard)? = null,
    private val clock: () -> Long = System::nanoTime,
) {
    private class Guess(val words: String, val context: SpeechContext, val meaning: Heard)

    private class Utterance(val id: Long, val session: Int, private var release: (() -> Unit)?, val trace: Replay.Trace?) {
        val began = System.nanoTime()
        val calls = VoiceCall()
        var job: Job? = null
        /** Complete once it holds nothing up any more. */
        val over = Job()
        /** The unfinished words that were last asked about, and what came of that. */
        var asked: Pair<String, SpeechContext>? = null
        var guess: Guess? = null
        /** It was cut off: nothing of it is understood, and in its turn he is asked to say it again. */
        var cutOff = false
        /** It cancels or replaces, with no request alive: it lets the sentences before it be understood first. */
        var overtaking = false

        fun letGo() {
            release?.also { release = null }?.invoke()
            over.complete()
        }
    }

    /** One call at a time, and the newest that waits for it. A call frees its place when it returns, not when it is cancelled. */
    private inner class Latest {
        private var running: Pair<Utterance, VoiceCall>? = null
        private var next: Pair<Utterance, suspend (VoiceCall) -> Unit>? = null

        fun offer(utterance: Utterance, work: suspend (VoiceCall) -> Unit) {
            next = utterance to work
            if (running == null) start()
        }

        fun cancel(utterance: Utterance) {
            if (next?.first === utterance) next = null
            running?.takeIf { it.first === utterance }?.second?.cancel()
        }

        private fun start() {
            val (utterance, work) = next ?: return
            next = null
            val calls = VoiceCall()
            running = utterance to calls
            scope.launch {
                try {
                    work(calls)
                } catch (_: Exception) {
                    // A guess that failed is no guess. It touches nothing that is being done.
                } finally {
                    running = null
                    start()
                }
            }
        }
    }

    /** Still being said. */
    private val speaking = LinkedHashMap<Long, Utterance>()
    /** Said to the end and not yet disposed of, in the order in which they were said. */
    private val waiting = ArrayList<Utterance>()
    private val previews = Latest()
    private val guesses = Latest()

    fun accept(event: Speech) {
        when (event) {
            is Speech.Onset -> onset(event.id)
            is Speech.Partial -> speaking[event.id]?.let { preview(it, event.pcm) }
            is Speech.Final -> speaking.remove(event.id)?.let { ended(it, event.pcm, event.truncated) }
            is Speech.Abort -> speaking.remove(event.id)?.let {
                quiet(it)
                abandon(it)
            }
            is Speech.Reset -> if (event.id == OVERLOAD) overload() else reset()
        }
    }

    /** Muted, kept out by the phone's own sound, or over: nothing heard so far has any further effect. */
    fun reset() {
        val all = waiting + speaking.values
        waiting.clear()
        speaking.clear()
        all.forEach(::quiet)
        // The newest first, so that none wakes up because an older one went.
        all.asReversed().forEach(::abandon)
    }

    private fun onset(id: Long) {
        if (id in speaking || waiting.any { it.id == id }) return
        // Held before anything else. The trace starts its privacy checks now, while the sound is being taken.
        val release = hold()
        speaking[id] = Utterance(id, state().session, release, beginTrace())
    }

    private fun attends(utterance: Utterance, context: SpeechContext) = context.working && context.session == utterance.session

    private fun preview(utterance: Utterance, sound: ShortArray) {
        if (!attends(utterance, state())) return
        previews.offer(utterance) { calls ->
            if (!attends(utterance, state())) return@offer
            val began = System.nanoTime()
            val words = recognize(sound, true, calls, null)
            if (calls.cancelled || speaking[utterance.id] !== utterance) return@offer
            timing("speech ${utterance.id} preview ${since(began)} ms")
            guess(utterance, words)
        }
    }

    private fun guess(utterance: Utterance, words: String) {
        val context = state()
        // Only a model of the owner's own sees unfinished words, and nothing is asked that a recording would have to hold.
        if (words.isBlank() || utterance.trace != null || !context.local || !attends(utterance, context) || context.request?.ended == true) return
        utterance.asked?.let { (before, then) -> if (before == words && then.same(context)) return }
        utterance.asked = words to context
        guesses.cancel(utterance)
        guesses.offer(utterance) { calls ->
            // It may have waited for its place: by now these words may be for no model of the owner's own.
            val now = state()
            if (speaking[utterance.id] !== utterance || !now.local || !now.same(context)) return@offer
            val meaning = previewClassify?.let { it(words, context, calls) } ?: classify(words, context, calls, null)
            if (!calls.cancelled && speaking[utterance.id] === utterance) utterance.guess = Guess(words, context, meaning)
        }
    }

    private fun quiet(utterance: Utterance) {
        previews.cancel(utterance)
        guesses.cancel(utterance)
    }

    private fun ended(utterance: Utterance, sound: ShortArray, truncated: Boolean) {
        quiet(utterance)
        timing("speech ${utterance.id} ended after ${since(utterance.began)} ms")
        // A sentence that was cut off is no instruction, and takes nothing from those said before it.
        if (truncated) return askAgain(utterance)
        // One too many gives up all of them.
        if (waiting.count { !it.cutOff } == MOST_WAITING) {
            val all = waiting + utterance
            waiting.clear()
            return giveUp(all)
        }
        waiting += utterance
        val job = scope.launch(start = CoroutineStart.LAZY) { understand(utterance, sound) }.releasing(utterance.trace)
        utterance.job = job
        job.start()
    }

    /** Puts [utterance] in line to be asked for again. One such question is enough, at the place of the latest. */
    private fun askAgain(utterance: Utterance) {
        val earlier = waiting.find { it.cutOff }
        utterance.cutOff = true
        waiting += utterance
        if (earlier != null) {
            waiting.remove(earlier)
            abandon(earlier)
        }
        settle()
    }

    /** Asks for a sentence that was cut off, once all that was said before it is disposed of. */
    private fun settle() {
        val cut = waiting.firstOrNull()?.takeIf { it.cutOff } ?: return
        // What cancels or replaces is about to go ahead, and makes the question needless.
        if (waiting.getOrNull(1)?.overtaking == true) return
        waiting.remove(cut)
        if (state().session == cut.session) failed(null)
        abandon(cut)
    }

    private fun overload() {
        val all = waiting + speaking.values
        waiting.clear()
        speaking.clear()
        giveUp(all)
    }

    /** Nothing of [all] is carried out: he is asked, once, to say it again. */
    private fun giveUp(all: List<Utterance>) {
        all.forEach {
            quiet(it)
            it.calls.cancel()
        }
        // Everything is still held, so that nothing goes on before the old work is stopped.
        failed(null)
        all.asReversed().forEach(::abandon)
    }

    private fun abandon(utterance: Utterance) {
        utterance.calls.cancel()
        // A job lets go of the trace when it has really ended.
        val job = utterance.job
        if (job == null) utterance.trace?.release() else job.cancel()
        utterance.letGo()
    }

    private suspend fun understand(utterance: Utterance, sound: ShortArray) {
        val began = System.nanoTime()
        // It was over when the silence began that ended it.
        val pace = Pace("speech", Utterances.SILENCE_MS, clock, timing)
        pace.reached(Stage.ENDED)
        try {
            val words = recognize(sound, false, utterance.calls, utterance.trace)
            ensureWanted(utterance)
            timing("speech ${utterance.id} recognized ${since(began)} ms")
            pace.reached(Stage.RECOGNIZED)
            if (words.isBlank()) return
            var context = state()
            if (context.session != utterance.session) return
            // What was guessed counts only if it is ready and was about these very words and this very work.
            val guessed = utterance.guess?.takeIf {
                it.words == words && context.local && context.working && context.request?.ended != true && it.context.same(context)
            }
            var meaning = guessed?.meaning ?: meant(utterance, words, context)
            var again = 0
            while (true) {
                ensureWanted(utterance)
                // What cancels or replaces a live request waits for nothing; the rest is taken in the order in which
                // it was said. With no request alive, what sounds new may only correct what was said just before.
                if (!meaning.cancels()) turn(utterance)
                else if (!context.live && !state().live) sentencesBefore(utterance)
                val now = state()
                if (now.session != utterance.session) return
                val unchanged = context.same(now)
                context = now
                if (unchanged) break
                if (++again > MOST_AGAIN) {
                    // A question that is already due asks for this one too.
                    if (waiting.none { it.cutOff }) failed(null)
                    return
                }
                meaning = meant(utterance, words, context)
            }
            timing("speech ${utterance.id} intent ${since(began)} ms" + if (guessed != null && again == 0) ", guessed" else "")
            pace.reached(Stage.SORTED)
            if (meaning.cancels()) supersede(utterance)
            ensureWanted(utterance)
            currentCoroutineContext().ensureActive()
            commit(words, meaning, context, utterance.calls, utterance.trace, pace)
            timing("speech ${utterance.id} acted ${since(began)} ms")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Who gave it up has seen to the rest. Else the failure counts, after all that was said before.
            if (utterance.calls.cancelled) return
            turn(utterance)
            if (state().session == utterance.session) failed(e)
        } finally {
            waiting.remove(utterance)
            settle()
            utterance.letGo()
        }
    }

    private suspend fun meant(utterance: Utterance, words: String, context: SpeechContext): Heard {
        // Sorted with the words of that request, so from here on each may hold the other's text.
        context.request?.trace?.let { utterance.trace?.link(it) }
        return classify(words, context, utterance.calls, utterance.trace)
    }

    /** A call may still return after it was given up. Nothing is done with that. */
    private fun ensureWanted(utterance: Utterance) {
        if (utterance.calls.cancelled) throw CancellationException()
    }

    /** Waits until all that was said before [utterance] is disposed of. */
    private suspend fun turn(utterance: Utterance) {
        utterance.overtaking = false
        while (true) {
            ensureWanted(utterance)
            settle()
            val first = waiting.first()
            if (first === utterance) return
            first.over.join()
        }
    }

    /** Waits for the sentences said before [utterance], but not for the question about one that was cut off. */
    private suspend fun sentencesBefore(utterance: Utterance) {
        utterance.overtaking = true
        while (true) {
            ensureWanted(utterance)
            val before = waiting.takeWhile { it !== utterance }.firstOrNull { !it.cutOff } ?: return
            before.over.join()
        }
    }

    /** What was said before [by] and still waits does nothing any more. */
    private fun supersede(by: Utterance) {
        val before = waiting.subList(0, waiting.indexOf(by))
        val older = before.toList()
        before.clear()
        older.asReversed().forEach(::abandon)
    }

    private fun since(began: Long) = (System.nanoTime() - began) / 1_000_000
}

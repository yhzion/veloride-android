package inc.`fun`.joyride.skydive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.ModelServer
import inc.`fun`.joyride.Recordings
import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.SessionLimit
import inc.`fun`.joyride.StartWidget
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.Wording
import inc.`fun`.joyride.atOnce
import inc.`fun`.joyride.inEnglish
import inc.`fun`.joyride.wording
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** A session: one request sent as text, or a conversation by voice that lasts until it is stopped. Main thread only. */
object Ride {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = MutableStateFlow(false)
    private var job: Job? = null
    val session = running.asStateFlow()
    val active get() = running.value
    @get:JvmName("getSharedScreen") @Volatile internal var screen: SharedScreen? = null
        private set
    private var sessions = 0
    /** The session that is on, and 0 when none is. What a session began is finished only while it is still this one. */
    internal var number = 0
        private set
    /** The session is a conversation by voice, muted or not: one request may follow another. */
    internal var voice = false
        private set
    /** The voice session still waits for the tailnet; the greeting has not given way to "Let's ride!" yet. */
    @Volatile internal var connecting = false
        private set
    /** The user closed the microphone, while the session goes on. */
    internal var muted = false
        private set
    /** What became of the latest request, for the program that sent it. */
    internal var outcome = "idle"
        private set
    /** Counts down the session limit. */
    private var limit: Job? = null
    /** The sentence heard last. They count in the order in which they were said, however long recognition takes for one. */
    private var latest: Job? = null
    /** What is being carried out, or was last. */
    private var asked: Asked? = null
    private var doneAt = 0L
    private var listening = Listening()
    /** When Joy last showed that a sentence was not for him. */
    private var passedAt = 0L
    private var notice: ReplyNotice? = null
    private var text: TextWork? = null

    internal fun shareText(consent: Intent, run: TextRun) = share(consent, TextWork(run))

    internal fun awaitingText(mine: Int) = mine != 0 && mine == number && text?.sharing == true

    internal fun startText(run: TextRun, goal: String): Boolean {
        val work = text ?: return false
        val ax = SkydiveWindows.instance ?: return false
        val capture = screen?.takeIf { it.isOpen() } ?: return false
        val wish = work.start(run, goal) ?: return false
        // Do not enter carryOut: no trace, public record, speech correction, translated notices or announcement.
        job = scope.launch {
            val server by lazy(LazyThreadSafetyMode.NONE) { ModelServer(ax, null) }
            val engine = TextEngine(work, ax.packageName, { screen === capture && capture.isOpen() && ax.textReadable() },
                frameReadable = ::textFrameReadable,
                send = { order, guard ->
                    synchronized(ax.hands) {
                        ensureActive()
                        guard()
                        ax.hands.ask(order)
                    }
                },
                ask = { messages, think -> ensureActive(); server.ask(messages, think) },
                progress = { turn, count ->
                    runBlocking(Dispatchers.Main.immediate) {
                        if (text === work && screen === capture && capture.isOpen()) work.progress(turn, count)
                    }
                })
            while (isActive) {
                val turn = work.next()
                val result = try {
                    connected(ax)
                    // Let the owner's approval window finish moving to the back. Never use Hands to dismiss it.
                    withTimeoutOrNull(1_500L) {
                        while (work.current(turn) && !withContext(Dispatchers.IO) { ax.textReadable() }) delay(80)
                    }
                    if (!work.current(turn)) continue
                    withContext(Dispatchers.IO) { engine.execute(wish, turn) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    TextResult.Uncertain
                }
                if (text !== work) return@launch
                if (screen !== capture || !capture.isOpen() || SkydiveWindows.instance !== ax) {
                    end()
                    return@launch
                }
                ax.hands.stop()
                // A paused or superseded answer never ends the task. Await approval and re-read the phone.
                if (work.finish(turn, result)) return@launch
            }
        }
        return true
    }

    internal fun pauseText(run: TextRun): Boolean {
        if (text?.pause(run) != true) return false
        SkydiveWindows.instance?.hands?.halt()
        return true
    }

    internal fun guideText(run: TextRun, text: String): Boolean =
        screen?.isOpen() == true && this.text?.guide(run, text) == true

    internal fun cancelText(run: TextRun) {
        if (text?.cancel(run) != true) return
        SkydiveWindows.instance?.hands?.stop()
        job?.cancel()
        job = null
        val capture = screen
        screen = null
        capture?.close()
    }

    fun start(request: String): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (!voice || connecting || screen == null || job?.isActive == true || request.isBlank()) return false
        val wish = Asked(request.trim()).also { asked = it }
        wish.trace = Recordings.of(ax).open()
        job = begin(ax, wish)
        return true
    }

    /** Carries out [wish] in a job that lets go of its trace when it is over. */
    private fun begin(ax: SkydiveWindows, wish: Asked) = scope.launch { carryOut(ax, wish) }.releasing(wish.trace)

    /** The visible caller has obtained Android's full-display consent. */
    fun listen(consent: Intent): Boolean = share(consent, null)

    private fun share(consent: Intent, work: TextWork?): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active) return false
        val app = ax.applicationContext
        val mine = ++sessions
        number = mine
        asked = null
        listening = Listening()
        passedAt = 0L
        text = work
        voice = work == null
        connecting = voice
        running.value = true
        changed(app)
        try {
            app.startForegroundService(Intent(app, ListenService::class.java)
                .setAction(if (work == null) null else ListenService.TEXT)
                .putExtra(ListenService.SESSION, mine).putExtra(ListenService.CONSENT, consent))
        } catch (_: IllegalStateException) {
            shareFailed()
            return false
        } catch (_: SecurityException) {
            shareFailed()
            return false
        }
        return true
    }

    internal fun shared(mine: Int, capture: SharedScreen) {
        val ax = SkydiveWindows.instance
        if (mine == 0 || mine != number || !voice && !awaitingText(mine) || ax == null || screen != null || !capture.isOpen()) {
            capture.close()
            return
        }
        screen = capture
        val app = ax.applicationContext
        Tailnet.resume(app)
        limit = scope.launch {
            delay(SessionLimit(app).timeoutMs)
            end(Told.PILL_TIMEOUT, timedOut = true)
        }
        text?.let {
            it.ready()
            return
        }
        scope.launch {
            val greeting = withContext(Dispatchers.IO) {
                synchronized(ax.hands) {
                    if (screen !== capture || !capture.isOpen()) return@synchronized null
                    ax.hands.ask(JSONObject().put("op", "greet"))
                }
            }
            // Stopped while the greeting was on its way: its cursor goes too, unless a newer session brought its own.
            if (mine != number) {
                if (number == 0) ax.hands.stop()
                return@launch
            }
            if (greeting == null || greeting.has("error")) {
                shareFailed()
                return@launch
            }
            try {
                connected(ax)
                if (mine != number) return@launch
                withContext(Dispatchers.IO) {
                    synchronized(ax.hands) {
                        if (screen === capture && capture.isOpen()) ax.hands.ask(JSONObject().put("op", "ready"))
                    }
                }
            } catch (e: ServerFailure) {
                // Without the tailnet nothing can be heard or done.
                if (mine == number) close({ app.wording(null) { "" }.say(e) })
                return@launch
            }
            if (mine != number) return@launch
            connecting = false
            MainActivity.update()
        }
    }

    /** The user's mute: the microphone is really closed, and what was half heard is dropped; the session goes on. */
    fun mute(value: Boolean) {
        val app = SkydiveWindows.instance?.applicationContext ?: return
        if (!voice || muted == value) return
        muted = value
        app.startService(Intent(app, ListenService::class.java)
            .setAction(if (value) ListenService.MUTE else ListenService.UNMUTE).putExtra(ListenService.SESSION, number))
        MainActivity.update()
    }

    internal fun echoUnavailable() {
        val ax = SkydiveWindows.instance ?: return
        if (voice && !connecting && job?.isActive != true) job = scope.launch {
            tell(ax, worded(ax, null, "") { say(Sentence(Told.ECHO)) })
        }
    }

    /** Something was heard. What is being done goes on, unless it was said to Joy and tells otherwise. */
    internal fun heard(sound: ShortArray) {
        val ax = SkydiveWindows.instance ?: return
        if (!voice || connecting || screen == null) return
        val mine = number
        val earlier = latest
        val ended = SystemClock.elapsedRealtime()
        // He may be correcting what is being done: nothing more is decided before that is known.
        val pending = listening
        pending.hold()
        val trace = Recordings.of(ax).open()
        latest = scope.launch {
            try { attend(ax, sound, mine, earlier, ended, trace) } finally { pending.release() }
        }.releasing(trace)
    }

    /** The words he said for [wish], which tell the language to answer him in. */
    private fun words(wish: Asked?) = wish?.revision?.originals?.joinToString(" ").orEmpty()

    /** Finding the language may take the detector and the model, so it is done away from the main thread. */
    private suspend fun worded(context: Context, trace: Replay.Trace?, words: String, say: Wording.() -> String) =
        withContext(Dispatchers.IO) { context.wording(trace) { words }.say() }

    private fun misunderstood(ax: SkydiveWindows, trace: Replay.Trace?, words: String, failure: ServerFailure?) {
        if (job?.isActive == true) {
            notice?.cancel()
            ax.hands.halt()
            job?.cancel()
            asked = null
            outcome = "stopped"
        }
        job = scope.holding(trace) { tell(ax, worded(ax, trace, words) { failure?.let(::say) ?: say(Sentence(Told.MISHEARD)) }) }
    }

    private suspend fun attend(ax: SkydiveWindows, sound: ShortArray, mine: Int, earlier: Job?, ended: Long, trace: Replay.Trace?) {
        var failure: ServerFailure? = null
        val text = try {
            connected(ax)
            withContext(Dispatchers.IO) { ModelServer(ax, trace).hear(wav(sound)) }
        } catch (e: ServerFailure) {
            failure = e
            ""
        }
        val understood = SystemClock.elapsedRealtime() - ended
        Log.i(TAG, "heard ${sound.size * 1000 / Utterances.RATE} ms, understood in $understood ms")
        // What it is about depends on what became of the sentence before it.
        earlier?.join()
        if (mine != number) return
        if (text.isEmpty()) {
            if (failure != null) misunderstood(ax, trace, "", failure)
            return
        }
        val working = job?.isActive == true
        // Shortly after a request a sentence may still be about it.
        val about = asked?.takeIf { working || SystemClock.elapsedRealtime() - doneAt < FOLLOWS_MS }
        // Sorted with the words of that request, so from here on each may hold the other's text.
        about?.trace?.let { trace?.link(it) }
        val meaning = try {
            withContext(Dispatchers.IO) {
                val server = ModelServer(ax, trace)
                if (working && text == about?.words) Heard.NONE else sort(text, about?.words, working) { server.ask(it, false) }
            }
        } catch (e: ServerFailure) {
            // Nobody can tell whether it was said to Joy or only a sound: it is not carried out.
            Record(ax.noBackupFilesDir).add("heard", "words" to text, "failed" to e.inEnglish(ax))
            if (mine == number) misunderstood(ax, trace, text, e)
            return
        }
        val decision = if (meaning == Heard.STOP && (job?.isActive != true || about?.ended != false || asked !== about)) Heard.NONE else meaning
        Log.i(TAG, "taken for $decision after ${SystemClock.elapsedRealtime() - ended} ms")
        trace?.taken(text, decision)
        Record(ax.noBackupFilesDir).add("heard", "words" to text, "length" to sound.size * 1000 / Utterances.RATE, "understood" to understood,
            "about" to about?.words, "working" to working, "taken" to decision.name, "ms" to SystemClock.elapsedRealtime() - ended)
        if (mine != number) return
        if (decision == Heard.NONE) {
            // Not a word, since it may have been the radio; and not at every sentence of others who go on talking.
            if (text != about?.words && SystemClock.elapsedRealtime() - passedAt > PASSES_MS) {
                passedAt = SystemClock.elapsedRealtime()
                ax.hands.pass()
            }
            return
        }
        notice?.cancel()
        if (decision == Heard.MORE && about != null) {
            if (job?.isActive == true && !about.ended) {
                val whole = try {
                    withContext(Dispatchers.IO) { ModelServer(ax, trace).let { server -> changed(text, about) { server.ask(it, false) } } }
                } catch (e: ServerFailure) {
                    if (mine == number) misunderstood(ax, trace, text, e)
                    return
                }
                // An answer cut short is null: his words are still kept, behind the request.
                if (mine != number || asked !== about) return
                // Unless it came to its end while the server took its time: then it is a request of its own.
                if (job?.isActive == true && !about.ended) {
                    if (whole != null && whole.isBlank()) {
                        misunderstood(ax, trace, text, null)
                        return
                    }
                    about.change(text, whole.orEmpty())
                    Record(ax.noBackupFilesDir).add("changed", "to" to about.words)
                    return
                }
            }
            val wish = try {
                withContext(Dispatchers.IO) { ModelServer(ax, trace).let { server -> followUp(text, about) { server.ask(it, false) } } }
            } catch (e: ServerFailure) {
                if (mine == number) job = scope.holding(trace) { tell(ax, worded(ax, trace, text) { say(e) }) }
                return
            }
            if (wish == null) {
                if (mine == number) ax.hands.pass()
                return
            }
            if (mine != number || asked !== about) return
            // Only the last message about the finished request may still be on its way.
            job?.cancel()
            asked = wish
            wish.trace = trace?.also { it.hold() }
            job = begin(ax, wish)
            return
        }
        if (job?.isActive == true) {
            ax.hands.halt()
            outcome = "stopped"
        }
        // Not waited for: it may still be asking the model, but touches nothing any more.
        job?.cancel()
        // A request that was stopped is over: nothing said later is about it.
        asked = null
        if (decision == Heard.NEW) {
            val wish = Asked(text, rawSpeech = text).also { asked = it }
            wish.trace = trace?.also { it.hold() }
            job = begin(ax, wish)
        }
    }

    /** Does what was asked and says what there is to say, and once more if he added something too late to count. */
    private suspend fun carryOut(ax: SkydiveWindows, wish: Asked) {
        val pending = listening
        val session = number
        val owner = currentCoroutineContext().job
        val wording = ax.wording(wish.trace) { words(wish) }
        // In the phone's language until that of the request is known.
        var checking = wording.atOnce(Sentence(Told.CHECKING_REPLY))
        var wordedFor: Asked.Revision? = null
        val feedback = ReplyNotice({ ms, show ->
            // Found out while the notice waits, so that neither it nor the check is held up; once for his request as it is.
            val revision = wish.revision
            if (wordedFor !== revision) {
                wordedFor = revision
                scope.holding(wish.trace) {
                    val text = withContext(Dispatchers.IO) { wording.say(Sentence(Told.CHECKING_REPLY)) }
                    // He may have spoken again while it was being worded.
                    if (wish.revision === revision) checking = text
                }
            }
            val timer = scope.launch { delay(ms); show() }
            return@ReplyNotice { timer.cancel() }
        }, { turn ->
            owner.isActive && session == number && asked === wish && wish.revision === turn && !wish.ended &&
                SkydiveWindows.instance === ax
        }) { show -> ax.hands.checking(if (show) checking else null) }
        notice?.cancel()
        notice = feedback
        // Filmed only while it is carried out: the trace may live on for its wording, the video does not.
        try {
            whileFilmed(wish.trace, screen) { respond(ax, wish, pending, feedback, wording) }
        } finally {
            feedback.cancel()
            if (notice === feedback) notice = null
        }
    }

    private suspend fun respond(ax: SkydiveWindows, wish: Asked, pending: Listening, feedback: ReplyNotice, wording: Wording) {
        val trace = wish.trace
        // What was done for it before he said something else.
        var before = emptyList<Pair<String, List<String>>>()
        while (true) {
            val began = SystemClock.elapsedRealtime()
            outcome = "working"
            // What stays unless the request comes to its end.
            trace?.outcome("stopped")
            val known = wish.revision
            var running: Agent? = null
            val record = Record(ax.noBackupFilesDir)
            record.add("request", "words" to known.words)
            val message = try {
                connected(ax)
                withContext(Dispatchers.IO) {
                    val server = ModelServer(ax, trace)
                    // Durations and kinds of steps only: requests, screens and answers stay out of the log.
                    // A stopped request may still wait for the model or the phone: it must not go on inside the next one.
                    val decision = server.decisions
                    val agent = Agent({ order ->
                        synchronized(ax.hands) { ensureActive(); ax.hands.ask(order) }.also {
                            trace?.action(order, it)
                            // Stopped just as the cursor was coming up: it goes again.
                            if (!active) ax.hands.stop()
                        }
                    }, { messages, think -> ensureActive(); server.ask(messages, think).also { ensureActive() } }, wording::say, record, before,
                        decide = decision?.let { send -> { body -> ensureActive(); send(body).also { ensureActive() } } },
                        checking = { turn, start ->
                            // The next screen read must not race a queued banner dismissal.
                            runBlocking(Dispatchers.Main.immediate) {
                                if (start) feedback.begin(turn) else feedback.finish(turn)
                            }
                        }
                    ) { Log.i(TAG, it) }
                    running = agent
                    val work = currentCoroutineContext().job
                    try { agent.run(wish) { runBlocking(work) { pending.settled() }; ensureActive() } } finally {
                        before = agent.done()
                    }
                }
            } catch (e: CancellationException) {
                record.add("cancelled", "ms" to SystemClock.elapsedRealtime() - began)
                throw e
            } catch (e: ServerFailure) {
                withContext(Dispatchers.IO) { wording.say(e) }
            } catch (e: Exception) {
                Log.w(TAG, "Request failed", e)
                record.add("failed", "why" to e.toString())
                withContext(Dispatchers.IO) { wording.say(Sentence(Told.WENT_WRONG)) }
            }
            pending.settled()
            currentCoroutineContext().ensureActive()
            val agent = running
            val finished = if (agent != null) {
                var latest: Asked.Revision
                var finish: Agent.Finish?
                // What it says of its own may have to be worded first, and he may speak again meanwhile.
                do {
                    latest = wish.revision
                    finish = withContext(Dispatchers.IO) { agent.finish(latest, message) }
                    pending.settled()
                    currentCoroutineContext().ensureActive()
                } while (latest !== wish.revision)
                finish ?: continue
            } else {
                if (known !== wish.revision) continue
                Agent.Finish(message)
            }
            val said = finished.message
            record.add("end", "said" to (said ?: ""), "ms" to SystemClock.elapsedRealtime() - began)
            wish.end(said)
            if (finished.restate && asked === wish) asked = null
            doneAt = SystemClock.elapsedRealtime()
            outcome = if (said == null) "done" else "said: $said"
            trace?.outcome(outcome)
            tell(ax, said)
            Log.i(TAG, "finished ${if (said == null) "silently" else "with a message"} in ${SystemClock.elapsedRealtime() - began} ms")
            return
        }
    }

    private suspend fun tell(ax: SkydiveWindows, message: String?) {
        val order = if (message == null) JSONObject().put("op", "end") else JSONObject().put("op", "say").put("text", message)
        withContext(Dispatchers.IO) { ax.hands.ask(order.put("stay", voice)) }
    }

    private suspend fun connected(context: Context) {
        Tailnet.resume(context)
        withTimeoutOrNull(CONNECT_MS) { Tailnet.state.first { it is TailnetState.Running } }
            ?: throw ServerFailure(Sentence(Told.TAILNET_DOWN))
    }

    /**
     * The end of the session, by whoever: nothing is pressed or heard any more, whatever the model still answers.
     * Why it ended, if not by the user, stays on Home and is said by a Toast, or by the end pill when it ran out of time.
     * A request that ran to its end leaves the cursor to Hands, which closes it after what it says.
     */
    fun end() = close(null)

    /** Cut short for a [reason] he did not choose, told in the language of what was being done. */
    internal fun end(reason: Told, timedOut: Boolean = false) {
        val words = words(asked.takeIf { job?.isActive == true })
        close({ it.wording(null) { words }.say(Sentence(reason)) }, timedOut)
    }

    /** No session came of it, and no request whose language could be told. */
    internal fun shareFailed() = close({ it.atOnce(Told.SHARE_FAILED) })

    /** [why] blocks while the words are found, so they follow the end. */
    private fun close(why: ((Context) -> String)?, timedOut: Boolean = false) {
        if (!active) return
        notice?.cancel()
        notice = null
        val ax = SkydiveWindows.instance
        val talked = voice
        val work = text
        work?.revoke()
        if (work != null) ax?.hands?.halt()
        text = null
        number = 0
        voice = false
        connecting = false
        muted = false
        if (talked) ListenService.releaseMicrophone(sessions)
        latest?.cancel()
        latest = null
        limit?.cancel()
        job?.cancel()
        job = null
        if (outcome == "working") outcome = "stopped"
        val sharing = screen
        screen = null
        sharing?.close()
        // The end pill says why when the session ran out of time; otherwise the cursor simply goes.
        if (timedOut && talked) ax?.hands?.halt() else ax?.hands?.stop()
        running.value = false
        val app = ax?.applicationContext
        if (app != null) app.stopService(Intent(app, ListenService::class.java))
        if (work != null) {
            work.close()
            if (app != null) changed(app, "")
            return
        }
        if (app == null) return
        if (why == null) {
            Record(app.noBackupFilesDir).add("session ended", "why" to "stopped or finished")
            // A session that was cut short does not count as one he finished.
            StartWidget.sessionCompleted(app)
            changed(app, "")
            return
        }
        changed(app)
        val ended = sessions
        scope.launch {
            val reason = withContext(Dispatchers.IO) { why(app) }
            Record(app.noBackupFilesDir).add("session ended", "why" to reason)
            // Another session may have started meanwhile, and even ended again.
            if (sessions != ended) return@launch
            changed(app, reason)
            if (timedOut) ax.hands.over(reason) else Toast.makeText(app, reason, Toast.LENGTH_SHORT).show()
        }
    }

    private fun changed(app: Context, message: String? = null) {
        StartWidget.refresh(app)
        MainActivity.update(message)
    }

    private const val TAG = "Ride"
    private const val CONNECT_MS = 10_000L
    private const val FOLLOWS_MS = 30_000L
    private const val PASSES_MS = 10_000L
}

/**
 * Films [screen] for [trace] while [work] runs. Cancelled, the video ends inside that very call: [work] may sit in a
 * blocking call long after it. The checks of the trace go on until it is released.
 */
internal suspend fun whileFilmed(trace: Replay.Trace?, screen: Filmed?, work: suspend () -> Unit): Unit = coroutineScope {
    trace?.film(screen)
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
        suspendCancellableCoroutine<Unit> { it.invokeOnCancellation { trace?.cut() } }
    }
    try {
        work()
    } finally {
        trace?.cut()
        cancellation.cancel()
    }
}

/**
 * The interface for other programs; the README describes it. The manifest lets only holders of DUMP use it, which are
 * adb and the system: whoever may send requests can operate the whole phone.
 */
class RequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text")
        val record = intent.getStringExtra("record")
        if (record != null) {
            val kept = Record(context.noBackupFilesDir)
            resultCode = 1
            resultData = if (record == "clear") "cleared".also { kept.clear() } else kept.read(RECORD_LENGTH, intent.getIntExtra("skip", 0))
            return
        }
        if (intent.getBooleanExtra("stop", false)) Ride.end()
        else if (text != null && !Ride.start(text)) {
            resultCode = 0
            resultData = when {
                SkydiveWindows.instance == null -> "app control is off"
                text.isBlank() -> "empty request"
                Ride.screen == null -> "start full-screen sharing in Veloride first"
                else -> "busy"
            }
            return
        }
        resultCode = 1
        resultData = if (text != null) "started" else Ride.outcome
    }

    private companion object {
        /** Android passes on about half a megabyte at a time, with two bytes for a character. */
        const val RECORD_LENGTH = 100_000
    }
}

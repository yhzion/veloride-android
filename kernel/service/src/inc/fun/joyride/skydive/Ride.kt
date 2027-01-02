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
import inc.`fun`.joyride.VoiceCall
import inc.`fun`.joyride.VoiceInterrupted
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
    /** Takes in what is said while a voice session lasts. */
    private var live: LiveSpeech? = null
    /** What is being carried out, or was last. */
    private var asked: Asked? = null
    private var doneAt = 0L
    private var floor = VoiceFloor()
    /** When Joy last showed that a sentence was not for him. */
    private var passedAt = 0L
    private var notice: ReplyNotice? = null
    private var text: TextWork? = null

    internal fun shareText(consent: Intent, run: TextRun) = share(consent, TextWork(run))

    internal fun awaitingText(mine: Int) = mine != 0 && mine == number && text?.sharing == true
    internal fun handoff(mine: Int) = mine != 0 && mine == number && text?.avoid != null

    internal fun startText(run: TextRun, goal: String): Boolean {
        val work = text ?: return false
        val ax = SkydiveWindows.instance ?: return false
        val capture = screen?.takeIf { it.isOpen() } ?: return false
        val wish = work.start(run, goal) { ax.resumeTask(null) } ?: return false
        // Do not enter carryOut: no trace, public record, speech correction, translated notices or announcement.
        job = scope.launch {
            val server by lazy(LazyThreadSafetyMode.NONE) { ModelServer(ax, null) }
            var waiting: Toast? = null
            val engine = TextEngine(work, ax.packageName, { screen === capture && capture.isOpen() && ax.textReadable(work.avoid) },
                frameReadable = ::textFrameReadable,
                send = { order, guard ->
                    synchronized(ax.hands) {
                        ensureActive()
                        guard()
                        ax.hands.askText(order, work.avoid)
                    }
                },
                ask = { messages, think -> ensureActive(); server.ask(messages, think) },
                progress = { turn, count ->
                    runBlocking(Dispatchers.Main.immediate) {
                        if (text === work && screen === capture && capture.isOpen()) work.progress(turn, count)
                    }
                },
                front = ax::front,
                launcher = ax.launcher(),
                moved = ax.hands::movedAt,
                now = SystemClock::elapsedRealtime,
                paused = { app ->
                    if (work.avoid == null) scope.launch {
                        // It would be in the picture of the screen that the task goes on with.
                        waiting?.cancel()
                        waiting = app?.takeIf { text === work }?.let {
                            Toast.makeText(ax, "Task paused. Return to $it to continue.", Toast.LENGTH_LONG).apply { show() }
                        }
                    }
                }, note = { Log.i("TextTask", it) })
            while (isActive) {
                val turn = work.next()
                val result = try {
                    connected(ax)
                    if (!work.current(turn)) continue
                    withContext(Dispatchers.IO) { engine.execute(wish, turn) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i("TextTask", "failed: ${e.javaClass.simpleName}" + ((e as? ServerFailure)?.let { ", status ${it.status}, ${it.sentence?.told?.name.orEmpty()}" }.orEmpty()))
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
        screen?.isOpen() == true && this.text?.guide(run, text) { app ->
            SkydiveWindows.instance?.resumeTask(app) == true
        } == true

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
        val wish = Asked(request.trim(), pace = pace("text")).also { asked = it }
        wish.trace = Recordings.of(ax).open()
        job = begin(ax, wish)
        return true
    }

    /** Durations and kinds only: requests, screens and answers stay out of the log. */
    private fun pace(source: String) = Pace(source) { Log.i(TAG, it) }

    /** Carries out [wish] in a job that lets go of its trace when it is over. What was carried out before is stopped. */
    private fun begin(ax: SkydiveWindows, wish: Asked): Job {
        val floor = floor
        val work = floor.take()
        return scope.launch { carryOut(ax, wish, floor, work) }.releasing(wish.trace)
    }

    /** The visible caller has obtained Android's full-display consent. */
    fun listen(consent: Intent): Boolean = share(consent, null)

    private fun share(consent: Intent, work: TextWork?): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active) return false
        val app = ax.applicationContext
        val mine = ++sessions
        number = mine
        asked = null
        floor = VoiceFloor()
        live?.reset()
        live = if (work == null) listener(ax, mine) else null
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
        // What was half said, or not yet understood, goes with the microphone.
        if (value) live?.reset()
        app.startService(Intent(app, ListenService::class.java)
            .setAction(if (value) ListenService.MUTE else ListenService.UNMUTE).putExtra(ListenService.SESSION, number))
        MainActivity.update()
    }

    internal fun echoUnavailable() {
        val ax = SkydiveWindows.instance ?: return
        if (voice && !connecting && job?.isActive != true) announce(ax, null, "") { say(Sentence(Told.ECHO)) }
    }

    /** What the microphone of the current session makes of the sound, in order. */
    internal fun speech(event: Speech) {
        if (voice && !connecting && screen != null) live?.accept(event)
    }

    private fun listener(ax: SkydiveWindows, mine: Int): LiveSpeech {
        val floor = floor
        return LiveSpeech(scope = scope, state = ::speechContext,
            hold = {
                val release = floor.hold()
                // Nothing is shown as being checked while he speaks.
                notice?.cancel()
                release
            },
            recognize = { sound, preview, calls, trace -> recognize(ax, sound, preview, calls, trace) },
            classify = { text, context, calls, trace -> classify(ax, text, context, calls, trace) },
            beginTrace = { Recordings.of(ax).open() },
            commit = { text, meaning, context, calls, trace, pace -> commit(ax, mine, text, meaning, context, calls, trace, pace) },
            failed = { failure -> failed(ax, mine, failure) },
            timing = { Log.i(TAG, it) },
            previewClassify = { text, context, calls -> classify(ax, text, context, calls, null, preview = true) })
    }

    private fun speechContext(): SpeechContext {
        val working = job?.isActive == true
        // Shortly after a request a sentence may still be about it.
        val about = asked?.takeIf { working || SystemClock.elapsedRealtime() - doneAt < FOLLOWS_MS }
        val ax = SkydiveWindows.instance
        // Unfinished words may only be sorted by a model on his own server, and never while that would be recorded.
        val local = working && floor.work?.local == true && ax != null && !Recordings.of(ax).on
        return SpeechContext(number, about, about?.revision, working, job, local)
    }

    private suspend fun recognize(ax: SkydiveWindows, sound: ShortArray, preview: Boolean, calls: VoiceCall, trace: Replay.Trace?): String {
        val began = SystemClock.elapsedRealtime()
        if (!preview) connected(ax)
        val text = withContext(Dispatchers.IO) {
            val server = ModelServer(ax, trace, calls)
            if (preview) server.preview(wav(sound)) else server.hear(wav(sound))
        }
        if (!preview) {
            val length = sound.size * 1000 / Utterances.RATE
            val understood = SystemClock.elapsedRealtime() - began
            Log.i(TAG, "heard $length ms, understood in $understood ms")
            // Without the words: they are kept once, when the sentence is taken up.
            Record(ax.noBackupFilesDir).add("recognized", "length" to length, "understood" to understood)
        }
        return text
    }

    /** What [text] means for the request in [context]. It changes nothing. A [preview] is of words he has not finished. */
    private suspend fun classify(ax: SkydiveWindows, text: String, context: SpeechContext, calls: VoiceCall, trace: Replay.Trace?,
                                 preview: Boolean = false): Heard {
        val words = context.revision?.words
        if (context.working && text == words) return Heard.NONE
        return withContext(Dispatchers.IO) {
            val server = ModelServer(ax, trace, calls)
            // The model may have been changed since the job last used one: what counts is what this server would ask.
            // A failure, not NONE, which would be taken for a guess about the finished sentence.
            check(!preview || server.model.startsWith("local/")) { "Not a model of his own." }
            sort(text, words, context.working) { server.ask(it, false) }
        }
    }

    /** The words he said for [wish], which tell the language to answer him in. */
    private fun words(wish: Asked?) = wish?.revision?.originals?.joinToString(" ").orEmpty()

    /** Finding the language may take the detector and the model, so it is done away from the main thread. */
    private suspend fun worded(ax: SkydiveWindows, floor: VoiceFloor, work: VoiceWork, trace: Replay.Trace?, words: String,
                               say: Wording.() -> String) =
        floor.worded(work) { calls -> withContext(Dispatchers.IO) { ax.wording(trace, calls) { words }.say() } }

    /** Says something beside any request, in a job that a later utterance can still hold back or stop. */
    private fun announce(ax: SkydiveWindows, trace: Replay.Trace?, words: String, say: Wording.() -> String) {
        val floor = floor
        job?.cancel()
        val work = floor.take()
        job = scope.holding(trace) { tell(ax, floor, work, worded(ax, floor, work, trace, words, say)) }
    }

    /** What was said can't be taken up, and it may have been about what is being done: that stops, and he is told. */
    private fun misunderstood(ax: SkydiveWindows, trace: Replay.Trace?, words: String, say: Wording.() -> String) {
        if (job?.isActive == true) {
            notice?.cancel()
            floor.stop()
            ax.hands.halt()
            job?.cancel()
            asked = null
            outcome = "stopped"
        }
        announce(ax, trace, words, say)
    }

    /** Speech could not be taken in: with no [failure] he is asked to say it again. */
    private fun failed(ax: SkydiveWindows, mine: Int, failure: Throwable?) {
        if (mine != number || failure is CancellationException || failure is VoiceInterrupted) return
        val server = failure as? ServerFailure
        // Only the kind: the message of another failure may quote what was said.
        if (failure != null && server == null) Log.w(TAG, "Speech failed: ${failure.javaClass.simpleName}")
        Record(ax.noBackupFilesDir).add("heard", "failed" to (server?.inEnglish(ax) ?: failure?.javaClass?.simpleName ?: "not taken in"))
        misunderstood(ax, null, words(asked.takeIf { job?.isActive == true })) {
            server?.let(::say) ?: say(Sentence(if (failure == null) Told.MISHEARD else Told.WENT_WRONG))
        }
    }

    /**
     * A finished sentence and what it was sorted as, for [context] as it is now. Its utterance is still open, so nothing
     * goes on meanwhile, whatever else he is saying.
     */
    private suspend fun commit(ax: SkydiveWindows, mine: Int, text: String, meaning: Heard, context: SpeechContext,
                               calls: VoiceCall, trace: Replay.Trace?, pace: Pace) {
        currentCoroutineContext().ensureActive()
        if (calls.cancelled || mine != number || context.session != mine) return
        val about = context.request
        val decision = if (meaning == Heard.STOP && (job?.isActive != true || about?.ended != false || asked !== about)) Heard.NONE else meaning
        Log.i(TAG, "taken for $decision")
        trace?.taken(text, decision)
        Record(ax.noBackupFilesDir).add("heard", "words" to text, "about" to context.revision?.words, "working" to context.working,
            "taken" to decision.name)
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
            // What the server makes of it counts only while this session still has this job and this request.
            val owner = job
            fun stale() = calls.cancelled || mine != number || job !== owner || asked !== about
            while (job?.isActive == true && !about.ended) {
                val turn = about.revision
                val whole = try {
                    withContext(Dispatchers.IO) { ModelServer(ax, trace, calls).let { server -> changed(text, about) { server.ask(it, false) } } }
                } catch (e: ServerFailure) {
                    currentCoroutineContext().ensureActive()
                    if (stale()) return
                    if (turn !== about.revision) continue
                    misunderstood(ax, trace, text) { say(e) }
                    return
                }
                currentCoroutineContext().ensureActive()
                // An answer cut short is null: his words are still kept, behind the request.
                if (stale()) return
                // Unless it came to its end while the server took its time: then it is a request of its own.
                if (job?.isActive != true || about.ended) break
                // Changed by something else meanwhile: put together once more, so that neither is lost.
                if (turn !== about.revision) continue
                if (whole != null && whole.isBlank()) {
                    misunderstood(ax, trace, text) { say(Sentence(Told.MISHEARD)) }
                    return
                }
                pace.reached(Stage.JOINED)
                about.change(text, whole.orEmpty(), pace)
                Record(ax.noBackupFilesDir).add("changed", "to" to about.words)
                return
            }
            val turn = about.revision
            val wish = try {
                withContext(Dispatchers.IO) { ModelServer(ax, trace, calls).let { server -> followUp(text, about, pace) { server.ask(it, false) } } }
            } catch (e: ServerFailure) {
                currentCoroutineContext().ensureActive()
                if (!stale() && turn === about.revision) announce(ax, trace, text) { say(e) }
                return
            }
            currentCoroutineContext().ensureActive()
            if (stale() || turn !== about.revision) return
            if (wish == null) {
                // Nothing is shown while he is saying something else.
                if (floor.open <= 1) ax.hands.pass()
                return
            }
            pace.reached(Stage.JOINED)
            // Only the last message about the finished request may still be on its way.
            job?.cancel()
            asked = wish
            wish.trace = trace?.also { it.hold() }
            job = begin(ax, wish)
            return
        }
        // Before anything else: from here on nothing of it is pressed, said or asked.
        floor.stop()
        if (job?.isActive == true) {
            ax.hands.halt()
            outcome = "stopped"
        }
        // Not waited for: it may still be in a call, but touches nothing any more.
        job?.cancel()
        // A request that was stopped is over: nothing said later is about it.
        asked = null
        if (decision == Heard.NEW) {
            val wish = Asked(text, rawSpeech = text, pace = pace).also { asked = it }
            wish.trace = trace?.also { it.hold() }
            job = begin(ax, wish)
        }
    }

    /** Does what was asked and says what there is to say, and once more if he added something too late to count. */
    private suspend fun carryOut(ax: SkydiveWindows, wish: Asked, floor: VoiceFloor, work: VoiceWork) {
        val session = number
        val owner = currentCoroutineContext().job
        // In the phone's language until that of the request is known.
        var checking = ax.wording(wish.trace) { words(wish) }.atOnce(Sentence(Told.CHECKING_REPLY))
        var wordedFor: Asked.Revision? = null
        val feedback = ReplyNotice({ ms, show ->
            // Found out while the notice waits, so that neither it nor the check is held up; once for his request as it is.
            val revision = wish.revision
            if (wordedFor !== revision) {
                wordedFor = revision
                val calls = work.calls
                scope.holding(wish.trace) {
                    val text = withContext(Dispatchers.IO) {
                        try {
                            ax.wording(wish.trace, calls) { words(wish) }.say(Sentence(Told.CHECKING_REPLY))
                        } catch (_: VoiceInterrupted) {
                            null
                        }
                    }
                    // He may have spoken again while it was being worded.
                    if (text == null || calls.cancelled) wordedFor = null
                    else if (wish.revision === revision) checking = text
                }
            }
            val timer = scope.launch { delay(ms); show() }
            return@ReplyNotice { timer.cancel() }
        }, { turn ->
            owner.isActive && session == number && asked === wish && wish.revision === turn && !wish.ended &&
                floor.open == 0 && SkydiveWindows.instance === ax
        }) { show -> ax.hands.checking(if (show) checking else null) }
        notice?.cancel()
        notice = feedback
        // Filmed only while it is carried out: the trace may live on for its wording, the video does not.
        try {
            whileFilmed(wish.trace, screen) { respond(ax, wish, floor, work, feedback) }
        } finally {
            // Nothing once it has come to its end.
            wish.revision.pace?.over("stopped")
            feedback.cancel()
            if (notice === feedback) notice = null
        }
    }

    private suspend fun respond(ax: SkydiveWindows, wish: Asked, floor: VoiceFloor, work: VoiceWork, feedback: ReplyNotice) {
        val trace = wish.trace
        val steering = work.steering
        // What was done for it before he said something else.
        var before = emptyList<Pair<String, List<String>>>()
        // Something has reached the phone: without knowing what, it is never started over.
        var delivered = false
        attempts@ while (true) {
            val began = SystemClock.elapsedRealtime()
            outcome = "working"
            // What stays unless the request comes to its end.
            trace?.outcome("stopped")
            val known = wish.revision
            var running: Agent? = null
            var finishing = false
            val record = Record(ax.noBackupFilesDir)
            record.add("request", "words" to known.words)
            val message = try {
                connected(ax)
                withContext(Dispatchers.IO) {
                    // A server for each group of calls: what an utterance has cancelled is never asked again.
                    var calls = steering.calls
                    var server = ModelServer(ax, trace, calls)
                    work.local = server.model.startsWith("local/")
                    fun bound(): ModelServer {
                        if (calls !== steering.calls) {
                            calls = steering.calls
                            server = ModelServer(ax, trace, calls)
                            work.local = server.model.startsWith("local/")
                        }
                        return server
                    }
                    // Durations and kinds of steps only: requests, screens and answers stay out of the log.
                    // A stopped request may still wait for the model or the phone: it must not go on inside the next one.
                    val bridge = server.decisionServer?.settings()?.toString()
                    val agent = Agent({ order ->
                        synchronized(ax.hands) { ensureActive(); ax.hands.ask(order, steering.ticket) }.also {
                            if (it.optInt("did") > 0) delivered = true
                            trace?.action(order, it)
                            // Stopped just as the cursor was coming up: it goes again.
                            if (!active) ax.hands.stop()
                        }
                    }, { messages, think -> ensureActive(); bound().ask(messages, think).also { ensureActive() } }, { sentence ->
                        // Once its run is over the agent takes no new calls: then it is worded with Ride's own.
                        val group = if (finishing) work.calls else steering.calls
                        ax.wording(trace, group) { words(wish) }.say(sentence).also { if (group.cancelled) throw VoiceInterrupted() }
                    }, record, before,
                        decide = bridge?.let { configured ->
                            { body: JSONObject ->
                                ensureActive()
                                val now = bound()
                                val send = now.decisions?.takeIf { now.decisionServer?.settings()?.toString() == configured }
                                    ?: throw ServerFailure("Decision settings changed.")
                                send(body).also { ensureActive() }
                            }
                        },
                        checking = { turn, start ->
                            // The next screen read must not race a queued banner dismissal.
                            runBlocking(Dispatchers.Main.immediate) {
                                if (start) feedback.begin(turn) else feedback.finish(turn)
                            }
                        }
                    ) { Log.i(TAG, it) }.steer(steering)
                    running = agent
                    val owner = currentCoroutineContext().job
                    try { agent.run(wish) { runBlocking(owner) { floor.pending.settled() }; ensureActive() } } finally {
                        before = agent.done()
                    }
                }
            } catch (e: CancellationException) {
                record.add("cancelled", "ms" to SystemClock.elapsedRealtime() - began)
                throw e
            } catch (_: VoiceInterrupted) {
                // The agent takes an interruption up itself. One that still gets here repeats nothing that was delivered.
                floor.pending.settled()
                currentCoroutineContext().ensureActive()
                if (steering.stopped) throw CancellationException()
                if (!delivered) continue
                worded(ax, floor, work, trace, words(wish)) { say(Sentence(Told.RESULT_UNCONFIRMED)) }
            } catch (e: ServerFailure) {
                worded(ax, floor, work, trace, words(wish)) { say(e) }
            } catch (e: Exception) {
                Log.w(TAG, "Request failed", e)
                record.add("failed", "why" to e.toString())
                worded(ax, floor, work, trace, words(wish)) { say(Sentence(Told.WENT_WRONG)) }
            }
            val agent = running
            finishing = true
            // What it says of its own may have to be worded first, and he may speak again before it is said.
            while (true) {
                floor.pending.settled()
                currentCoroutineContext().ensureActive()
                val latest = wish.revision
                val finished = if (agent == null) {
                    if (known !== latest) continue@attempts
                    Agent.Finish(message)
                } else try {
                    withContext(Dispatchers.IO) { agent.finish(latest, message) } ?: continue@attempts
                } catch (_: VoiceInterrupted) {
                    continue
                }
                val said = finished.message
                // Only now is it over: until it is said, a correction changes this request and a stop keeps it unsaid.
                if (!tell(ax, floor, work, said) { wish.revision === latest } || wish.revision !== latest) continue
                record.add("end", "said" to (said ?: ""), "ms" to SystemClock.elapsedRealtime() - began)
                wish.end(said)
                if (finished.restate && asked === wish) asked = null
                doneAt = SystemClock.elapsedRealtime()
                outcome = if (said == null) "done" else "said: $said"
                latest.pace?.over(if (said == null) "done" else "told")
                trace?.outcome(outcome)
                Log.i(TAG, "finished ${if (said == null) "silently" else "with a message"} in ${SystemClock.elapsedRealtime() - began} ms")
                return
            }
        }
    }

    /** Says [message], or with none ends without a word, once no utterance is open. False when it is no longer [current]. */
    private suspend fun tell(ax: SkydiveWindows, floor: VoiceFloor, work: VoiceWork, message: String?,
                             current: () -> Boolean = { true }): Boolean {
        val order = if (message == null) JSONObject().put("op", "end") else JSONObject().put("op", "say").put("text", message)
        order.put("stay", voice)
        return floor.publish(work, current) { ticket -> withContext(Dispatchers.IO) { ax.hands.ask(order, ticket) } }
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
        floor.stop()
        limit?.cancel()
        job?.cancel()
        job = null
        // Only now that nothing is left to go on when the open utterances are let go.
        live?.reset()
        live = null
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

/** What carries out, or says, one thing for a voice session. */
internal class VoiceWork {
    /** What the agent acts and asks through. */
    val steering = Steering()
    /** For what Ride words itself. */
    @Volatile var calls = VoiceCall()
        private set
    /** The model last used for it is served on the owner's server itself. */
    @Volatile var local = false

    fun hold() {
        steering.hold()
        calls.cancel()
    }

    fun release() {
        steering.release()
        if (!steering.held) calls = VoiceCall()
    }

    fun stop() {
        steering.stop()
        calls.cancel()
    }
}

/** The open utterances of one voice session: while there is one, nothing more is decided, done or said. Main thread only. */
internal class VoiceFloor {
    /** Also waited for away from the main thread. */
    val pending = Listening()
    var open = 0
        private set
    /** What was taken up last, and the only one that is not stopped. */
    var work: VoiceWork? = null
        private set

    /** An utterance has begun. Returns what lets go of it, which does so once. */
    fun hold(): () -> Unit {
        // First: whoever is interrupted by the next lines must find that there is something to wait for.
        pending.hold()
        open++
        work?.hold()
        var released = false
        return {
            if (!released) {
                released = true
                open--
                work?.release()
                pending.release()
            }
        }
    }

    /** New work in place of the last, held by every utterance that is still open. */
    fun take(): VoiceWork {
        stop()
        return VoiceWork().also { taken ->
            repeat(open) { taken.hold() }
            work = taken
        }
    }

    fun stop() {
        work?.stop()
        work = null
    }

    /** The result of [words] once no utterance is open, made again if one has cut it off. */
    suspend fun worded(work: VoiceWork, words: suspend (VoiceCall) -> String): String {
        while (true) {
            pending.settled()
            currentCoroutineContext().ensureActive()
            if (work.steering.stopped) throw CancellationException()
            val calls = work.calls
            val said = try { words(calls) } catch (_: VoiceInterrupted) { null }
            // A translation that was cut off may come back as the English words: those are not taken.
            if (said != null && !calls.cancelled) return said
        }
    }

    /**
     * Gives [send] a ticket once no utterance is open, and another one if an utterance got in before it was used.
     * False, with nothing sent, when it is no longer [current].
     */
    suspend fun publish(work: VoiceWork, current: () -> Boolean, send: suspend (DispatchGate.Ticket) -> JSONObject): Boolean {
        while (true) {
            pending.settled()
            currentCoroutineContext().ensureActive()
            if (work.steering.stopped) throw CancellationException()
            if (!current()) return false
            val ticket = work.steering.gate.ticket()
            val answer = send(ticket)
            // Refused with a ticket that still holds is not for an utterance: another try would fare no better.
            if (!answer.optBoolean("held") || answer.optInt("did") > 0 || ticket.valid()) return true
        }
    }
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

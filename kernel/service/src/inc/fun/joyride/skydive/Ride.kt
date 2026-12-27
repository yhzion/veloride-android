package inc.`fun`.joyride.skydive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.ModelServer
import inc.`fun`.joyride.R
import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.SessionLimit
import inc.`fun`.joyride.StartWidget
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File

/** A session: one request sent as text, or a conversation by voice that lasts until it is stopped. Main thread only. */
object Ride {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = MutableStateFlow(false)
    private var job: Job? = null
    val session = running.asStateFlow()
    val active get() = running.value
    private var sessions = 0
    /** The session that is on, and 0 when none is. What a session began is finished only while it is still this one. */
    internal var number = 0
        private set
    /** The session is a conversation by voice, muted or not: one request may follow another. */
    internal var voice = false
        private set
    /** The voice session still waits for the tailnet; the greeting has not given way to "Let's ride!" yet. */
    internal var connecting = false
        private set
    /** The user closed the microphone, while the session goes on. */
    internal var muted = false
        private set
    /** What became of the latest request, for the program that sent it. */
    internal var outcome = "idle"
        private set
    /** Counts down the session limit. */
    private var limit: Job? = null
    /** Sentences are numbered as they are said. Recognition may finish in another order, and after the session it was for. */
    private var said = 0
    /** Nothing said before this one is carried out any more. */
    private var newest = 0
    /** What is being carried out, or was last. */
    private var asked: Asked? = null
    private var doneAt = 0L

    /** Whether the one [request] has begun: not without app control, nor while a session lasts. */
    fun start(request: String): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active || request.isBlank()) return false
        val app = ax.applicationContext
        number = ++sessions
        running.value = true
        changed(app)
        val wish = Asked(request.trim()).also { asked = it }
        job = scope.launch {
            carryOut(ax, wish)
            // Hands has been told what became of it, and closes the cursor after what it says.
            end(cursor = false)
        }
        return true
    }

    /** Whether listening has begun. The caller is on screen and has seen to the microphone permission. */
    fun listen(): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active) return false
        val app = ax.applicationContext
        val mine = ++sessions
        number = mine
        asked = null
        voice = true
        connecting = true
        running.value = true
        changed(app)
        app.startForegroundService(Intent(app, ListenService::class.java).putExtra(ListenService.SESSION, mine))
        Tailnet.resume(app)
        limit = scope.launch {
            delay(SessionLimit(app).timeoutMs)
            end(app.getString(R.string.pill_timeout), timedOut = true)
        }
        scope.launch {
            withContext(Dispatchers.IO) { ax.hands.ask(JSONObject().put("op", "greet")) }
            // Stopped while the greeting was on its way: its cursor goes too, unless a newer session brought its own.
            if (mine != number) {
                if (number == 0) ax.hands.stop()
                return@launch
            }
            try {
                connected(ax)
                if (mine != number) return@launch
                withContext(Dispatchers.IO) { ax.hands.ask(JSONObject().put("op", "ready")) }
            } catch (e: ServerFailure) {
                // Without the tailnet nothing can be heard or done.
                if (mine == number) end(e.message)
                return@launch
            }
            if (mine != number) return@launch
            connecting = false
            MainActivity.update()
        }
        return true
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

    /** Something was heard. What is being done goes on, unless it was said to Joy and tells otherwise. */
    internal fun heard(sound: ShortArray) {
        val ax = SkydiveWindows.instance ?: return
        if (!voice) return
        val mine = ++said
        val ended = SystemClock.elapsedRealtime()
        scope.launch {
            var failure: String? = null
            val text = try {
                connected(ax)
                withContext(Dispatchers.IO) { ModelServer(ax).hear(wav(sound)) }
            } catch (e: ServerFailure) {
                failure = e.message
                ""
            }
            Log.i(TAG, "heard ${sound.size * 1000 / Utterances.RATE} ms, understood in ${SystemClock.elapsedRealtime() - ended} ms")
            if (mine < newest) return@launch
            if (text.isEmpty()) {
                if (failure != null && job?.isActive != true) job = scope.launch { tell(ax, failure) }
                return@launch
            }
            val working = job?.isActive == true
            // Shortly after a request a sentence may still be about it.
            val about = asked?.takeIf { working || SystemClock.elapsedRealtime() - doneAt < FOLLOWS_MS }
            val meaning = try {
                withContext(Dispatchers.IO) {
                    val server = ModelServer(ax)
                    if (working && text == about?.first) Heard.NONE else sort(text, about?.words) { server.ask(it, false) }
                }
            } catch (_: ServerFailure) {
                // Without the model nothing can be done anyway; a request that is alone tells him so.
                if (working) Heard.NONE else Heard.NEW
            }
            Log.i(TAG, "taken for $meaning after ${SystemClock.elapsedRealtime() - ended} ms")
            if (meaning == Heard.NONE || mine < newest) return@launch
            newest = mine
            if (meaning == Heard.MORE && about != null) {
                about.add(text)
                if (job?.isActive != true) job = scope.launch { carryOut(ax, about) }
                return@launch
            }
            if (job?.isActive == true) {
                ax.hands.halt()
                outcome = "stopped"
            }
            // Not waited for: it may still be asking the model, but touches nothing any more.
            job?.cancel()
            if (meaning == Heard.NEW) {
                val wish = Asked(text).also { asked = it }
                job = scope.launch { carryOut(ax, wish) }
            }
        }
    }

    /** Does what was asked and says what there is to say. */
    private suspend fun carryOut(ax: SkydiveWindows, wish: Asked) {
        val began = SystemClock.elapsedRealtime()
        outcome = "working"
        val message = try {
            connected(ax)
            withContext(Dispatchers.IO) {
                val server = ModelServer(ax)
                val ways = Ways(File(ax.noBackupFilesDir, "ways.jsonl"), "${Build.MODEL} / Android ${Build.VERSION.SDK_INT}")
                // Durations and kinds of steps only: requests, screens and answers stay out of the log.
                // A stopped request may still wait for the model or the phone: it must not go on inside the next one.
                Agent({ order -> synchronized(ax.hands) { ensureActive(); ax.hands.ask(order) } },
                    { messages, think -> ensureActive(); server.ask(messages, think) }, ways) { Log.i(TAG, it) }.run(wish.first) { wish.words }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerFailure) {
            e.message
        } catch (e: Exception) {
            Log.w(TAG, "Request failed", e)
            "Something went wrong, so I stopped."
        }
        currentCoroutineContext().ensureActive()
        outcome = if (message == null) "done" else "said: $message"
        tell(ax, message)
        doneAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "finished ${if (message == null) "silently" else "with a message"} in ${SystemClock.elapsedRealtime() - began} ms")
    }

    private suspend fun tell(ax: SkydiveWindows, message: String?) {
        val order = if (message == null) JSONObject().put("op", "end") else JSONObject().put("op", "say").put("text", message)
        withContext(Dispatchers.IO) { ax.hands.ask(order.put("stay", voice)) }
    }

    private suspend fun connected(context: Context) {
        Tailnet.resume(context)
        withTimeoutOrNull(CONNECT_MS) { Tailnet.state.first { it is TailnetState.Running } }
            ?: throw ServerFailure("Tailscale isn’t connected.")
    }

    /**
     * The end of the session, by whoever: nothing is pressed or heard any more, whatever the model still answers.
     * A [reason] stays on Home and is said by a Toast, or by the end pill when the session ran out of time.
     * A request that ran to its end leaves the cursor to Hands, which closes it after what it says.
     */
    fun end(reason: String? = null, timedOut: Boolean = false, cursor: Boolean = true) {
        if (!active) return
        val ax = SkydiveWindows.instance
        val talked = voice
        number = 0
        voice = false
        connecting = false
        muted = false
        newest = ++said
        limit?.cancel()
        job?.cancel()
        job = null
        if (outcome == "working") outcome = "stopped"
        // The end pill says why when the session ran out of time; otherwise the cursor simply goes.
        if (cursor) { if (timedOut && reason != null) ax?.hands?.over(reason) else ax?.hands?.stop() }
        running.value = false
        val app = ax?.applicationContext ?: return
        if (talked) app.stopService(Intent(app, ListenService::class.java))
        // A session that was cut short does not count as one he finished.
        if (reason == null) StartWidget.sessionCompleted(app)
        changed(app, reason)
        if (reason != null && !timedOut) Toast.makeText(app, reason, Toast.LENGTH_SHORT).show()
    }

    private fun changed(app: Context, message: String? = null) {
        StartWidget.refresh(app)
        MainActivity.update(message)
    }

    private const val TAG = "Ride"
    private const val CONNECT_MS = 10_000L
    private const val FOLLOWS_MS = 30_000L
}

/**
 * The interface for other programs; the README describes it. The manifest lets only holders of DUMP use it, which are
 * adb and the system: whoever may send requests can operate the whole phone.
 */
class RequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text")
        if (intent.getBooleanExtra("stop", false)) Ride.end()
        else if (text != null && !Ride.start(text)) {
            resultCode = 0
            resultData = if (SkydiveWindows.instance == null) "app control is off" else if (Ride.active) "busy" else "empty request"
            return
        }
        resultCode = 1
        resultData = if (text != null) "started" else Ride.outcome
    }
}

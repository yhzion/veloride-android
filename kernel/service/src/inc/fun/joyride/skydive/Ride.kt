package inc.`fun`.joyride.skydive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.ModelServer
import inc.`fun`.joyride.ServerFailure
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
    /** The microphone is open, and one request may follow another. */
    internal var voice = false
        private set
    /** What became of the latest request, for the program that sent it. */
    internal var outcome = "idle"
        private set
    private var idle: Job? = null
    /** Sentences are numbered as they are said. Recognition may finish in another order, and after the session it was for. */
    private var said = 0
    /** Nothing said before this one is carried out any more. */
    private var newest = 0

    /** Whether the one [request] has begun: not without app control, nor while a session lasts. */
    fun start(request: String): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active || request.isBlank()) return false
        val app = ax.applicationContext
        running.value = true
        changed(app)
        job = scope.launch {
            carryOut(ax, request.trim())
            finish(app)
            StartWidget.sessionCompleted(app)
        }
        return true
    }

    /** Whether listening has begun. The caller is on screen and has seen to the microphone permission. */
    fun listen(): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active) return false
        val app = ax.applicationContext
        voice = true
        running.value = true
        changed(app)
        app.startForegroundService(Intent(app, ListenService::class.java))
        Tailnet.resume(app)
        scope.launch {
            withContext(Dispatchers.IO) { ax.hands.ask(JSONObject().put("op", "greet")) }
            // Stopped while the greeting was on its way.
            if (!active) ax.hands.stop()
        }
        waitForWords()
        return true
    }

    /** Nobody talks to it any more: the microphone does not stay open for ever. */
    private fun waitForWords() {
        idle?.cancel()
        idle = scope.launch {
            do delay(IDLE_MS) while (job?.isActive == true)
            end()
        }
    }

    /** Something was said. What is still being done gives way to it, but not to a sound without words. */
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
            newest = mine
            waitForWords()
            if (job?.isActive == true) ax.hands.stop()
            // Not waited for: it may still be asking the model, but touches nothing any more.
            job?.cancel()
            job = scope.launch { carryOut(ax, text) }
        }
    }

    /** Does [request] and says what there is to say. */
    private suspend fun carryOut(ax: SkydiveWindows, request: String) {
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
                    { messages, think -> ensureActive(); server.ask(messages, think) }, ways) { Log.i(TAG, it) }.run(request)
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

    /** The user's stop: nothing is pressed or heard any more, whatever the model still answers. */
    fun end() {
        if (!active) return
        val talked = voice
        voice = false
        newest = ++said
        idle?.cancel()
        val ax = SkydiveWindows.instance
        ax?.hands?.stop()
        job?.cancel()
        if (outcome == "working") outcome = "stopped"
        val app = ax?.applicationContext ?: return run { running.value = false }
        if (talked) app.stopService(Intent(app, ListenService::class.java))
        finish(app)
        if (talked) StartWidget.sessionCompleted(app)
    }

    private fun finish(app: Context) {
        job = null
        running.value = false
        changed(app)
    }

    private fun changed(app: Context) {
        StartWidget.refresh(app)
        MainActivity.update()
    }

    private const val TAG = "Ride"
    private const val CONNECT_MS = 10_000L
    private const val IDLE_MS = 180_000L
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

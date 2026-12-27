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

/** One request being carried out. Main thread only. */
object Ride {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = MutableStateFlow(false)
    private var job: Job? = null
    val session = running.asStateFlow()
    val active get() = running.value

    /** False when the app control isn't connected; otherwise [request] has begun. */
    fun start(request: String): Boolean {
        val ax = SkydiveWindows.instance ?: return false
        if (active || request.isBlank()) return !active
        val app = ax.applicationContext
        running.value = true
        changed(app)
        val began = SystemClock.elapsedRealtime()
        job = scope.launch {
            val message = try {
                Tailnet.resume(app)
                withTimeoutOrNull(CONNECT_MS) { Tailnet.state.first { it is TailnetState.Running } }
                    ?: throw ServerFailure("Tailscale isn’t connected.")
                withContext(Dispatchers.IO) {
                    val server = ModelServer(app)
                    val ways = Ways(File(app.noBackupFilesDir, "ways.jsonl"), "${Build.MODEL} / Android ${Build.VERSION.SDK_INT}")
                    // Durations and kinds of steps only: requests, screens and answers stay out of the log.
                    // A stopped request may still wait for the model: it must not go on inside the next one.
                    Agent({ order -> ensureActive(); ax.hands.ask(order) }, server::ask, ways) { Log.i(TAG, it) }.run(request.trim())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerFailure) {
                e.message
            } catch (e: Exception) {
                Log.w(TAG, "Request failed", e)
                "Something went wrong, so I stopped."
            }
            withContext(Dispatchers.IO) {
                ax.hands.ask(if (message == null) JSONObject().put("op", "end") else JSONObject().put("op", "say").put("text", message))
            }
            Log.i(TAG, "finished ${if (message == null) "silently" else "with a message"} in ${SystemClock.elapsedRealtime() - began} ms")
            finish(app)
            StartWidget.sessionCompleted(app)
        }
        return true
    }

    /** The user's stop: nothing is pressed any more, whatever the model still answers. */
    fun end() {
        if (!active) return
        SkydiveWindows.instance?.hands?.stop()
        job?.cancel()
        SkydiveWindows.instance?.let { finish(it.applicationContext) } ?: run { running.value = false }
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
}

/**
 * A request sent by a computer over adb instead of being typed on the phone:
 * `adb shell am broadcast -n io.github.yhzion.veloride/inc.fun.joyride.skydive.RequestReceiver --es text "'…'"`.
 * The manifest lets only holders of DUMP send it, which are adb and the system.
 */
class RequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text").orEmpty()
        resultCode = if (Ride.start(text)) 1 else 0
        resultData = when {
            SkydiveWindows.instance == null -> "app control is off"
            resultCode == 1 -> "started"
            else -> "busy or empty request"
        }
    }
}

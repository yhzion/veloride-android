package inc.`fun`.joyride

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Executors

/** The process-wide node in native/tailscale. Every call blocks. */
internal object TailnetNative {
    init { System.loadLibrary("tailnet") }

    /** Null once the node runs, also when it already did; otherwise why it could not start. */
    external fun start(dir: String, hostname: String): String?
    external fun stop()
    /** What [tailnetState] reads; null while no node runs. */
    external fun status(): String?
    /** Null when the control server confirmed it; otherwise the login is as it was. The node is closed either way. */
    external fun logout(): String?
    /** GET, or POST with a [body], to a device of the tailnet: the HTTP status as four bytes, then the answer. */
    external fun http(url: String, key: String, body: ByteArray?, timeoutMs: Int): ByteArray
    /** A handle for one [send], which [cancel] can end from any thread, also before it began. Each is [release]d. */
    external fun reserve(): Long
    external fun cancel(handle: Long)
    external fun release(handle: Long)
    /** [http] under a reserved [handle]. */
    external fun send(handle: Long, url: String, key: String, body: ByteArray?, timeoutMs: Int): ByteArray
}

internal sealed interface TailnetState {
    data object Off : TailnetState
    data object Starting : TailnetState
    /** The owner has to approve this phone at [url]. */
    data class NeedsLogin(val url: String) : TailnetState {
        // Whoever opens the address can add this phone to their tailnet.
        override fun toString() = "NeedsLogin"
    }
    /** The login ended while the node ran. Only a restart gives a new login page. */
    data object LoggedOut : TailnetState
    data class Running(val name: String, val ip: String) : TailnetState
    /** Signed in, but the tailnet does not let this phone through yet. */
    data class Blocked(val reason: String) : TailnetState
    data class Failed(val reason: String) : TailnetState
}

/** Only Tailscale's own pages are opened. */
internal fun trustedLoginPage(page: String): Boolean {
    val uri = runCatching { URI(page) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" && uri.port == -1 && uri.rawUserInfo == null &&
        (host == "tailscale.com" || host.endsWith(".tailscale.com"))
}

/** [joined]: the node has been on the tailnet since it started. */
internal fun tailnetState(status: JSONObject, joined: Boolean): TailnetState {
    fun JSONArray?.strings() = List(this?.length() ?: 0) { this!!.getString(it) }
    val health = status.optJSONArray("health").strings()
    // tailscale.com v1.106.6, health/healthmsg.
    if (health.any { "this node is locked out" in it })
        return TailnetState.Blocked("Tailnet Lock is on. Sign this phone from a trusted device.")
    if (health.any { "tailnet requires logging to be enabled" in it })
        return TailnetState.Blocked("This tailnet requires logs to be sent to Tailscale, which Veloride doesn’t do.")
    val page = status.optString("authUrl")
    return when (status.optString("state")) {
        "Running" -> TailnetState.Running(status.optString("name").trimEnd('.').substringBefore('.'),
            status.optJSONArray("ips").strings().firstOrNull().orEmpty())
        "NeedsLogin" -> when {
            page.isEmpty() -> if (joined) TailnetState.LoggedOut else TailnetState.Starting
            trustedLoginPage(page) -> TailnetState.NeedsLogin(page)
            else -> TailnetState.Failed("The login address wasn’t Tailscale’s, so it wasn’t opened.")
        }
        "NeedsMachineAuth" -> TailnetState.Blocked("An admin of this tailnet has to approve this phone.")
        "Stopped" -> TailnetState.Failed("The connection was stopped.")
        else -> TailnetState.Starting
    }
}

/** Whether to connect: [job] is null before the first start, and has ended when a start failed. */
internal fun resumes(enabled: Boolean, job: Job?) = enabled && job?.isActive != true

/** One connection, including a possible request to open the login page for this start. Main thread only. */
internal abstract class TailnetConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected abstract val current: MutableStateFlow<TailnetState>
    private var loginRequested = false
    private var job: Job? = null
    val state: StateFlow<TailnetState> by lazy { current.asStateFlow() }

    abstract fun enabled(context: Context): Boolean
    protected abstract fun setEnabled(context: Context, enabled: Boolean)
    protected abstract suspend fun start(app: Context, restart: Boolean): String?
    protected abstract suspend fun poll()
    protected abstract suspend fun stop()
    protected abstract suspend fun logout(): String?

    /** Reconnect an app that has logged in before. */
    fun resume(context: Context) {
        if (resumes(enabled(context), job)) run(context.applicationContext, restart = false)
    }

    fun logIn(context: Context) {
        setEnabled(context, true)
        run(context.applicationContext, restart = true)
    }

    fun takeLoginRequest(): Boolean {
        if (!loginRequested || current.value !is TailnetState.NeedsLogin) return false
        loginRequested = false
        return true
    }

    /** Give up a login that was not finished. */
    fun cancel(context: Context) {
        setEnabled(context, false)
        job?.cancel()
        publish(TailnetState.Off)
        job = scope.launch { stop() }
    }

    fun logOut(context: Context, failed: () -> Unit) {
        val app = context.applicationContext
        job?.cancel()
        loginRequested = false
        publish(TailnetState.Starting)
        job = scope.launch {
            val failure = logout()
            if (failure == null) {
                setEnabled(app, false)
                publish(TailnetState.Off)
            } else {
                failed()
                run(app, restart = false)
            }
        }
    }

    private fun run(app: Context, restart: Boolean) {
        job?.cancel()
        // Only logIn requests a restart. A reconnect must never open a browser by itself.
        loginRequested = restart
        publish(TailnetState.Starting)
        job = scope.launch {
            val failure = start(app, restart)
            if (failure != null) return@launch publish(TailnetState.Failed("Tailscale couldn’t start on this phone."))
            poll()
        }
    }

    protected fun publish(next: TailnetState) {
        // A stopped activity may never see this state before the next start replaces it.
        if (next !is TailnetState.Starting && next !is TailnetState.NeedsLogin) loginRequested = false
        if (current.value == next) return
        current.value = next
        // The kind only: names and addresses stay out of the log.
        Log.i("Tailnet", next.javaClass.simpleName)
    }
}

/** This app's own device on a tailnet, independent of the Tailscale app and of Android's VPN. */
internal object Tailnet : TailnetConnection() {
    override val current = MutableStateFlow<TailnetState>(TailnetState.Off)
    // One thread: a stop has finished before the next start touches the same directory.
    private val native = Executors.newSingleThreadExecutor { Thread(it, "tailnet") }.asCoroutineDispatcher()

    private fun prefs(context: Context) = context.getSharedPreferences("tailnet", Context.MODE_PRIVATE)
    override fun enabled(context: Context) = prefs(context).getBoolean("enabled", false)
    override fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
    }

    override suspend fun start(app: Context, restart: Boolean) = withContext(native) {
        if (restart) TailnetNative.stop()
        TailnetNative.start(File(app.noBackupFilesDir, "tailnet").path, hostname(Build.MODEL))
    }

    override suspend fun poll() {
        var joined = false
        while (true) {
            val status = withContext(native) { TailnetNative.status() }
            if (status != null) publish(tailnetState(JSONObject(status), joined))
            joined = joined || current.value is TailnetState.Running
            delay(if (current.value is TailnetState.Running) 5_000 else 1_000)
        }
    }

    override suspend fun stop() = withContext(native) { TailnetNative.stop() }
    override suspend fun logout() = withContext(native) { TailnetNative.logout() }
}

internal fun hostname(model: String) =
    ("veloride-" + model.lowercase().replace(Regex("[^a-z0-9]+"), "-")).trim('-').take(63).trimEnd('-')

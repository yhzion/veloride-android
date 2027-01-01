package inc.`fun`.joyride.tasks

import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import inc.`fun`.joyride.ModelServer
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.skydive.Ride
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.TaskServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Neither an Android result nor a delayed server start can outlive this particular owner decision. */
internal class LocalConsent(private val now: () -> Long) {
    private enum class Phase { QUESTION, CONSENT, PREPARING, DONE }
    private var phase = Phase.QUESTION
    private var since = now()
    private var cleanup: (() -> Unit)? = null
    val asking get() = phase == Phase.QUESTION
    val waiting get() = phase == Phase.CONSENT
    val done get() = phase == Phase.DONE
    val remaining get() = 90_000L - (now() - since)

    fun allow(): Boolean {
        if (!asking || now() - since !in 1_000L until 90_000L) return false
        phase = Phase.CONSENT
        since = now()
        return true
    }

    fun granted(): Boolean {
        if (!waiting || remaining <= 0) return false
        phase = Phase.PREPARING
        return true
    }

    fun own(stop: () -> Unit): Boolean {
        if (phase != Phase.PREPARING || cleanup != null || remaining <= 0) {
            stop()
            return false
        }
        cleanup = stop
        return true
    }

    fun transfer(): Boolean {
        if (cleanup == null || remaining <= 0) return false
        cleanup = null
        phase = Phase.DONE
        return true
    }

    fun cancel() {
        phase = Phase.DONE
        val stop = cleanup
        cleanup = null
        stop?.invoke()
    }
}

/** Standard, in the caller's task. No saved approval, consent, invitation or route through the pairing UI. */
class LocalTaskActivity : ComponentActivity() {
    private val approval = LocalConsent(SystemClock::elapsedRealtime)
    private lateinit var question: VelodyPeer.Question
    private var page: AlertDialog? = null
    private var timeout: Job? = null

    // Android delivers this before resume. Don't start a foreground service while still paused.
    private var grant: Intent? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setRecentsScreenshotEnabled(false)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val client = VelodyPeer.caller(this) ?: return finish()
        val parsed = try { VelodyPeer.parse(intent, packageName, client) } catch (_: RuntimeException) { null }
        if (parsed == null) {
            val launch = try { intent.getStringExtra("launch")?.takeIf { it.length == 32 } } catch (_: RuntimeException) { null }
            setResult(RESULT_CANCELED, Intent().putExtra("launch", launch.orEmpty()).putExtra("reason", "invalid"))
            return finish()
        }
        question = parsed
        if (state != null) return cancel("expired")
        if (!available()) return
        armTimeout()
        showQuestion()
    }

    private fun available(): Boolean {
        if (approval.done || isFinishing || isDestroyed) return false
        val lock = getSystemService(KeyguardManager::class.java)
        when {
            approval.remaining <= 0 -> cancel("expired")
            lock.isKeyguardLocked || lock.isDeviceLocked || !getSystemService(PowerManager::class.java).isInteractive -> cancel("locked")
            Ride.active -> cancel("busy")
            SkydiveWindows.instance == null || !Tailnet.enabled(this) || !ModelServer(applicationContext, null).ready -> cancel("setup")
            else -> return true
        }
        return false
    }

    private fun armTimeout() {
        timeout?.cancel()
        timeout = lifecycleScope.launch {
            delay(approval.remaining)
            cancel("expired")
        }
    }

    private fun showQuestion() {
        page?.dismiss()
        page = taskSheet(question, { cancel("declined") }, ::allow)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::question.isInitialized && approval.asking && available()) showQuestion()
    }

    private fun allow() {
        if (page?.isShowing != true || !available() || !approval.allow()) return
        page?.dismiss()
        page = null
        armTimeout()
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()), SHARE)
        } catch (_: RuntimeException) {
            cancel("share")
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SHARE || !approval.waiting || !available()) return
        if (result != RESULT_OK || data == null || !approval.granted()) return cancel("share")
        grant = data
    }

    private fun prepare(data: Intent) {
        lifecycleScope.launch {
            var opened: TaskServer? = null
            try {
                withContext(Dispatchers.IO) { opened = TaskServer.open(applicationContext, remote = false) }
                if (!available()) return@launch
                val handoff = question.handoff
                val task = TextTask(applicationContext, checkNotNull(opened), handoff)
                opened = null
                if (!approval.own(task::stop)) return@launch cancel("expired")
                val invitation = task.shareLocal(data) ?: return@launch cancel("share")
                if (isFinishing || isDestroyed || approval.done) return@launch
                if (VelodyPeer.caller(this@LocalTaskActivity) != handoff.client) return@launch finish()
                val answer = Intent().putExtra("launch", handoff.launch).putExtra("invitation", invitation)
                if (!approval.transfer()) return@launch cancel("expired")
                setResult(RESULT_OK, answer)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cancel("share")
            } finally {
                opened?.close()
                approval.cancel()
            }
        }
    }

    private fun cancel(reason: String) {
        if (approval.done) return
        val waiting = approval.waiting
        grant = null
        approval.cancel()
        if (waiting) finishActivity(SHARE)
        if (::question.isInitialized) setResult(RESULT_CANCELED,
            Intent().putExtra("launch", question.handoff.launch).putExtra("reason", reason))
        finish()
    }

    override fun onResume() {
        super.onResume()
        // Android delivers a result before resume. Never leave a missing result armed for a later grant.
        if (approval.waiting) cancel("share")
        grant?.let {
            grant = null
            if (available()) prepare(it)
        }
    }

    override fun onPause() {
        if (!isFinishing && !approval.waiting) cancel(if (approval.asking) "declined" else "share")
        super.onPause()
    }

    override fun onStop() {
        if (!isFinishing) cancel("share")
        super.onStop()
    }

    override fun onDestroy() {
        page?.dismiss()
        approval.cancel()
        super.onDestroy()
    }

    private companion object {
        const val SHARE = 1
    }
}

package inc.`fun`.joyride.tasks

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import inc.`fun`.joyride.skydive.Review
import inc.`fun`.joyride.skydive.Ride
import inc.`fun`.joyride.skydive.TaskControl
import inc.`fun`.joyride.skydive.TaskServer
import inc.`fun`.joyride.skydive.TaskSession
import inc.`fun`.joyride.skydive.TextResult
import inc.`fun`.joyride.skydive.TextRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

internal class TextTask(context: Context, private val server: TaskServer) : TextRun, TaskControl {
    private val lock = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    private fun locked() = lock.isKeyguardLocked || lock.isDeviceLocked
    private val main = Handler(Looper.getMainLooper())
    private val session = TaskSession(this, SystemClock::elapsedRealtime, ::showReview, ::stop, ::locked)
    /** The screen is shared for this task. That ends with the task; the server stays for its client to read how it ended. */
    private var riding = false
    private val check = object : Runnable {
        override fun run() {
            if (current !== this@TextTask) return
            if (!session.expire()) main.postDelayed(this, 1000)
        }
    }

    fun invitation() = "vr1:${server.address}:${server.port}:${server.pin}:${session.invitation()}"

    fun share(consent: Intent): Boolean {
        if (current?.riding == true || Ride.active || session.expire()) return false
        current?.close()
        current = this
        riding = true
        if (!Ride.shareText(consent, this)) {
            close()
            return false
        }
        main.post(check)
        return true
    }

    override fun ready() {
        if (current !== this || session.expire()) return
        try {
            server.serve({ frame ->
                runBlocking(Dispatchers.Main.immediate) {
                    session.exchange(frame)
                }
            }, { main.post { stop() } })
        } catch (_: IllegalStateException) {
            stop()
        }
    }

    override fun start(goal: String) = Ride.startText(this, goal)
    override fun pause() = Ride.pauseText(this)
    override fun guide(text: String) = Ride.guideText(this, text)
    override fun cancel() = Ride.cancelText(this)
    override fun progressed(count: Int) = session.progressed(count)
    override fun finished(result: TextResult) = session.finished(result)

    private fun showReview() {
        if (current !== this) return
        pending.value = session.review
        // Later, not within the call that has just ended the task.
        if (session.over) main.post { if (riding) Ride.end() }
    }

    private fun stop() {
        if (riding) Ride.end()
        close()
    }

    override fun closed() {
        riding = false
        if (!session.over) close()
    }

    private fun close() {
        session.close()
        main.removeCallbacks(check)
        if (current === this) {
            current = null
            pending.value = null
        }
        server.close()
    }

    companion object {
        private var current: TextTask? = null
        private val pending = MutableStateFlow<Review?>(null)
        val review = pending.asStateFlow()

        fun canDecide(request: Review): Boolean {
            val task = current ?: return false
            return !task.session.expire() && task.session.review === request
        }

        fun decide(request: Review, allow: Boolean) {
            current?.session?.decide(request, allow)
        }
    }
}

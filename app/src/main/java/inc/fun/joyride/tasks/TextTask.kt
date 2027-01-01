package inc.`fun`.joyride.tasks

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import inc.`fun`.joyride.skydive.Handoff
import inc.`fun`.joyride.skydive.Review
import inc.`fun`.joyride.skydive.Ride
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.TaskControl
import inc.`fun`.joyride.skydive.TaskServer
import inc.`fun`.joyride.skydive.TaskSession
import inc.`fun`.joyride.skydive.TextResult
import inc.`fun`.joyride.skydive.TextRun
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

internal class TextTask(context: Context, private val server: TaskServer, handoff: Handoff? = null) : TextRun, TaskControl {
    override val avoid = handoff?.client
    private val serving = handoff?.let { CompletableDeferred<Boolean>() }
    private val lock = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    private fun locked() = lock.isKeyguardLocked || lock.isDeviceLocked
    private val main = Handler(Looper.getMainLooper())
    private val session = TaskSession(this, SystemClock::elapsedRealtime, ::showReview, ::stop, ::locked, handoff)
    /** The screen is shared for this task. That ends with the task; the server stays for its client to read how it ended. */
    private var riding = false
    private val check = object : Runnable {
        override fun run() {
            if (current !== this@TextTask) return
            if (!session.expire()) main.postDelayed(this, 1000)
        }
    }

    fun invitation() = "vr1:${server.address}:${server.port}:${server.pin}:${session.invitation()}"

    /** Starting the foreground service is not evidence that Android has supplied a live projection. */
    suspend fun shareLocal(consent: Intent): String? {
        val ready = checkNotNull(serving)
        if (!share(consent) || !ready.await() || current !== this || !riding || session.expire()) return null
        return invitation()
    }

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
            val started = server.serve({ frame ->
                runBlocking(Dispatchers.Main.immediate) {
                    session.exchange(frame)
                }
            }, { main.post { stop() } })
            if (started) serving?.complete(true) else stop()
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
        if (session.over) main.post {
            if (current !== this || session.expire()) return@post
            if (riding) Ride.end()
            // closed() retained the authenticated result for polling. Return only after projection.stop().
            val client = session.returnTo ?: return@post
            val ax = SkydiveWindows.instance ?: return@post
            if (current === this && !Ride.active && !locked() && VelodyPeer.matches(ax, client)) {
                ax.resumeTask(client, returnToCaller = true)
            }
        }
    }

    fun stop() {
        if (current === this && riding) Ride.end()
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
        serving?.complete(false)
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

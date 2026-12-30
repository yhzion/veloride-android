package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lets what the owner says reach the request that is being carried out. The main thread holds, releases and stops.
 * Between attempts, only the thread that carries the request out takes a new ticket and new calls, with [refresh]:
 * reading [ticket] or [calls] never renews them, so that nothing begun before he spoke passes for what came after.
 */
internal class Steering {
    val gate = DispatchGate()
    private val lock = ReentrantLock()
    /** Signalled by the last release and by a stop. Waiting for it gives up [lock]. */
    private val free = lock.newCondition()
    private var holds = 0

    @Volatile var calls = VoiceCall()
        private set
    @Volatile var ticket: DispatchGate.Ticket = gate.ticket()
        private set
    @Volatile var stopped = false
        private set
    val held: Boolean get() = lock.withLock { holds > 0 }

    /** He may be saying something: no further input, and what was asked of the model is given up. */
    fun hold() {
        lock.withLock {
            holds++
            gate.hold()
            calls.cancel()
        }
    }

    fun release() {
        lock.withLock {
            if (holds == 0) return
            holds--
            gate.release()
            if (holds == 0) free.signalAll()
        }
    }

    fun stop() {
        lock.withLock {
            stopped = true
            gate.stop()
            calls.cancel()
            free.signalAll()
        }
    }

    /** Blocks while he is speaking and not stopped. Interruptible. Never for the main thread. */
    fun awaitRelease() {
        lock.withLock { while (!stopped && holds > 0) free.await() }
    }

    /** Binds the next attempt. False while he is speaking and once stopped. No hold can come between the check and the binding. */
    fun refresh(): Boolean = lock.withLock {
        if (stopped || holds > 0) return false
        if (calls.cancelled) calls = VoiceCall()
        if (!ticket.valid()) ticket = gate.ticket()
        ticket.valid()
    }
}

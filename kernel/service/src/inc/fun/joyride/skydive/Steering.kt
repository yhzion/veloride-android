package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall

/**
 * Lets what the owner says reach the request that is being carried out. The main thread holds, releases and stops.
 * Between attempts, only the thread that carries the request out takes a new ticket and new calls, with [refresh]:
 * reading [ticket] or [calls] never renews them, so that nothing begun before he spoke passes for what came after.
 */
internal class Steering {
    val gate = DispatchGate()
    private var holds = 0

    @Volatile var calls = VoiceCall()
        private set
    @Volatile var ticket: DispatchGate.Ticket = gate.ticket()
        private set
    @Volatile var stopped = false
        private set
    @get:Synchronized val held: Boolean get() = holds > 0

    /** He may be saying something: no further input, and what was asked of the model is given up. */
    @Synchronized fun hold() {
        holds++
        gate.hold()
        calls.cancel()
    }

    @Synchronized fun release() {
        if (holds == 0) return
        holds--
        gate.release()
    }

    @Synchronized fun stop() {
        stopped = true
        gate.stop()
        calls.cancel()
    }

    /** Binds the next attempt. False while he is speaking and once stopped. No hold can come between the check and the binding. */
    @Synchronized fun refresh(): Boolean {
        if (stopped || holds > 0) return false
        if (calls.cancelled) calls = VoiceCall()
        if (!ticket.valid()) ticket = gate.ticket()
        return ticket.valid()
    }
}

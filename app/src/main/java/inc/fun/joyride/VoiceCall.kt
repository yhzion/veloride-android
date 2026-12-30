package inc.`fun`.joyride

/** A request to a server that the owner's later words ended. The server did not fail, so this is no [ServerFailure]. */
internal class VoiceInterrupted : RuntimeException("Voice call interrupted")

/**
 * The requests to servers made for one thing the owner says, or for one attempt to carry it out. [cancel] ends those
 * under way and refuses later ones, for good. It touches no request of another group.
 */
internal class VoiceCall {
    /** How to end what is under way. Locked for the list only, never while a request runs. */
    private val aborts = mutableListOf<() -> Unit>()

    @Volatile var cancelled = false
        private set

    /** From any thread. It waits for no request. */
    fun cancel() {
        val running = synchronized(aborts) {
            cancelled = true
            aborts.toList().also { aborts.clear() }
        }
        running.forEach { it() }
    }

    /** [work] blocks. Once cancelled it ends in [VoiceInterrupted], whether it returned or failed. */
    fun <T> guard(work: () -> T): T {
        ensureLive()
        val result = try { work() } catch (e: Exception) {
            ensureLive()
            throw e
        }
        ensureLive()
        return result
    }

    /**
     * One request by a handle of its own: [cancel] reaches it through [abort] from before it is sent, and it is
     * released however it ends. What [send] returns is passed on even when cancelled meanwhile, so that it can still
     * be traced: the [guard] around all of it then throws.
     */
    fun request(reserve: () -> Long, abort: (Long) -> Unit, release: (Long) -> Unit, send: (Long) -> ByteArray): ByteArray {
        ensureLive()
        val handle = reserve()
        try {
            val stop = { abort(handle) }
            synchronized(aborts) {
                ensureLive()
                aborts += stop
            }
            try {
                return send(handle)
            } finally {
                synchronized(aborts) { aborts -= stop }
            }
        } finally {
            release(handle)
        }
    }

    private fun ensureLive() {
        if (cancelled) throw VoiceInterrupted()
    }
}

/** [work] under [VoiceCall.guard]; as it is for whoever nobody cancels. */
internal fun <T> VoiceCall?.guarded(work: () -> T): T = if (this == null) work() else guard(work)

package inc.`fun`.joyride.skydive

internal class ReplyNotice(
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val current: (Any) -> Boolean,
    private val display: (Boolean) -> Unit
) {
    private class Pending(val revision: Any) {
        var cancel: (() -> Unit)? = null
        var shown = false
        var dead = false // terminal once fired or cleaned up
    }

    private var pending: Pending? = null

    fun begin(revision: Any) {
        if (!current(revision)) return
        val old = pending
        if (old != null && old.revision === revision) return
        if (old != null) cleanup(old)
        val p = Pending(revision)
        pending = p
        p.cancel = schedule(1200L) { fire(p) }
    }

    fun finish(revision: Any) {
        val p = pending ?: return
        if (p.revision !== revision) return
        pending = null
        cleanup(p)
    }

    fun cancel() {
        val p = pending ?: return
        pending = null
        cleanup(p)
    }

    private fun fire(p: Pending) {
        if (p.dead) return
        p.dead = true
        p.cancel = null
        if (pending !== p) return
        if (current(p.revision)) {
            p.shown = true
            display(true)
        }
    }

    private fun cleanup(p: Pending) {
        p.dead = true
        val c = p.cancel
        p.cancel = null
        c?.invoke()
        if (p.shown) {
            p.shown = false
            display(false)
        }
    }
}

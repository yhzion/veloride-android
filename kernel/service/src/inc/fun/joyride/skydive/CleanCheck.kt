package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** What a check makes of the screen, the worse the later. */
internal enum class Sight { CLEAN, UNREADABLE, PASSWORD }

/** A window of the screen; [front] is the active or the focused one. */
internal class Shown<N>(val type: Int, val front: Boolean, val root: () -> N?)

/** The nodes of a window, as far as a check asks about them. */
internal interface Nodes<N> {
    fun visible(node: N): Boolean
    fun password(node: N): Boolean
    fun count(node: N): Int
    fun child(node: N, index: Int): N?
}

/**
 * The picture shows the whole display, so every app window has to be readable, and so has whatever holds the
 * focus, which a system prompt for a password takes. Of the other windows, what can be read is read. A window
 * whose root has no child is not readable: Android gives no more than that of one that it keeps from this
 * service, password fields and all, and one drawn by hand looks the same.
 */
internal fun <N> sight(windows: List<Shown<N>>, nodes: Nodes<N>): Sight {
    var worst = if (windows.isEmpty()) Sight.UNREADABLE else Sight.CLEAN
    for (window in windows) {
        val must = window.front || window.type == AccessibilityWindowInfo.TYPE_APPLICATION
        // Without the focus, the field that a keyboard or an overlay is used on is in the window behind it.
        if (!must && (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    || window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)) continue
        val root = window.root()
        var found = if (root == null) Sight.UNREADABLE else nodes.under(root)
        if (root != null && found == Sight.CLEAN && nodes.count(root) == 0) found = Sight.UNREADABLE
        if (found == Sight.PASSWORD) return found
        if (must) worst = maxOf(worst, found)
    }
    return worst
}

private fun <N> Nodes<N>.under(node: N): Sight {
    if (visible(node) && password(node)) return Sight.PASSWORD
    var worst = Sight.CLEAN
    for (i in 0 until count(node)) {
        val child = child(node, i)
        val found = when {
            child == null -> Sight.UNREADABLE
            visible(child) -> under(child)
            else -> continue
        }
        if (found == Sight.PASSWORD) return found
        worst = maxOf(worst, found)
    }
    return worst
}

/** Whether an event can have brought up a field: a notification and new text in place cannot. */
internal fun redraws(type: Int, kinds: Int) = when (type) {
    AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> false
    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> kinds != AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
    else -> true
}

/**
 * Tells every open trace of a password field on the screen, and of a moment at which one could have come up that
 * was left unchecked. Each moment is owed a readable look that begins after it and ends within [WITHIN_MS]. Looks
 * run on their own thread, which exists only for open traces, and nothing that reports here waits for one.
 */
internal class CleanCheck(
    private val look: () -> Sight,
    private val thread: () -> Worker,
    private val clock: () -> Long,
) {
    constructor(ax: AccessibilityService) : this({ screen(ax) }, ::CheckThread, SystemClock::elapsedRealtime)

    /** Runs one task at a time, in the order given. */
    interface Worker {
        fun post(task: () -> Unit)
        /** Runs [task] after [ms], in place of the one that an earlier call left waiting. */
        fun wake(ms: Long, task: () -> Unit)
        /** Ends the thread once what was posted has run. */
        fun quit()
    }

    private class Watched(val spoil: (String) -> Unit) {
        var spoiled = false
        var done: (() -> Unit)? = null
    }

    private val traces = mutableListOf<Watched>()
    private var worker: Worker? = null
    /** Some trace can still be spoiled. */
    @Volatile private var watching = false
    @Volatile private var reading = false
    private var looking = false
    /** The oldest moment that no look has begun after, and the oldest one that the running look is for. */
    private var owed = NONE
    private var covering = NONE
    /** No look begins before this: a pause after each one, except after the first that could not read. */
    private var rested = 0L
    /** The last look could not read. */
    private var unreadable = false

    /** Watches from now on for one trace; what it returns ends that with a last look, and then calls `done`. */
    @Synchronized fun begin(spoil: (reason: String) -> Unit): (done: () -> Unit) -> Unit {
        if (worker == null) worker = thread()
        val trace = Watched(spoil)
        traces.add(trace)
        watching = true
        moment()
        return { done -> end(trace, done) }
    }

    /** Hands has begun or finished reading the screen. No look begins while it reads. */
    fun reading(on: Boolean) {
        reading = on
        if (on || !watching) return
        synchronized(this) { if (owed == NONE) moment() else plan() }
    }

    /** Hands met a password field in what it read. */
    fun password() {
        if (watching) synchronized(this) { spoil("password") }
    }

    fun happened(event: AccessibilityEvent) {
        if (watching) happened(event.eventType, event.contentChangeTypes, event.isPassword)
    }

    /** An event of a password field is that field met, also where it brings nothing new: typing is new text only. */
    fun happened(type: Int, kinds: Int, password: Boolean) {
        if (password) password() else if (redraws(type, kinds)) changed()
    }

    /** The screen may show something else now. */
    @Synchronized fun changed() = moment()

    @Synchronized private fun end(trace: Watched, done: () -> Unit) {
        trace.done = done
        if (trace.spoiled) release(trace) else moment()
    }

    private fun moment() {
        if (!watching || owed != NONE) return
        owed = clock()
        plan()
    }

    private fun plan() {
        if (looking || !watching || owed == NONE) return
        val late = owed + WITHIN_MS + 1
        val at = if (reading) late else minOf(rested, late)
        worker!!.wake(maxOf(0, at - clock()), ::turn)
    }

    private fun turn() {
        val closing = synchronized(this) { start() } ?: return
        val began = clock()
        val sight = try { look() } catch (e: RuntimeException) { Sight.UNREADABLE }
        synchronized(this) { saw(sight, closing, began) }
    }

    /** Null if no look is to begin now, else the traces that had ended before it. */
    private fun start(): List<Watched>? {
        if (looking || !watching || owed == NONE) return null
        val now = clock()
        if (now - owed > WITHIN_MS) spoil("unchecked")
        else if (reading || now < rested) plan()
        else {
            looking = true
            covering = owed
            owed = NONE
            return traces.filter { it.done != null }
        }
        return null
    }

    private fun saw(sight: Sight, closing: List<Watched>, began: Long) {
        looking = false
        val now = clock()
        // A node that a moving screen takes away under a walk is most often missing from that walk only, so the
        // first look that could not read is followed by another at once. What it was for stays owed all the same.
        rested = if (sight == Sight.UNREADABLE && !unreadable) now else now + PAUSE_MS
        unreadable = sight == Sight.UNREADABLE
        // NONE if all that this look was for have been spoiled meanwhile.
        val moment = covering
        covering = NONE
        if (watching) when {
            sight == Sight.PASSWORD -> spoil("password")
            moment == NONE -> Unit
            now - moment > WITHIN_MS -> spoil("unchecked")
            sight == Sight.CLEAN -> closing.forEach(::release)
            else -> owed = moment
        }
        plan()
        retire()
    }

    /** A spoiled trace needs no further look. */
    private fun spoil(reason: String) {
        unreadable = false
        val fresh = traces.filter { !it.spoiled }
        for (trace in fresh) {
            trace.spoiled = true
            worker!!.post { trace.spoil(reason) }
        }
        watching = false
        owed = NONE
        covering = NONE
        for (trace in fresh) if (trace.done != null) release(trace)
    }

    private fun release(trace: Watched) {
        traces.remove(trace)
        worker!!.post(trace.done!!)
        watching = traces.any { !it.spoiled }
        if (!watching) owed = NONE
        retire()
    }

    /** A look under way keeps the thread, so that there are never two. */
    private fun retire() {
        if (looking || traces.isNotEmpty()) return
        worker?.quit()
        worker = null
    }

    private companion object {
        const val WITHIN_MS = 2000L
        const val PAUSE_MS = 250L
        const val NONE = -1L
    }
}

private class CheckThread : CleanCheck.Worker {
    private val thread = HandlerThread("Clean check").apply { start() }
    private val handler = Handler(thread.looper)
    private var next: Runnable? = null

    override fun post(task: () -> Unit) { handler.post(task) }

    override fun wake(ms: Long, task: () -> Unit) {
        next?.let(handler::removeCallbacks)
        next = Runnable(task).also { handler.postDelayed(it, ms) }
    }

    override fun quit() { thread.quitSafely() }
}

private object LiveNodes : Nodes<AccessibilityNodeInfo> {
    override fun visible(node: AccessibilityNodeInfo) = node.isVisibleToUser
    override fun password(node: AccessibilityNodeInfo) = Hands.password(node)
    override fun count(node: AccessibilityNodeInfo) = node.childCount
    override fun child(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = node.getChild(index)
}

/** One look at every window, with nothing remembered from before. */
internal fun screen(ax: AccessibilityService): Sight {
    ax.clearCache()
    return sight(ax.windows.map { window ->
        Shown(window.type, window.isActive || window.isFocused) {
            window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)?.takeIf { it.windowId == window.id }
        }
    }, LiveNodes)
}

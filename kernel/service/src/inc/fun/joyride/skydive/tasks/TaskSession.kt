package inc.`fun`.joyride.skydive

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Nothing supplied on the wire can approve a request. Only the local owner sees these decisions. */
internal sealed class Review(val goal: String) {
    class Start(goal: String) : Review(goal)
    class Guide(goal: String, val approved: List<String>, val addition: String) : Review(goal)
    class Share(goal: String, val answer: String) : Review(goal)
}

internal interface TaskControl {
    fun start(goal: String): Boolean
    fun pause(): Boolean
    fun guide(text: String): Boolean
    fun cancel()
}

/** Created locally for one authenticated activity result. Never parsed from a network request. */
internal class Handoff(val goal: String, val client: String, val launch: String)

/** One projection, one controller, one operation. The host serializes all calls on the main thread. */
internal class TaskSession(
    private val control: TaskControl,
    private val now: () -> Long,
    private val changed: () -> Unit,
    private val revoke: () -> Unit,
    private val locked: () -> Boolean = { false },
    private val handoff: Handoff? = null,
) {
    private enum class State(val wire: String) {
        APPROVAL("approval"), RUNNING("running"), GUIDANCE("guidance"), SHARING("sharing"), VERIFIED("verified"), REPLY("reply"),
        BLOCKED("blocked"), UNCERTAIN("uncertain"), CANCELLED("cancelled"), DECLINED("declined");
        val terminal get() = this != APPROVAL && this != RUNNING && this != GUIDANCE && this != SHARING
    }

    private class Task(val id: String, val goal: String) {
        var state = State.APPROVAL
        var rev = 0
        var seq = 1
        var steps = 0
        var reply: String? = null
        var press = false
        var approved = emptyList<String>()

        fun status() = envelope().put("id", id).put("rev", rev).put("seq", seq).put("steps", steps)
            .put("state", state.wire).put("text", reply).put("reason", if (press) "press" else null).toString()
    }

    private val began = now()
    private var last = began
    private var failed = 0
    private var task: Task? = null
    private var token: String? = null
    private var invitation: String? = secret()
    private var closed = false
    var review: Review? = null
        private set

    fun invitation() = checkNotNull(invitation)

    /** The task has ended. All that is left is for its client to read how. */
    val over get() = task?.state?.terminal == true
    val returnTo get() = handoff?.client?.takeIf { task?.state == State.REPLY }

    fun expire(): Boolean {
        val at = now()
        val unused = handoff != null && task == null && at - began >= 15_000L
        if (!closed && (unused || locked() || at - began >= 600_000L || at - last >= 90_000L)) {
            close()
            revoke()
        }
        return closed
    }

    fun close() {
        if (closed) return
        closed = true
        invitation = null
        token = null
        review = null
        task = null
    }

    fun exchange(frame: String): String {
        if (expire()) return error("unavailable")
        val request = TaskRequest.parse(frame) ?: return error("invalid")
        val expected = if (request.op == "claim") invitation else token
        if (expected == null || !MessageDigest.isEqual(expected.toByteArray(), request.key.toByteArray())) {
            if (++failed >= 5) {
                close()
                revoke()
            }
            return error("denied")
        }
        last = now()
        if (request.op == "claim") {
            invitation = null
            val key = secret()
            token = key
            return envelope().put("token", key).toString()
        }
        val current = task
        if (request.op == "start") {
            if (handoff != null && request.text != handoff.goal) {
                close()
                revoke()
                return error("denied")
            }
            if (current != null) return if (current.id == request.id && current.goal == request.text) current.status() else error("busy")
            val created = Task(request.id, request.text)
            task = created
            if (handoff == null) {
                review = Review.Start(created.goal)
                changed()
            } else runApproved(created)
            return created.status()
        }
        if (current == null || current.id != request.id) return error("stale")
        when (request.op) {
            "status" -> Unit
            "cancel" -> if (!current.state.terminal) {
                transition(current, State.CANCELLED)
                control.cancel()
            }
            "guide" -> {
                if (current.state != State.RUNNING || review != null || current.rev != request.rev) return error("stale")
                if (current.rev >= 4) return error("busy")
                if (!control.pause()) return error("unavailable")
                current.rev++
                if (handoff == null) transition(current, State.GUIDANCE, Review.Guide(current.goal, current.approved, request.text))
                else runApproved(current, request.text)
            }
        }
        return current.status()
    }

    fun decide(pending: Review, allow: Boolean) {
        if (expire() || review !== pending) return
        val current = task ?: return
        if (!allow) {
            transition(current, State.DECLINED)
            control.cancel()
            return
        }
        when (pending) {
            is Review.Share -> {
                current.reply = pending.answer
                transition(current, State.REPLY)
            }
            is Review.Start -> runApproved(current)
            is Review.Guide -> {
                current.approved = pending.approved + pending.addition
                runApproved(current, pending.addition)
            }
        }
    }

    private fun runApproved(current: Task, clarification: String? = null) {
        transition(current, State.RUNNING)
        val accepted = if (clarification == null) control.start(current.goal) else control.guide(clarification)
        if (!accepted && !current.state.terminal) {
            transition(current, if (current.steps == 0) State.BLOCKED else State.UNCERTAIN)
            control.cancel()
        }
    }

    fun progressed(count: Int) {
        val current = task ?: return
        if (expire() || current.state != State.RUNNING && current.state != State.GUIDANCE || count <= current.steps) return
        current.steps = count
        current.seq++
    }

    fun finished(result: TextResult) {
        val current = task ?: return
        if (expire() || current.state != State.RUNNING || review != null) return
        when (result) {
            TextResult.Verified -> transition(current, State.VERIFIED)
            TextResult.Blocked -> transition(current, State.BLOCKED)
            TextResult.Press -> {
                current.press = true
                transition(current, State.BLOCKED)
            }
            TextResult.Uncertain -> transition(current, State.UNCERTAIN)
            is TextResult.Reply -> {
                val text = result.text
                if (!taskText(text) || sensitiveAnswer(text) || sensitive.containsMatchIn(text) || text.contains(token ?: return)) {
                    transition(current, State.BLOCKED)
                } else if (handoff != null) {
                    current.reply = text
                    transition(current, State.REPLY)
                } else transition(current, State.SHARING, Review.Share(current.goal, text))
            }
        }
    }

    private fun transition(current: Task, next: State, pending: Review? = null) {
        current.state = next
        current.seq++
        review = pending
        changed()
    }

    private companion object {
        val random = SecureRandom()
        fun secret() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        fun envelope() = JSONObject().put("v", 1)
        fun error(reason: String) = envelope().put("error", reason).toString()
        val sensitive = Regex("(?i)\\b(?:otp|password|passcode|bearer|pin)\\b|인증\\s*(?:번호|코드)|비밀번호|일회용|vr1:|(?<!\\d)\\d{5,}(?!\\d)|[a-zA-Z0-9_-]{40,}")
    }
}

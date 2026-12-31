package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.tasks.details
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskSessionTest {
    private val id = "1".repeat(32)
    private val goal = "테스트 일정에 ‘연습’을 비공개로 하나 추가해 줘"
    private val guide = "시작 시간은 두 시야"
    private val calls = mutableListOf<String>()
    private var now = 0L
    private var available = true
    private val owner = object : TaskControl {
        override fun start(goal: String): Boolean { calls += goal; return available }
        override fun pause(): Boolean { calls += "pause"; return available }
        override fun guide(text: String): Boolean { calls += text; return available }
        override fun cancel() { calls += "cancel" }
    }
    private var locked = false
    private val session = TaskSession(owner, { now }, {}, { calls += "stop" }, { locked })
    private val invite = session.invitation()
    private val token by lazy { call("claim", key = invite).getString("token") }

    private fun call(op: String, text: String? = null, key: String = token, who: String = id, rev: Int? = null): JSONObject {
        val frame = JSONObject().put("v", 1).put("op", op).put("key", key).put("text", text).put("rev", rev)
        if (op != "claim") frame.put("id", who)
        return JSONObject(session.exchange(frame.toString()))
    }

    private fun allow() = session.decide(checkNotNull(session.review), true)

    @Test fun onlyTheFirstClaimGetsACapabilityAndItCannotApproveTheTask() {
        assertNotEquals(invite, token)
        assertEquals("denied", call("claim", key = invite).getString("error"))
        assertEquals("denied", call("start", goal, key = invite).getString("error"))
        val status = call("start", goal)
        assertEquals("approval", status.getString("state"))
        assertFalse(status.toString().contains(goal))
        assertEquals("stale", call("status", who = "0".repeat(32)).getString("error"))
        assertEquals("busy", call("start", goal, who = "0".repeat(32)).getString("error"))
        assertEquals("busy", call("start", "다른 요청").getString("error"))
        assertEquals("stale", call("guide", guide, rev = 0).getString("error"))
        assertTrue(calls.isEmpty())
        session.decide(checkNotNull(session.review), false)
        assertEquals("declined", call("start", goal).getString("state"))
        assertEquals(listOf("cancel"), calls)
    }

    @Test fun duplicateStartsAndLostGuideAcknowledgmentsNeverRepeatWork() {
        call("start", goal)
        val start = checkNotNull(session.review)
        allow()
        assertEquals("running", call("start", goal).getString("state"))
        session.progressed(1)
        session.progressed(2)
        session.progressed(2)
        session.progressed(1)
        val pending = call("guide", guide, rev = 0)
        assertEquals(2, pending.getInt("steps"))
        assertEquals("guidance", pending.getString("state"))
        session.decide(start, true)
        session.finished(TextResult.Verified)
        assertEquals(1, call("status").getInt("rev"))
        assertEquals(listOf(goal, "pause"), calls)
        allow()
        assertEquals("stale", call("guide", guide, rev = 0).getString("error"))
        session.finished(TextResult.Verified)
        val end = call("cancel")
        assertEquals("verified", end.getString("state"))
        assertTrue(end.getInt("seq") > pending.getInt("seq"))
        assertEquals(listOf(goal, "pause", guide), calls)
    }

    @Test fun clarificationReviewSeparatesApprovedHistoryFromTheNewRequest() {
        call("start", goal)
        allow()
        val second = "목적지는 첫 번째 예시 장소야"
        val latest = "제목은 그대로 둬"
        call("guide", guide, rev = 0)
        val first = session.review as Review.Guide
        allow()
        call("guide", second, rev = 1)
        allow()
        call("guide", latest, rev = 2)
        val pending = session.review as Review.Guide
        assertEquals(listOf(guide, second), pending.approved)
        assertTrue(first.approved.isEmpty())
        assertTrue(pending.details().endsWith("Original task:\n$goal\n\nApproved clarification 1:\n$guide\n\nApproved clarification 2:\n$second\n\nNew clarification:\n$latest"))
        session.decide(first, true)
        assertSame(pending, session.review)
        val status = call("status").toString()
        for (privateText in listOf(goal, guide, second, latest)) assertFalse(status.contains(privateText))
        session.decide(pending, false)
        assertEquals(listOf(goal, "pause", guide, "pause", second, "pause", "cancel"), calls)
    }

    @Test fun stopWhileReviewingIgnoresBothALateApprovalAndALateCompletion() {
        call("start", goal)
        allow()
        call("guide", guide, rev = 0)
        val old = checkNotNull(session.review)
        call("cancel")
        session.decide(old, true)
        session.finished(TextResult.Verified)
        assertEquals("cancelled", call("cancel").getString("state"))
        assertEquals(listOf(goal, "pause", "cancel"), calls)
    }

    @Test fun aKeyguardBeforeApprovalRevokesTheSessionEvenIfThePhoneUnlocksAgain() {
        call("start", goal)
        val pending = checkNotNull(session.review)
        locked = true
        session.decide(pending, true)
        locked = false
        session.decide(pending, true)
        assertNull(session.review)
        assertEquals("unavailable", call("status").getString("error"))
        assertEquals(listOf("stop"), calls)
    }

    @Test fun aKeyguardWhileSharingDiscardsTheAnswerBeforeTheNextPoll() {
        call("start", goal)
        allow()
        session.finished(TextResult.Reply("예시 자료"))
        val share = session.review as Review.Share
        locked = true
        val denied = call("status")
        assertEquals("unavailable", denied.getString("error"))
        assertFalse(denied.has("text"))
        locked = false
        session.decide(share, true)
        assertNull(session.review)
        assertEquals("unavailable", call("status").getString("error"))
        assertEquals(listOf(goal, "stop"), calls)
    }

    @Test fun answerLeavesThePhoneOnlyWhenSeparatelyReleased() {
        val answer = "연습은 오후 두 시입니다."
        call("start", "연습은 몇 시야?")
        allow()
        session.finished(TextResult.Reply(answer))
        session.progressed(5)
        assertEquals(0, call("status").getInt("steps"))
        assertEquals("sharing", call("status").getString("state"))
        assertFalse(call("status").has("text"))
        val release = session.review as Review.Share
        assertEquals(answer, release.answer)
        assertEquals("stale", call("guide", guide, rev = 0).getString("error"))
        allow()
        val out = call("status")
        assertEquals(answer, out.getString("text"))
        assertEquals("reply", out.getString("state"))
        assertFalse(out.toString().contains(token))
    }

    @Test fun credentialsAndCodesCannotBeReleased() {
        call("start", "내용을 읽어 줘")
        allow()
        session.finished(TextResult.Reply("인증 번호 " + "3".repeat(6)))
        assertNull(session.review)
        assertEquals("blocked", call("status").getString("state"))
        assertFalse(call("status").has("text"))
    }

    @Test fun unavailableExecutionIsNotSuccess() {
        available = false
        call("start", goal)
        allow()
        assertEquals("blocked", call("status").getString("state"))
        assertEquals(listOf(goal, "cancel"), calls)
    }

    @Test fun uncertaintyDoesNotPermitAnotherSubmission() {
        call("start", goal)
        allow()
        session.finished(TextResult.Uncertain)
        assertEquals("uncertain", call("start", goal).getString("state"))
        assertEquals(listOf(goal), calls)
    }

    @Test fun aButtonLeftToTheOwnerIsToldAsSuchAndNothingElseIs() {
        call("start", goal)
        allow()
        assertFalse(session.over)
        session.finished(TextResult.Press)
        val out = call("status")
        assertEquals("blocked", out.getString("state"))
        assertEquals("press", out.getString("reason"))
        assertFalse(out.has("text"))
        for (result in listOf(TextResult.Blocked, TextResult.Uncertain, TextResult.Verified)) {
            val other = TaskSession(owner, { now }, {}, {})
            val key = JSONObject(other.exchange(JSONObject().put("v", 1).put("op", "claim").put("key", other.invitation()).toString())).getString("token")
            fun ask(op: String, text: String? = null) =
                JSONObject(other.exchange(JSONObject().put("v", 1).put("op", op).put("key", key).put("id", id).put("text", text).toString()))
            ask("start", goal)
            other.decide(checkNotNull(other.review), true)
            other.finished(result)
            assertFalse(ask("status").has("reason"))
        }
    }

    @Test fun aTaskThatHasEndedCanStillBeReadUntilTheSessionCloses() {
        call("start", goal)
        assertFalse(session.over)
        session.decide(checkNotNull(session.review), false)
        assertTrue(session.over)
        assertEquals("declined", call("status").getString("state"))
        now += 90_000
        assertEquals("unavailable", call("status").getString("error"))
        assertFalse(session.over)
    }

    @Test fun expiredApprovalCannotRunAndADeadSessionCannotBeReclaimed() {
        call("start", goal)
        val old = checkNotNull(session.review)
        now += 90_000
        session.decide(old, true)
        assertEquals(listOf("stop"), calls)
        assertEquals("unavailable", call("claim", key = invite).getString("error"))
        assertNull(session.review)
    }

    @Test fun aPollingClientCannotExtendTheAbsoluteLimit() {
        call("start", goal)
        repeat(9) { now += 60_000; assertEquals("approval", call("status").getString("state")) }
        now += 60_000
        assertEquals("unavailable", call("status").getString("error"))
        assertEquals(listOf("stop"), calls)
    }

    @Test fun repeatedWrongControllerAttemptsEndTheSession() {
        repeat(5) { assertEquals("denied", call("claim", key = "x".repeat(43)).getString("error")) }
        assertEquals("unavailable", call("claim", key = invite).getString("error"))
        assertEquals(listOf("stop"), calls)
    }

    @Test fun onlyOneStrictFlatRequestIsAdmitted() {
        val frame = JSONObject().put("v", 1).put("op", "start").put("key", token).put("id", id)
        val good = frame.put("text", "예시 \"줄\"\n테스트").toString()
        for (bad in listOf(good + "{}", "{\"v\":1," + good.drop(1), good.replace("\"v\":1", "\"v\":\"1\""),
            frame.put("text", "\u202E").toString(), frame.put("text", " ").toString(), frame.put("text", "x".repeat(1601)).toString(),
            frame.put("text", goal).put("coordinates", JSONObject()).toString(), "[".repeat(16000))) {
            assertEquals("invalid", JSONObject(session.exchange(bad)).getString("error"))
        }
        assertEquals("approval", JSONObject(session.exchange(good)).getString("state"))
        allow()
        assertEquals(listOf("예시 \"줄\"\n테스트"), calls)
    }
}

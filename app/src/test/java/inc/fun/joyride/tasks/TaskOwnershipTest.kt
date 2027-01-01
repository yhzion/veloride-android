package inc.`fun`.joyride.skydive

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskOwnershipTest {
    private var deliveries = 0
    private val actions = object : TaskControl {
        override fun start(goal: String): Boolean { deliveries++; return true }
        override fun pause() = true
        override fun guide(text: String): Boolean { deliveries++; return true }
        override fun cancel() = Unit
    }
    private fun session() = TaskSession(actions, { 0L }, {}, {})
    private fun TaskSession.claim() = JSONObject(exchange(JSONObject().put("key", invitation()).put("v", 1)
        .put("op", "claim").toString())).getString("token")
    private fun TaskSession.send(op: String, key: String, text: String? = null, rev: Int? = null) = JSONObject(exchange(
        JSONObject().put("op", op).put("id", "a".repeat(32)).put("key", key).put("text", text).put("v", 1).put("rev", rev).toString()))

    @Test fun theSameGoalAndIdOnANewLaunchNeverRecoverTheOldAuthorityOrLateAnswer() {
        val goal = "같은 요청"
        fun local(launch: Char) = TaskSession(actions, { 0L }, {}, {}, handoff = Handoff(goal, "example.client", launch.toString().repeat(32)))
        val old = local('a')
        val ticket = old.invitation()
        val key = old.claim()
        assertEquals("running", old.send("start", key, goal).getString("state"))
        old.send("cancel", key)
        old.finished(TextResult.Reply("늦은 답변"))
        assertEquals("cancelled", old.send("status", key).getString("state"))
        assertNull(old.returnTo)
        old.close()
        val next = local('b')
        val stale = JSONObject().put("v", 1).put("op", "claim").put("key", ticket)
        assertEquals("denied", JSONObject(next.exchange(stale.toString())).getString("error"))
        val fresh = next.claim()
        assertEquals("denied", next.send("start", key, goal).getString("error"))
        assertEquals(1, deliveries)
        next.send("start", fresh, goal)
        old.finished(TextResult.Reply("예전 답변"))
        assertEquals("running", next.send("status", fresh).getString("state"))
        next.finished(TextResult.Reply("새 답변"))
        val wrong = next.send("status", key)
        assertEquals("denied", wrong.getString("error"))
        assertFalse(wrong.has("text"))
        assertEquals("새 답변", next.send("status", fresh).getString("text"))
        assertEquals(2, deliveries)
    }

    @Test fun aKnownIdDoesNotTransferTheAuthorityOrAnswer() {
        val left = session()
        val right = session()
        val a = left.claim()
        val b = right.claim()
        left.send("start", a, "예시 정보를 찾아 줘")
        right.send("start", b, "두 번째 문서를 읽어 줘")
        val pending = checkNotNull(left.review)
        right.decide(pending, true)
        assertEquals(0, deliveries)
        left.decide(pending, true)
        left.finished(TextResult.Reply("예시 결과"))
        left.decide(checkNotNull(left.review), true)
        for (op in listOf("status", "cancel")) {
            val response = left.send(op, b)
            assertEquals("denied", response.getString("error"))
            assertFalse(response.has("text"))
        }
        assertEquals("예시 결과", left.send("status", a).getString("text"))
        assertEquals("approval", right.send("status", b).getString("state"))
        left.close()
        assertEquals("unavailable", left.send("status", a).getString("error"))
    }

    @Test fun oneApprovalCannotBeUsedTwiceOrBeyondTheClarificationLimit() {
        val link = session()
        val key = link.claim()
        link.send("start", key, "예시를 찾아 줘")
        link.decide(checkNotNull(link.review), true)
        repeat(4) { rev ->
            assertEquals("guidance", link.send("guide", key, "예시 $rev", rev).getString("state"))
            val step = checkNotNull(link.review)
            link.decide(step, true)
            link.decide(step, true)
        }
        assertEquals(5, deliveries)
        assertEquals("busy", link.send("guide", key, "예시 5", 4).getString("error"))
        assertEquals("running", link.send("status", key).getString("state"))
    }
}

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

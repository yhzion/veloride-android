package inc.`fun`.joyride.skydive

import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReplyCheckTest {
    private class Harness {
        val wish = Asked("로그인해 줘")
        var active = false
        private var observed: Asked.Revision? = null
        var cancelOnRead = false
        var changeOnFirstVerify = false
        val verifyResults = ArrayDeque<String>()
        val planAnswers = ArrayDeque<String>()

        fun hands(order: JSONObject): JSONObject {
            val op = order.getString("op")
            if (active && (op == "look" || op == "act")) {
                throw AssertionError("hands $op while checking")
            }
            return when (op) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "start", "look" -> JSONObject()
                    .put("look", 1)
                    .put("app", "Sample")
                    .put("package", "example.test")
                    .put("image", "picture")
                    .put("texts", JSONArray(listOf("본인 인증 필요")))
                    .put("elements", JSONArray())
                else -> error("unexpected op $op")
            }
        }

        fun checking(turn: Asked.Revision, on: Boolean) {
            assertNotEquals(on, active)
            if (on) {
                assertTrue(turn === wish.revision)
                observed = turn
            } else assertTrue(turn === observed)
            active = on
        }

        fun ask(messages: JSONArray, think: Boolean): String {
            val first = messages.getJSONObject(0).optString("content")
            val last = messages.getJSONObject(messages.length() - 1).optString("content")
            val verifying = first.startsWith("Independently check what Joy")
            return when {
                first.startsWith("Decide what the owner wants") -> {
                    assertFalse(active); "TASK"
                }
                first.startsWith("Read the current phone screen") -> {
                    assertTrue(active)
                    if (cancelOnRead) throw CancellationException()
                    "OBSERVED: 본인 인증 필요"
                }
                last.startsWith("Request to a phone assistant") -> {
                    assertTrue(active); "HAND"
                }
                verifying -> {
                    assertTrue(active)
                    assertTrue(think)
                    if (changeOnFirstVerify) {
                        changeOnFirstVerify = false
                        wish.change("다시", "로그인해 줘")
                    }
                    verifyResults.pollFirst() ?: "VERIFIED"
                }
                else -> {
                    assertFalse(active)
                    planAnswers.pollFirst() ?: "say 본인 인증은 직접 해 주세요."
                }
            }
        }

        fun agent() = Agent(::hands, ::ask, checking = ::checking)
    }

    @Test fun handOffVerifiedReturnsSayAndClearsNotice() {
        val h = Harness()
        h.verifyResults.add("VERIFIED")
        assertEquals("본인 인증은 직접 해 주세요.", h.agent().run(h.wish))
        assertFalse(h.active)
    }

    @Test fun unknownVerificationReturnsFallbackNotProposal() {
        val h = Harness()
        repeat(10) { h.verifyResults.add("UNKNOWN") }
        val result = h.agent().run(h.wish)
        assertNotNull(result)
        assertNotEquals("본인 인증은 직접 해 주세요.", result)
        assertFalse(h.active)
    }

    @Test fun revisionChangeDuringVerificationReplansAndAcceptsDifferent() {
        val h = Harness()
        val before = h.wish.revision
        h.planAnswers.add("say 첫 번째 답변")
        h.planAnswers.add("say 두 번째 답변")
        h.verifyResults.add("VERIFIED")
        h.verifyResults.add("VERIFIED")
        h.changeOnFirstVerify = true
        assertEquals("두 번째 답변", h.agent().run(h.wish))
        assertNotSame(before, h.wish.revision)
        assertFalse(h.active)
    }

    @Test fun cancellationInsideCheckEscapesAndClearsNotice() {
        val h = Harness()
        h.cancelOnRead = true
        try {
            h.agent().run(h.wish)
            fail("CancellationException expected")
        } catch (e: CancellationException) {
            assertFalse(h.active)
        }
    }
}

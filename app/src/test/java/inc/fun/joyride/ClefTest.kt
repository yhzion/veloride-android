package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.modelReply
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ClefTest {
    private val all = """{"model":"clef-2-bf16","answers":{"count":{"type":"choice","choice":"ALL","confidence":0.99,"probabilities":{"ALL":0.99,"MORE":0.01}}}}"""
    private val more = all.replace("\"choice\":\"ALL\"", "\"choice\":\"MORE\"").replace("\"ALL\":0.99,\"MORE\":0.01", "\"ALL\":0.01,\"MORE\":0.99")

    private fun panel(level: Int, look: Int) = JSONObject().put("package", "sample").put("app", "조절")
        .put("look", look).put("image", "synthetic").put("window", 9).put("windows", JSONArray(listOf(9)))
        .put("notificationPanel", false).put("truncated", false).put("texts", JSONArray(listOf("private note")))
        .put("elements", JSONArray().put(element("button", "크게", "")).put(element("slider", "높이", "range 0.0..10.0, value $level.0")))

    private fun element(role: String, name: String, state: String) = JSONObject().put("role", role).put("label", name)
        .put("head", name).put("state", state).put("x", 1).put("y", 2).put("doubt", "").put("beside", "")

    private inner class Scene(val goal: String = "한 칸 높여 줘") {
        val wish = Asked(goal)
        var look = 1
        var level = 5
        val events = mutableListOf<String>()
        var fresh: (JSONObject) -> Unit = {}
        var outcome: (JSONObject) -> Unit = {}
        var decision: ((JSONObject) -> String)? = { all }
        var verify: (Boolean) -> String = { "VERIFIED" }
        var countAnswer: String? = null
        var enough = 1
        var proposal: () -> String = { "tap \"크게\"" }

        fun run(): String? {
            val agent = Agent({ order ->
                when (order.getString("op")) {
                    "apps" -> JSONObject().put("apps", JSONArray())
                    "start" -> panel(level, look)
                    "look" -> panel(level, ++look).also { events += "look"; fresh(it) }
                    "act" -> {
                        val action = order.getJSONArray("steps").getJSONObject(0)
                        val what = action.getString("do")
                        assertEquals(look, order.getInt("look"))
                        events += "$what:$look"
                        if (what == "tap") level++
                        panel(level, ++look).put("did", 1).also(outcome)
                    }
                    else -> error("unexpected order")
                }
            }, { messages, _ ->
                val rules = messages.getJSONObject(0).getString("content")
                val data = messages.getJSONObject(messages.length() - 1).get("content").toString()
                when {
                    rules.startsWith("Decide what the owner wants") -> "TASK"
                    rules.startsWith("Independently check") -> {
                        assertFalse("FAILED" in data || "Clef" in data)
                        val counted = "Counted successful changes" in data
                        events += if (counted) "verify count" else "verify"
                        verify(counted)
                    }
                    rules.startsWith("Read how the owner's new turns") -> "UNCLEAR"
                    data.contains("Pressed:") -> {
                        events += "count"
                        countAnswer?.let(::modelReply) ?: if (level - 5 >= enough) "ALL" else "MORE"
                    }
                    rules.startsWith("You operate") -> proposal()
                    else -> error("unexpected prompt: ${rules.take(36)}")
                }
            }, decide = decision?.let { send -> { body -> events += "decision"; send(body) } })
            return agent.run(wish)
        }
    }

    @Test fun earlierWholeGoalVerificationNeedsBothEvidenceAndAnUnchangedLook() {
        val s = Scene()
        s.decision = { body ->
            assertEquals(setOf("model", "state", "questions"), body.keys().asSequence().toSet())
            assertEquals("clef-2", body.getString("model"))
            assertEquals(setOf("count"), body.getJSONObject("questions").keys().asSequence().toSet())
            val state = body.getJSONObject("state")
            assertEquals(setOf("request", "button", "presses"), state.keys().asSequence().toSet())
            assertEquals(s.goal, state.getString("request"))
            assertEquals("크게", state.getString("button"))
            assertEquals(1, state.getInt("presses"))
            assertFalse("private note" in body.toString() || "synthetic" in body.toString())
            all
        }
        assertNull(s.run())
        assertEquals(listOf("tap:1", "decision", "verify", "look"), s.events)
        assertEquals(6, s.level)
    }

    @Test fun anExhaustedModelCannotAuthorizeAnotherPress() {
        for ((reason, text) in listOf("length" to "MORE", "stop" to " ", "length" to "", "stop" to "MORE")) {
            val s = Scene("두 칸 높여 줘")
            s.decision = { more }
            s.countAnswer = """{"choices":[{"finish_reason":"$reason","message":{"content":"$text"}}]}"""
            s.proposal = { if (s.level == 7) "done" else "tap \"크게\"" }
            val result = s.run()
            if (reason == "stop" && text == "MORE") {
                assertNull(result)
                assertEquals(7, s.level)
            } else {
                assertEquals(written("ko", Sentence(Told.UNFINISHED_ANSWER)), result)
                assertEquals(6, s.level)
            }
        }
    }

    @Test fun aWrongAllCannotSuppressTheNormalCheckOrUseAnOldTarget() {
        for (failure in listOf("MORE", "UNKNOWN", "error")) {
            val s = Scene()
            s.verify = { counted -> if (counted) "VERIFIED" else if (failure == "error") throw ServerFailure("busy") else failure }
            assertNull(s.run())
            assertEquals(listOf("tap:1", "decision", "verify", "look", "count", "verify count"), s.events)
        }
        val s = Scene("두 칸 높여 줘")
        s.enough = 2
        s.verify = { if (it && s.level == 7) "VERIFIED" else "MORE" }
        assertNull(s.run())
        assertEquals(7, s.level)
        assertEquals(listOf("tap:1", "decision", "verify", "look", "count", "tap:3", "count", "verify count"), s.events)
    }

    @Test fun unreadAndUnstableResultsCannotAskForAnEarlyCheck() {
        for (flag in listOf("unseen", "toast", "ready", "restless")) {
            val s = Scene()
            s.outcome = { it.put(flag, "true") }
            s.decision = { error("not eligible: $flag") }
            if (flag == "unseen") assertTrue(s.run().orEmpty().contains("다시")) else assertNull(s.run())
            assertEquals(6, s.level)
        }
    }

    @Test fun staleResultsDiscardTheProposedActionAndReplan() {
        for (verdict in listOf("VERIFIED", "MORE")) {
            val s = Scene()
            var replanned = false
            s.fresh = { it.getJSONArray("elements").put(0, element("button", "다른 대상", "")) }
            s.proposal = { if (s.look < 3) "tap \"크게\"" else { replanned = true; "done" } }
            s.verify = { if (replanned) "VERIFIED" else verdict }
            assertNull(s.run())
            assertTrue(replanned)
            assertEquals(listOf("tap:1", "decision", "verify", "look", "verify"), s.events)
        }
    }

    @Test fun sameWordedCorrectionsAndCancellationAlwaysTakePrecedence() {
        for (at in listOf("decision", "verify", "look")) {
            for (cancel in listOf(false, true)) {
                val s = Scene()
                fun interrupt() {
                    if (cancel) throw CancellationException()
                    s.wish.change("다시", s.goal)
                }
                s.decision = { if (at == "decision") interrupt(); all }
                s.verify = { if (at == "verify") interrupt(); "VERIFIED" }
                s.fresh = { if (at == "look") interrupt() }
                if (cancel) assertThrows(CancellationException::class.java) { s.run() }
                else assertTrue(s.run().orEmpty().contains("다시"))
                val trace = listOf("tap:1", "decision", "verify", "look")
                assertEquals(trace.take(trace.indexOf(at) + 1), s.events)
            }
        }
    }

    @Test fun aMissingOrUntrustedDecisionNeverMeansPermissionToTap() {
        val baseline = Scene().apply { decision = null }
        assertNull(baseline.run())
        assertEquals(listOf("tap:1", "count", "verify count"), baseline.events)
        val rejected = listOf<(JSONObject) -> String>({ more }, { "{}" }, { all + "junk" }, { all.replace("clef-2-bf16", "unknown") },
            { all.replace("0.99", "0.89").replace("0.01", "0.11") }, { all.replace("0.01", "0.12") },
            { all.replace("\"MORE\"", "\"tap\"") }, { throw IOException() }) + listOf(0, 401, 500).map { status ->
            { _: JSONObject -> throw ServerFailure("service", status) }
        }
        for (send in rejected) {
            val s = Scene().apply { decision = send }
            assertNull(s.run())
            assertEquals(listOf("tap:1", "decision", "count", "verify count"), s.events)
        }
        var now = 0L
        assertFalse(Clef.suggestCheck("한 칸", "크게", { now = 1_500_000_000L; all }) { now })
    }

    @Test fun interveningActionsAndOtherRequestsLoseEligibility() {
        for (step in listOf("wait", "scroll down")) {
            val s = Scene()
            var planned = 0
            s.proposal = { if (++planned == 2) step else "tap \"크게\"" }
            s.decision = { error("not an immediate repeat") }
            assertNull(s.run())
            assertEquals(6, s.level)
        }
        val s = Scene()
        s.wish.change("천천히", s.goal)
        s.decision = { error("already corrected") }
        assertNull(s.run())
        assertEquals(6, s.level)
    }

    @Test fun aGuidePageUnseenPressOrAmbiguousControlIsNotAnAdjustment() {
        val before = panel(5, 1)
        val tap = understand("tap \"크게\"", before).steps.single()
        fun observed(change: (JSONObject) -> Unit) = Adjustment.observed(tap, before, panel(6, 2).put("did", 1).also(change))
        assertNotNull(observed {})
        for (flag in listOf("unseen", "truncated", "refused", "restless", "toast", "ready", "self", "notificationPanel"))
            assertNull(flag, observed { it.put(flag, true) })
        for (missing in listOf("window", "windows", "notificationPanel", "truncated")) assertNull(missing, observed { it.remove(missing) })
        assertNull(observed { it.put("window", 10) })
        assertNull(observed { it.put("windows", JSONArray(listOf(9, 2))) })
        assertNull(observed { it.put("texts", JSONArray(listOf("안내 2/2"))) })
        assertNull(observed { it.getJSONArray("elements").getJSONObject(0).put("beside", "new") })
        assertNull(observed { it.getJSONArray("elements").getJSONObject(1).put("state", "range 0.0..10.0, value 11.0") })
        assertNull(observed { it.getJSONArray("elements").getJSONObject(1).put("state", "range 0.0..10.0, value 5.0") })
        val duplicate = element("button", "크게", "")
        before.getJSONArray("elements").put(duplicate)
        assertNull(observed { it.getJSONArray("elements").put(duplicate) })
    }
}

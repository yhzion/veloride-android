package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class SpokenFlowTest {
    private class Flow(val words: String = "색쌍 버튼 눌러 줘", val label: String = "색상", raw: String? = words) {
        val request = Asked(words, raw)
        var other: String? = "모양"
        val target = button(label)
        var reading = label
        var proposed = label
        var image: String? = "YmVmb3Jl"
        var changeImageAfterPlan = false
        var onRead: () -> Unit = {}
        var verdict = "MORE"
        var reads = 0
        var planGoal: String? = null
        var plannedAt = 0
        var taps = 0
        var checks = 0
        var look = 0
            private set

        private fun button(name: String) = flowElement("button", name).put("beside", "").put("doubt", "")
        private fun screen(): JSONObject {
            val view = flowScreen(button(other ?: "모양"), target).put("windows", JSONArray().put(7)).put("look", ++look)
            if (other == null) view.put("elements", JSONArray().put(view.getJSONArray("elements").getJSONObject(1)))
            if (taps > 0) return view.put("image", "YWZ0ZXI=").put("texts", JSONArray().put("색상 선택"))
            return view.put("image", if (changeImageAfterPlan && plannedAt > 0) "Y2hhbmdlZA==" else image)
        }

        private fun hands(order: JSONObject): JSONObject = when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start", "look" -> screen()
            "act" -> {
                assertEquals(look, order.getInt("look"))
                assertTrue("Recheck after planning", plannedAt in 1 until look)
                val batch = order.list("steps")
                val step = batch.single()
                assertEquals(2, step.length())
                assertEquals("tap", step.getString("do"))
                assertEquals(2, step.getInt("id"))
                assertEquals(1, reads)
                assertEquals(0, taps)
                taps++
                // Distinguish the delivery frame from the fresh picture used for verification.
                screen().put("did", batch.size).put("image", "dGFw")
            }
            else -> error("Unexpected operation: $order")
        }

        private fun answer(messages: JSONArray, think: Boolean): String {
            val first = messages.getJSONObject(0)
            val last = messages.getJSONObject(messages.length() - 1)
            fun part(index: Int) = last.getJSONArray("content").getJSONObject(index)
            fun picture() = part(0).getJSONObject("image_url").getString("url")
            if (messages.length() == 1 && first.getString("role") == "user") {
                reads++
                assertNull(planGoal)
                assertTrue(think)
                assertEquals("image_url", part(0).getString("type"))
                assertEquals("data:image/jpeg;base64,YmVmb3Jl", picture())
                assertTrue("500,300" in part(1).getString("text"))
                val prompt = messages.toString()
                assertTrue(listOfNotNull(label, other, words.substringBefore(' ')).none { it in prompt })
                onRead()
                return reading
            }
            val system = first.getString("content")
            return when {
                system.startsWith("Decide what the owner wants") -> "TASK"
                system.startsWith("You operate") -> {
                    planGoal = part(1).getString("text").substringAfterLast("\nRequest: ").substringBefore('\n')
                    plannedAt = look
                    "tap \"$proposed\""
                }
                system.startsWith("Independently check") -> {
                    assertEquals(1, taps)
                    assertEquals("data:image/jpeg;base64,YWZ0ZXI=", picture())
                    val text = part(1).getString("text")
                    assertTrue("색상 선택" in text.substringBefore("\n\nSteps already done:"))
                    assertTrue("tap \"색상\" -> done" in text)
                    assertTrue("Request: $words\n" in text)
                    checks++
                    verdict
                }
                system.startsWith("Compare the role") -> "SAME"
                "\nPressed: " in last.optString("content") -> "MORE"
                else -> error("Unexpected model request: ${system.take(60)}")
            }
        }

        fun run() = Agent(::hands, ::answer).run(request)

        fun blocked(expectedReads: Int = 0) {
            assertFalse(words, run().isNullOrBlank())
            assertEquals(words, 0, taps)
            assertEquals(words, expectedReads, reads)
        }
    }

    @Test fun onlyTheWholeGoalCheckCanFinishASinglePress() {
        for (decision in listOf("VERIFIED", "MORE")) {
            val flow = Flow().apply { verdict = decision }
            val result = flow.run()
            assertEquals(1, flow.reads)
            assertEquals("색상 버튼 눌러 줘", flow.planGoal)
            assertEquals(1, flow.taps)
            assertEquals(1, flow.checks)
            if (decision == "VERIFIED") assertNull(result)
            else assertEquals("눌렀지만 결과를 확인하지 못했어요. 다시 말하기 전에 화면을 확인해 주세요.", result)
        }
    }

    @Test fun rejectsAmbiguityMissingImageAndDisagreement() {
        Flow().apply { other = "색상" }.blocked()
        Flow().apply { image = null }.blocked()
        Flow().apply { reading = "모양" }.blocked(1)
    }

    @Test fun onlyPlainEnabledButtonsQualify() {
        Flow().apply { target.put("role", "input") }.blocked()
        Flow().apply { target.put("state", "disabled") }.blocked()
        Flow().apply { target.put("beside", "왼쪽") }.blocked()
        Flow().apply { target.put("doubt", "색상") }.blocked()
    }

    @Test fun plannerCannotSubstituteAnotherButtonOrUseAnOldPicture() {
        Flow().apply { proposed = "모양" }.blocked(1)
        val flow = Flow().apply { changeImageAfterPlan = true }
        flow.blocked(1)
        assertTrue(flow.plannedAt in 1 until flow.look)
    }

    @Test fun revisionDuringReadingInvalidatesTheOldTarget() {
        val flow = Flow().apply { other = "알람" }
        val revised = "알림 버튼 눌러 줘"
        flow.onRead = { flow.request.change(revised, "알림 버튼을 눌러 줘") }
        flow.blocked(1)
        assertEquals(revised, flow.request.revision.rawSpeech)
        assertNull(flow.planGoal)
    }

    @Test fun rejectsProtectedControlsDistinctWordsAndQuantities() {
        Flow("삭쩨 버튼 눌러 줘", "삭제").blocked()
        Flow("결쩨 정보 버튼 눌러 줘", "결제 정보").blocked()
        Flow("좌층 메뉴 버튼 눌러 줘", "좌측 메뉴").blocked()
        Flow("천 메뉴 버튼 눌러 줘", "첫 메뉴").blocked()
        Flow("알림 버튼 눌러 줘", "알람").blocked()
        Flow("켜기 버튼 눌러 줘", "끄기").blocked()
    }

    @Test fun spokenHomeWithoutMatchingElementReachesPlanner() {
        val flow = Flow("홈 버튼 눌러 줘").apply { proposed = "홈" }
        flow.blocked()
        assertEquals(flow.words, flow.planGoal)
    }

    @Test fun spacingOnlyMatchReachesPlanner() {
        val flow = Flow("뒤로가기 버튼 눌러 줘", "뒤로 가기").apply { proposed = "홈" }
        flow.blocked()
        assertEquals(flow.words, flow.planGoal)
    }

    @Test fun spokenNotificationWithOnlyAlarmDeliversZeroPresses() {
        val flow = Flow("알림 눌러 줘", "알람").apply { other = null }
        flow.blocked()
        assertNull(flow.planGoal)
    }

    @Test fun programmaticTextDoesNotAcquireASpokenTarget() {
        // The ordinary planner copies the literal name, which is absent from this screen.
        val flow = Flow(raw = null).apply { proposed = "색쌍" }
        assertNull(flow.request.revision.rawSpeech)
        flow.blocked()
        assertEquals(flow.words, flow.planGoal)
    }

    @Test fun cancellationDuringReadingPropagatesWithoutInput() {
        val flow = Flow()
        val cancelled = CancellationException()
        flow.onRead = { throw cancelled }
        try {
            flow.run()
            fail("Swallowed cancellation")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
        assertEquals(1, flow.reads)
        assertNull(flow.planGoal)
        assertEquals(0, flow.taps)
    }
}

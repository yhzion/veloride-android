package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.modelRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EvidenceTest {
    private fun view(vararg rows: String, time: String = "08:30") = JSONObject()
        .put("look", 1).put("app", "여행").put("package", "example.travel").put("image", "picture")
        .put("texts", JSONArray(listOf("첫차 $time")))
        .put("elements", JSONArray(rows.mapIndexed { i, row -> JSONObject()
            .put("role", "switch").put("head", "").put("label", "").put("beside", row)
            .put("x", 900).put("y", 100 + i * 150).put("state", "off") }))

    @Test fun anEmptySwitchFollowsItsRowAndNotItsNumber() {
        val original = view("서울", "부산")
        val swapped = view("부산", "서울")
        val name = names(original).single { "부산" in it }
        assertTrue("switch $name [off]" in describe(original))
        val command = "tap $name"
        assertEquals(2, understand(command, original).steps.single().order.getInt("id"))
        assertEquals(1, understand(command, swapped).steps.single().order.getInt("id"))
        val duplicate = view("부산", "부산")
        for (ambiguous in names(duplicate)) assertNotNull(understand("tap $ambiguous", duplicate).wrong)
        assertNotNull(understand(command, view("서울", "인천")).wrong)
        assertNotNull(understand("hold ${names(view("7번")).single()}", view("8번")).wrong)
        val changed = view("서울", "부산").also { it.list("elements")[1].put("state", "on") }
        val changedState = difference(original, changed)
        assertTrue("[on] (next to 부산)" in changedState && "[off] (next to 부산)" in changedState)
        assertFalse("서울" in changedState)
        // Only the association changed: same text list, positions, labels, roles and states.
        val moved = difference(view("서울"), view("부산"))
        assertTrue("부산" in moved && "서울" in moved)
        assertTrue(original.list("elements").all { it.getString("head").isEmpty() && it.getString("label").isEmpty() })
    }

    @Test fun missingFromAPartialListIsNotEvidenceOfAbsence() {
        val all = view("서울", "부산")
        val cut = view("서울").put("truncated", true)
        assertFalse("truncated" in describe(all))
        assertTrue("truncated" in describe(cut))
        assertTrue("truncated" in understand("tap \"다음\"", cut).wrong!!)
        assertTrue("truncated" in understand("dial 12", cut).wrong!!)
        assertFalse("gone" in difference(all, cut))
        assertFalse("appeared" in difference(cut, all))
        assertNull(unseen("12번이에요.", cut))
        assertEquals("12", unseen("12번이에요.", all))
    }

    @Test fun onlyAFreshToastOfTheActingAppIsConsumedOnce() {
        val app = "example.travel"
        val kind = "android.widget.Toast"
        val sent = 50_000L
        val step = Hands.StepToast(app, sent)
        fun event(text: String, source: String = app, type: String = kind, notification: Boolean = false,
            at: Long = sent + 10, now: Long = sent + 20) = step.notice(source, type, notification, at, now, listOf<CharSequence>(text))
        event("이전", at = sent - 1)
        event("미래", at = sent + 21)
        event("늦음", now = sent + 3000)
        event("다른 앱", source = "example.other")
        event("알림", type = "android.app.Notification")
        event("첨부", notification = true)
        event("  ")
        event("저장됨")
        event("다음")
        assertEquals("저장됨", step.take(app))
        assertNull(step.take(app))
        val left = Hands.StepToast(app, sent)
        left.notice(app, kind, false, sent + 1, sent + 2, listOf<CharSequence>("저장됨"))
        assertNull(left.take("example.other"))
    }

    private fun JSONArray.firstText() = getJSONObject(0).optString("content")
    private fun JSONArray.lastText(): String {
        val content = getJSONObject(length() - 1).get("content")
        return if (content is JSONArray) content.getJSONObject(content.length() - 1).getString("text") else content as String
    }

    private fun phone(screen: () -> JSONObject): (JSONObject) -> JSONObject = { order ->
        when (order.getString("op")) {
            "start", "look" -> screen()
            "apps" -> JSONObject().put("apps", JSONArray())
            else -> error("Unexpected phone action")
        }
    }

    @Test fun aToastOnAnUnchangedScreenReachesOnlyThatResult() {
        val initial = view("부산")
        val plans = mutableListOf<String>()
        val checks = mutableListOf<String>()
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> initial
            "act" -> view("부산").put("did", 1).put("toast", "저장됨")
            else -> error("Unexpected phone action")
        } }, { m, _ -> when {
            m.firstText().startsWith("Decide what the owner wants") -> "TASK"
            m.firstText().startsWith("Independently check") -> { checks += m.lastText(); "UNKNOWN" }
            else -> {
                plans += m.lastText()
                if (plans.size == 1) "tap ${names(initial).single()}" else "done"
            }
        } })
        assertEquals("요청하신 결과를 확인하지 못했어요.", agent.run("부산을 저장해 줘"))
        assertTrue("저장됨" in plans[1] && "nothing visible changed" !in plans[1])
        assertTrue("저장됨" in checks.first())
        assertTrue(plans.size > 2 && plans.drop(2).none { "저장됨" in it })
        assertTrue(checks.drop(1).none { "저장됨" in it })
    }

    @Test fun aWrongAnswerIsRejectedUsingAnIndependentReadingEvenOnRetry() {
        val request = "첫차가 언제야?"
        val proposals = ArrayDeque(listOf("09:30예요.", "자료를 못 찾았어요.", "08:30예요."))
        val plans = mutableListOf<Boolean>()
        val order = mutableListOf<String>()
        val agent = Agent(phone { view() }, { m, think ->
            val prompt = m.lastText()
            when {
                m.firstText().startsWith("Decide what the owner wants") -> "TASK"
                m.firstText().startsWith("Read the current phone screen") -> {
                    order += "read"
                    assertTrue(request in prompt && "첫차 08:30" in prompt)
                    assertTrue("data:image/jpeg;base64,picture" in m.toString())
                    for (leak in listOf("09:30", "자료를 못 찾았어요.", "08:30예요.", "FAILED")) assertFalse(leak in m.toString())
                    "OBSERVED: 출발시각=08:30"
                }
                prompt.startsWith("Request to a phone assistant") -> {
                    order += "classify"
                    if ("자료를 못 찾았어요." in prompt.substringBefore("\nFACT:")) "LOST" else "FACT"
                }
                m.firstText().startsWith("Independently check") -> {
                    val observed = prompt.substringAfter("출발시각=").substringBefore('\n')
                    val proposed = prompt.substringAfter("Proposed reply (data): ")
                    assertEquals("08:30", observed)
                    assertFalse("자료를 못 찾았어요." in prompt)
                    order += "compare $proposed"
                    if (proposed == "${observed}예요.") "VERIFIED" else "UNKNOWN"
                }
                else -> { plans += think; "say ${proposals.removeFirst()}" }
            }
        })
        assertEquals("08:30예요.", agent.run(request))
        assertEquals(listOf(false, true, true), plans)
        assertEquals(listOf("read", "classify", "compare 09:30예요.", "read", "classify", "read", "classify", "compare 08:30예요."), order)
    }

    @Test fun aChangingPictureOrClockNeedsFreshSupportForTheSameAnswer() {
        val stable = listOf("timer", "video", "range", "percent", "fast", "stopwatch", "split")
        for (change in stable + listOf("different title", "different picture", "window", "unknown")) {
            var looks = 0
            var reads = 0
            fun playback(): JSONObject {
                val tick = looks++
                val title = if (change == "different title" && tick >= 2) "해질녘" else "새벽"
                val clock = when (change) {
                    "timer" -> "1:${23 + tick * 10}"
                    "fast" -> "1:${10 + tick * 20}"
                    "stopwatch" -> "00:${12 + tick}.3$tick"
                    "percent" -> "${20 + tick}%"
                    else -> "1:23"
                }
                val screen = view(title, clock)
                if (change == "range") screen.list("elements").last().put("role", "slider").put("state", "range 0.0..200.0, value ${50 + tick}.0")
                val text = if (change == "split") listOf(title, clock, "3$tick") else listOf(title, clock)
                return screen.put("texts", JSONArray(text)).put("at", 10000L * tick)
                    .put("window", if (change == "window" && tick >= 2) 2 else 1)
                    .put("image", "frame$tick").put("repainted", change != "timer")
            }
            val agent = Agent(phone { playback() }, { m, _ -> when {
                m.firstText().startsWith("Decide what the owner wants") -> "TASK"
                m.firstText().startsWith("Read the current phone screen") -> {
                    reads++
                    assertFalse("새벽이에요" in m.toString())
                    when {
                        change == "unknown" && reads > 1 -> "UNKNOWN"
                        change == "different picture" && reads >= 3 || "해질녘" in m.lastText() -> "OBSERVED: 해질녘"
                        else -> "OBSERVED: 새벽"
                    }
                }
                m.lastText().startsWith("Request to a phone assistant") -> "FACT"
                m.firstText().startsWith("Independently check") -> if ("(data): 새벽\n" in m.lastText()) "VERIFIED" else "UNKNOWN"
                else -> if (looks > 3 || change == "window" && looks >= 3) "say 확인할 수 없어요." else "say 새벽이에요."
            } })
            val result = agent.run("지금 무슨 노래야?")
            if (change in stable) {
                assertEquals(change, "새벽이에요.", result)
                assertEquals(3, reads)
            } else assertNotEquals(change, "새벽이에요.", result)
        }
    }

    @Test fun theSpokenTimeComesFromTheLatestReadingOfTheSameTimer() {
        for (update in listOf("VALUE: 확인했을 때 1:12 남았어요.", "VALUE: 1:20 남았어요.", "UNKNOWN")) {
            var looks = 0
            val agent = Agent(phone {
                val step = minOf(looks++, 2)
                view().put("texts", JSONArray(listOf("타이머 1:${20 - 4 * step}"))).put("at", step * 4000L)
            }, { m, _ -> when {
                m.firstText().startsWith("Decide what the owner wants") -> "TASK"
                m.firstText().startsWith("Read the current phone screen") -> "OBSERVED: " + m.lastText().substringAfter("Other text: ")
                m.lastText().startsWith("Request to a phone assistant") -> "FACT"
                m.firstText().startsWith("Decide if the requested answer") -> {
                    assertTrue("Latest observation: 타이머 1:12" in m.lastText())
                    update
                }
                m.firstText().startsWith("Independently check") -> {
                    val value = m.lastText().substringAfter("(data): 타이머 ").substringBefore('\n')
                    if (value in m.lastText().substringAfter("Proposed reply (data): ")) "VERIFIED" else "UNKNOWN"
                }
                else -> "say 1:20 남았어요."
            } })
            val result = agent.run("타이머 얼마나 남았어?")
            if ("1:12" in update) assertEquals("확인했을 때 1:12 남았어요.", result)
            else assertEquals("요청하신 결과를 확인하지 못했어요.", result)
        }
    }

    @Test fun aProgressAnswerUsesOnlyTheLatestIndependentlyConfirmedValue() {
        var step = 0
        val agent = Agent(phone {
            view().put("texts", JSONArray(listOf("다운로드 ${20 + 3 * step}%"))).put("at", 1000L * step++)
        }, { m, _ -> when {
            m.firstText().startsWith("Decide what the owner wants") -> "TASK"
            m.firstText().startsWith("Read the current phone screen") -> "OBSERVED: " + m.lastText().substringAfter("Other text: ")
            m.lastText().startsWith("Request to a phone assistant") -> "FACT"
            m.firstText().startsWith("Decide if the requested answer") -> {
                assertTrue("Latest observation: 다운로드 26%" in m.lastText())
                "VALUE: 확인했을 때 26%였어요."
            }
            m.firstText().startsWith("Independently check") -> {
                val value = m.lastText().substringAfter("(data): 다운로드 ").substringBefore('\n')
                if (value in m.lastText().substringAfter("Proposed reply (data): ")) "VERIFIED" else "UNKNOWN"
            }
            else -> "say 20%예요."
        } })
        assertEquals("확인했을 때 26%였어요.", agent.run("다운로드 몇 퍼센트야?"))
    }

    @Test fun anEmptyCollectionCanAnswerAQuestionButAMissingReadingCannot() {
        val question = "알람 몇 시야?"
        val claim = "설정된 알람이 없어요."
        for (shown in listOf(true, false)) {
            val text = if (shown) "등록된 알람 없음" else "시계 설정"
            val screen = view().put("texts", JSONArray(listOf(text))).put("truncated", !shown)
            var checked = 0
            val agent = Agent(phone { JSONObject(screen.toString()) }, { m, _ -> when {
                m.firstText().startsWith("Decide what the owner wants") -> "TASK"
                m.firstText().startsWith("Read the current phone screen") -> "OBSERVED: " + m.lastText().substringAfter("Other text: ")
                m.lastText().startsWith("Request to a phone assistant") -> "FACT"
                m.firstText().startsWith("Independently check") -> {
                    checked++
                    if (shown) "VERIFIED" else "UNKNOWN"
                }
                else -> "say $claim"
            } })
            assertEquals(if (shown) claim else "요청하신 결과를 확인하지 못했어요.", agent.run(question))
            assertEquals(1, checked)
        }
    }

    @Test fun unclearOrSupersededReadingsCannotAuthorizeSpeech() {
        for (change in listOf("unknown", "empty", "request", "screen", "package", "during comparison")) {
            val wish = Asked("첫차가 언제야?")
            var screen = view()
            var plans = 0
            var reads = 0
            var comparisons = 0
            val agent = Agent(phone { screen }, { m, _ -> when {
                m.firstText().startsWith("Decide what the owner wants") -> "TASK"
                m.firstText().startsWith("Read the current phone screen") -> {
                    reads++
                    if (reads == 1) when (change) {
                        "request" -> wish.change("다시", "첫차 시각을 다시 읽어 줘")
                        "screen" -> screen = view(time = "10:30")
                        "package" -> screen = view().put("package", "example.other")
                    }
                    when {
                        reads == 1 && change == "unknown" -> "UNKNOWN"
                        reads == 1 && change == "empty" -> "OBSERVED:  "
                        else -> "OBSERVED: " + m.lastText().substringAfter("Other text: ")
                    }
                }
                m.lastText().startsWith("Request to a phone assistant") -> "FACT"
                m.firstText().startsWith("Independently check") -> {
                    if (++comparisons == 1 && change == "during comparison") screen = view(time = "10:30")
                    "VERIFIED"
                }
                else -> {
                    plans++
                    assertTrue(wish.words in m.lastText())
                    if ("10:30" in m.lastText()) "say 10:30예요." else "say 08:30예요."
                }
            } })
            val expected = if (change == "screen" || change == "during comparison") "10:30예요." else "08:30예요."
            assertEquals(change, expected, agent.run(wish))
            assertEquals(change, 2, plans)
            assertEquals(change, 2, reads)
            assertEquals(change, if (change == "during comparison") 2 else 1, comparisons)
        }
    }

    @Test fun repeatedFailuresUseMoreReasoningUntilTheRequestChanges() {
        val screen = view("부산")
        val wish = Asked("부산을 켜 줘")
        val thoughts = mutableListOf<Boolean>()
        val agent = Agent({ order -> when (order.getString("op")) {
            "start" -> screen
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("부산").put("did", 0).put("refused", "temporarily unavailable")
            else -> error("Unexpected phone action")
        } }, { m, think -> when {
            m.firstText().startsWith("Decide what the owner wants") -> "TASK"
            m.firstText().startsWith("Independently check") -> "VERIFIED"
            else -> {
                thoughts += think
                if (thoughts.size == 3) wish.change("아니", "꺼진 채로 둬")
                if (thoughts.size <= 2) "tap ${names(screen).single()}" else "done"
            }
        } })
        assertNull(agent.run(wish))
        assertEquals(listOf(false, true, true, false), thoughts)
    }

    @Test fun retriesRemoveTheDirectHintAndRaiseEffortForEitherKindOfModel() {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "첫차가 언제야?"))
        val direct = modelRequest("test", true, messages, false)
        assertFalse(direct.has("reasoning_effort"))
        val hint = direct.getJSONArray("messages").getJSONObject(1)
        assertEquals("assistant", hint.getString("role"))
        assertEquals("Answer now.", hint.getString("reasoning_content"))
        assertEquals("low", modelRequest("test", false, messages, false).getString("reasoning_effort"))
        for (supportsDirect in listOf(true, false)) {
            val retry = modelRequest("test", supportsDirect, messages, true)
            assertEquals("medium", retry.getString("reasoning_effort"))
            assertEquals(1, retry.getJSONArray("messages").length())
            assertEquals(3000, direct.getInt("max_tokens"))
            assertEquals(3000, retry.getInt("max_tokens"))
        }
    }
}

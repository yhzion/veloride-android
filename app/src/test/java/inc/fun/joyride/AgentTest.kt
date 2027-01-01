package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.ServerFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentTest {
    @get:Rule val folder = TemporaryFolder()

    /** Elements as `role|name|state`. */
    private fun view(vararg elements: String, look: Int = 1, app: String = "시계", repainted: Boolean = false) = JSONObject()
        .put("look", look).put("app", app).put("package", "app.$app").put("image", "x").put("repainted", repainted).put("texts", JSONArray())
        .put("elements", JSONArray(elements.map { it.split("|") }.map { (role, name, state) ->
            JSONObject().put("role", role).put("label", name).put("head", name).put("state", state).put("x", 1).put("y", 2) }))

    private val keypad = view("button|1|", "button|2|", "button|×|", "switch|어두운 테마|", "switch|어두운 테마|on")

    @Test fun keysAreFoundByTheWordsOnThem() {
        val reply = understand("tap \"2\" \"1\" \"×\"", keypad)
        assertEquals(listOf(2, 1, 3), reply.steps.map { it.order.getInt("id") })
        assertEquals(5, understand("tap \"어두운 테마\"#2", keypad).steps.single().order.getInt("id"))
    }

    @Test fun unknownNameStopsBeforeAnythingAfterIt() {
        assertTrue("nothing called \"9\"" in understand("tap \"9\"", keypad).wrong!!)
        val partly = understand("tap \"1\"\ntap \"9\"\ntap \"2\"", keypad)
        assertEquals(listOf(1), partly.steps.map { it.order.getInt("id") })
    }

    @Test fun answersAndPromisesAreToldApart() {
        assertEquals("16이에요.\n끝.", understand("say 16이에요.\n끝.", keypad).say)
        assertEquals("안드로이드 16입니다.", understand("안드로이드 16입니다.", keypad).say)
        assertNotNull(understand("다크 테마로 바꿔 드릴게요.", keypad).wrong)
        assertTrue(understand("done", keypad).done)
        // The end counts only once the steps before it have been carried out and looked at.
        assertFalse(understand("tap \"1\"\ndone", keypad).done)
        assertEquals(listOf("notifications"), understand("notifications\ntap \"1\"", keypad).steps.map { it.words })
        assertEquals(listOf("drag 500,0 500,400"), understand("drag 500,0 500,400\nback", keypad).steps.map { it.words })
    }

    @Test fun aSentenceBeforeTheCommandIsPassedOver() {
        assertEquals("back", understand("일반 메뉴에는 없어서 뒤로 갈게요.back", keypad).steps.single().order.getString("do"))
        assertEquals(1, understand("숫자를 눌러 보겠습니다. tap \"1\"", keypad).steps.single().order.getInt("id"))
        assertEquals("설정에 있어요. tap 하세요.", understand("say 설정에 있어요. tap 하세요.", keypad).say)
    }

    @Test fun valuesAreEnteredWithTheKeysOnTheScreen() {
        val pad = view("button|1|", "button|2|", "button|3|", "button|0|", "button|00|", "button|−|", "button|시작|")
        fun keys(reply: String) = understand(reply, pad).steps.map { it.order.getInt("id") }
        // An hour and a half fills hours, minutes and seconds from the right.
        assertEquals(listOf(1, 3, 4, 4, 4), keys("dial 1:30:00"))
        assertEquals(listOf(3, 2, 4), keys("dial 0:03:20"))
        assertEquals(listOf(4, 1, 2, 7), keys("dial 012\ntap \"시작\""))
        assertEquals(listOf(3, 4, 6, 1), keys("dial 30 - 1"))
        assertEquals(listOf(1, 2, 4, 4, 4), keys("dial 12,000"))
        assertNotNull(understand("dial 9", pad).wrong)
        assertNotNull(understand("dial 9", keypad).wrong)
    }

    @Test fun sumsOfMoneyReachTheModelInFigures() {
        for ((said, sent) in mapOf("구만 원 보내 줘" to "90000 원 보내 줘", "십이만 오천원" to "125000원", "이천삼백 원" to "2300 원", "일억 원" to "100000000 원",
            "만 오천 원만" to "15000 원만", "3만 5천 원" to "35000 원", "이천 가는 길 알려 줘" to "이천 가는 길 알려 줘", "천천히 내려 줘" to "천천히 내려 줘",
            // Speech recognition mixes figures and words.
            "3천만원 입력해 줘" to "30000000원 입력해 줘", "1억 2천만 원" to "120000000 원", "2만 오천 원" to "25000 원", "5백만 원" to "5000000 원", "16만 900원" to "160900원",
            "1,200만 원" to "12000000 원", "35,000원" to "35,000원", "1.5만 원" to "1.5만 원", "오일원 씨" to "오일원 씨", "백 원장님" to "백 원장님", "조천원 씨" to "조천원 씨"))
            assertEquals(sent, figures(said))
    }

    @Test fun sumsWithSpacesAreConvertedAsAWholeOrLeftAsSaid() {
        for ((said, sent) in mapOf("1만 2천 3백 원" to "12300 원", "1만 2천 3백 4십 원" to "12340 원", "1만 2천 3 원" to "12003 원", "2천 3백 원" to "2300 원",
            "일만 이천 삼백 원" to "12300 원", "1억 2천만 3천 원" to "120003000 원", "1만 2,300 원" to "12300 원", "3 만 원" to "30000 원", "삼천 만 원" to "30000000 원",
            "이천 삼백만 원" to "23000000 원", "이천삼백오만 원" to "23050000 원", "1억 2천 3백만 원" to "123000000 원",
            "35백만 원" to "35000000 원", "내일 만 원 보내 줘" to "내일 10000 원 보내 줘", "계좌 110 3만 원" to "계좌 110 30000 원", "3만 원 아니 5만 원" to "30000 원 아니 50000 원",
            "1만  2천 3 원" to "12003 원", "춘천 3만 원" to "춘천 30000 원"))
            assertEquals(sent, figures(said))
        // One or the other, or no exact sum: not for this to decide.
        for (said in listOf("1만 2만 원", "2천 3천 원", "1만 20000 원", "일이만 원", "이삼 만 원", "2~3만 원", "2,3만 원", "몇 만 원", "두 만 원", "만 억 원",
            "이천 5만 원 보내 줘", "9천 1만 원", "2천 1 만 원", "1억 2천 3만 원", "몇 만 2천 3 원", "2~3 만 5천 600 원", "1.5 만 2천 원", "일이만 5천 원"))
            assertEquals(said, figures(said))
    }

    @Test fun keysMayCarryMoreThanTheirSign() {
        val phone = view("button|1|", "button|2,ABC|", "button|3 DEF|", "button|0 +|", "button|2분 추가|")
        assertEquals(listOf(4, 1, 4, 2, 3), understand("dial 01023", phone).steps.map { it.order.getInt("id") })
        val calculator = view("button|5분|", "button|5|", "button|곱하기|", "button|minus|", "button|등호|")
        assertEquals(listOf(2, 3, 2, 4, 2, 5), understand("dial 5*5-5=", calculator).steps.map { it.order.getInt("id") })
    }

    @Test fun formsWithPointsAndTextKeepTheirValues() {
        assertEquals("""{"do":"zoom","way":"in","x":500,"y":345}""", understand("zoom in 500,345", keypad).steps.single().order.toString().let { JSONObject(it) }
            .let { """{"do":"${it["do"]}","way":"${it["way"]}","x":${it["x"]},"y":${it["y"]}}""" })
        assertEquals("a \"b\" c", understand("type \"1\" a \"b\" c", keypad).steps.single().order.getString("text"))
        assertEquals("Play 스토어", understand("open Play 스토어", keypad).steps.single().order.getString("name"))
    }

    @Test fun changeOfThePictureAloneIsReported() {
        assertEquals("nothing visible changed", difference(keypad, keypad))
        val zoomed = JSONObject(keypad.toString()).put("repainted", true)
        assertEquals("done, the picture changed", difference(keypad, zoomed))
        // A choice that only gets another colour is one.
        assertEquals("done, the picture changed a little around that place", difference(keypad, JSONObject(keypad.toString()).put("nearby", true)))
        // A map that turns by itself proves nothing.
        assertTrue(difference(keypad, zoomed.put("restless", true)).startsWith("no control changed"))
    }

    @Test fun whatGoesOnByItselfIsNotTakenForTheResult() {
        fun map(degrees: Int, vararg more: String) = view("item|나침반. 방위 ${degrees}도|", "button|관련도순|", *more)
        // The compass turned between the look and the press, and goes on turning.
        fun after(now: JSONObject, ready: JSONObject = map(12)) = now.put("ready", ready)
        assertEquals("nothing visible changed", difference(map(5), after(map(19))))
        assertEquals("done, the picture changed", difference(map(5), after(map(19).put("repainted", true))))
        assertEquals("done, appeared: \"확인\"", difference(map(5), after(map(19, "button|확인|"))))
        // What was there before the press did not come from it, and what turned only afterwards may have.
        assertEquals("nothing visible changed", difference(map(5), after(map(19, "button|확인|"), map(12, "button|확인|"))))
        assertTrue(difference(map(5), after(map(19), map(5))).startsWith("done, appeared"))
        // Nor is a clock that was set, or one of its kind that was chosen, left out.
        assertEquals("done, appeared: \"남은 시간 10:00\"; gone: \"남은 시간 8:59\"",
            difference(view("item|남은 시간 9:00|"), after(view("item|남은 시간 10:00|"), view("item|남은 시간 8:59|"))))
        assertTrue(difference(view("item|3분 후|"), after(view("item|2분 후|selected"), view("item|2분 후|"))).startsWith("done, appeared"))
        assertTrue(difference(view("item|입력값 3|"), after(view("item|입력값 78|"), view("item|입력값 7|"))).startsWith("done, appeared"))
        // A bare number can be what was entered.
        assertEquals("done, appeared: \"78\"; gone: \"7\"", difference(view("item||", "item|3|"), after(view("item|78|"), view("item|7|"))))
    }

    @Test fun aPointIsRememberedByWhatIsThere() {
        val step = understand("tap 652,578 \"확인\"", keypad).steps.single()
        assertEquals("tap 652,578 \"확인\"", step.words)
        assertEquals("확인", step.order.getString("called"))
        assertEquals("", understand("hold 652,578", keypad).steps.single().order.getString("called"))
        assertEquals(1, understand("tap 652,578 \"확인\"\ntap \"1\"", keypad).steps.size)
    }

    @Test fun aWebPageThatReportsItsPlacesAHairApartHasNotChanged() {
        fun at(y: Int) = JSONObject(keypad.toString()).apply { getJSONArray("elements").getJSONObject(0).put("y", y) }
        assertEquals("nothing visible changed", difference(at(698), at(699)))
        assertTrue(difference(at(698), at(760)).startsWith("done"))
    }

    @Test fun whatWasPressedIsNotToldAsAFailureWhenTheScreenCannotBeReadAfterwards() {
        var presses = 0
        val seen = mutableListOf<String>()
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> JSONObject().put("did", 1).put("unseen", "nothing readable in front").also { presses++ }
            "look" -> runs
            else -> stopped
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> "VERIFIED"
            else -> { seen += m.screenPrompt(); if (presses == 0) "tap \"시작\"" else "done" }
        } }).run("시작해 줘"))
        assertEquals(1, presses)
        assertTrue("tap \"시작\" -> done, but the screen could not be read" in seen.last())
        assertFalse("FAILED" in seen.last())
    }

    /** Answers every press with what [act] makes of the first screen; the model gives [replies], the last one again and again. */
    private fun pressed(vararg replies: String, act: (Int) -> JSONObject): Triple<String?, List<JSONObject>, List<String>> {
        val orders = mutableListOf<JSONObject>()
        val seen = mutableListOf<String>()
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> act(orders.size).also { orders += order.getJSONArray("steps").getJSONObject(0) }
            else -> JSONObject(stopped.toString())
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> "UNKNOWN"
            "Before the earlier press:" in m.getJSONObject(m.length() - 1).optString("content") -> "SAME"
            "\nPressed: " in m.getJSONObject(m.length() - 1).get("content").toString() -> "MORE"
            else -> { seen += m.screenPrompt(); replies[minOf(seen.size, replies.size) - 1] }
        } }).run("시작해 줘")
        return Triple(said, orders, seen)
    }

    @Test fun theSecondPressWithoutEffectGoesTheOtherWay() {
        val (said, orders) = pressed("tap \"시작\"") { JSONObject(stopped.toString()).put("did", 1) }
        assertEquals(listOf(false, true), orders.map { it.optBoolean("again") })
        assertNotNull(said)
        // What had an effect is pressed the same way again.
        val works = pressed("tap \"시작\"") { n -> view("button|시작|", "item|$n|").put("did", 1) }.second
        assertTrue(works.size > 2 && works.none { it.optBoolean("again") })
    }

    @Test fun pointsPressedWhileThePictureMovesByItselfAreNoProgress() {
        val (_, orders) = pressed(*Array(40) { "tap ${it * 25},500" }) {
            JSONObject(stopped.toString()).put("did", 1).put("repainted", true).put("restless", true)
        }
        assertEquals(4, orders.size)
    }

    @Test fun aRefusalIsToldAlsoWhenTheScreenCannotBeReadAfterwards() {
        val (_, orders, seen) = pressed("tap \"시작\"\ntap \"시작\"") {
            JSONObject().put("did", 1).put("refused", "element moved; nothing done").put("unseen", "nothing readable in front")
        }
        assertTrue("tap \"시작\" -> FAILED: element moved" in seen[1])
        assertEquals(1, orders.size)
    }

    @Test fun heIsAskedToHandleAWindowThatCannotBeRead() {
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> JSONObject().put("error", "left to the user's own hand: a window kept from this assistant is in front")
            else -> JSONObject()
        } }, { _, _ -> "TASK" }, phrase = { it.told.name }).run("시작해 줘")
        assertEquals("UNREADABLE_WINDOW", said)
    }

    @Test fun heIsAskedToHandleAWindowThatOpensBeforeAPress() {
        val kept = JSONObject().put("error", "left to the user's own hand: a window kept from this assistant is in front")
        var pressed = false
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> kept.also { pressed = true }
            "look" -> if (pressed) kept else stopped
            else -> stopped
        } }, { m, _ -> if (m.routing()) "TASK" else "tap \"시작\"" }, phrase = { it.told.name }).run("시작해 줘")
        assertTrue(pressed)
        assertEquals("UNREADABLE_WINDOW", said)
    }

    private val stopped = view("button|시작|")
    private val runs = view("button|일시중지|", "item|12|", look = 2)

    private fun JSONArray.reading() = getJSONObject(0).optString("content").startsWith("Read the current phone screen")
    private fun JSONArray.observed() = "OBSERVED: " + screenPrompt().substringAfter("App in front: ")
    private fun JSONArray.verifying() = getJSONObject(0).optString("content").startsWith("Independently check")
    private fun JSONArray.routing() = getJSONObject(0).optString("content").startsWith("Decide what the owner wants")
    private fun JSONArray.judgingReply() = getJSONObject(length() - 1).optString("content").startsWith("Request to a phone assistant:")
    private fun JSONArray.counting() = getJSONObject(0).optString("content").startsWith("Read how the owner's new turns affect")
    private fun JSONArray.countTurns() = JSONObject(getJSONObject(length() - 1).getString("content")).getJSONArray("turns")
    private fun JSONArray.screenPrompt() = getJSONObject(length() - 1).getJSONArray("content").getJSONObject(1).getString("text")

    /** Gives [replies] one after the other, and finds that what is not on a screen is no answer. */
    private fun model(vararg replies: String, thought: MutableList<Boolean> = mutableListOf()): (JSONArray, Boolean) -> String {
        val left = replies.toMutableList()
        return { messages, think ->
            val asked = messages.getJSONObject(messages.length() - 1).get("content").toString()
            when {
                messages.routing() -> "TASK"
                messages.reading() -> messages.observed()
                messages.verifying() -> "VERIFIED"
                asked.startsWith("Request: ") && "\nPressed: " in asked -> "MORE"
                !messages.judgingReply() -> { thought += think; left.removeAt(0) }
                "화면에 없" in asked.substringAfter("\nIts reply: ") -> "LOST"
                else -> "FACT"
            }
        }
    }

    @Test fun repeatedRequestUsesCurrentStateAndChecksIt() {
        var running = false
        var presses = 0
        var checks = 0
        val agent = Agent({ order ->
            when (order.getString("op")) {
                "start" -> if (running) runs else stopped
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> { presses++; running = !running; JSONObject(runs.toString()).put("did", 1) }
                else -> error("Unexpected phone action")
            }
        }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> { checks++; if ("일시중지" in m.screenPrompt()) "verified." else "MORE" }
            "일시중지" in m.screenPrompt() -> "done"
            else -> "tap \"시작\""
        } })
        repeat(2) { assertNull(agent.run("시작해 줘")) }
        assertEquals(1, presses)
        assertEquals(2, checks)
    }

    @Test fun completionWithoutPlaybackEvidenceIsNotSuccess() {
        val player = view("button|Profile|", app = "Player")
        val profile = view("item|Account|", app = "Player")
        var acted = false
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> JSONObject(profile.toString()).put("did", 1).also { acted = true }
            else -> player
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> "UNKNOWN"
            acted -> "done"
            else -> "tap \"Profile\""
        } })
        assertEquals("요청하신 결과를 확인하지 못했어요.", agent.run("노래 꺼 줘"))
    }

    @Test fun aRejectedOutcomeNeedsNewScreenEvidence() {
        for (changed in listOf(false, true)) {
            val before = view("button|일시정지|", app = "Player")
            val after = if (changed) view("button|재생|", app = "Player") else JSONObject(before.toString()).put("look", 2)
            var checks = 0
            var taps = 0
            var plans = 0
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "start" -> before
                "act" -> {
                    assertEquals(1, order.list("steps").single().getInt("id"))
                    taps++
                    JSONObject(after.toString()).put("did", 1)
                }
                else -> error("Unexpected phone action")
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.verifying() -> if (++checks == 1) "MORE" else "VERIFIED"
                ++plans == 2 -> "tap \"일시정지\""
                else -> "done"
            } })
            assertEquals(if (changed) null else "요청하신 결과를 확인하지 못했어요.", agent.run("노래 꺼 줘"))
            assertEquals(1, taps)
            assertEquals(if (changed) 2 else 1, checks)
        }
    }

    @Test fun spokenSuccessWithoutEvidenceDoesNotEndTheTask() {
        var decisions = 0
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start", "look" -> stopped
            else -> error("Unexpected action")
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.reading() -> m.observed()
            m.verifying() -> {
                val prompt = m.getJSONObject(m.length() - 1).get("content")
                if (prompt is String) {
                    assertTrue("노래를 껐어요." in prompt)
                    "UNKNOWN"
                } else "MORE"
            }
            m.judgingReply() -> "FACT"
            else -> if (decisions++ == 0) "say 노래를 껐어요." else "done"
        } })
        assertEquals("요청하신 결과를 확인하지 못했어요.", agent.run("노래 꺼 줘"))
        assertTrue(decisions > 1)
    }

    @Test fun notificationsLeadToTheActivePlayerAndConfirmedPause() {
        for (alreadyOpen in listOf(false, true)) {
            val foreground = view("button|Profile|", app = "Map")
            val playing = view("button|일시정지|", app = "Notifications").put("notificationPanel", true)
            val paused = view("button|재생|", app = "Notifications").put("notificationPanel", true)
            var panel = alreadyOpen
            var pausedNow = false
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "start" -> if (alreadyOpen) playing else foreground
                "act" -> {
                    val action = order.list("steps").single()
                    when (action.getString("do")) {
                        "notifications" -> {
                            assertFalse(panel)
                            panel = true
                            JSONObject(playing.toString()).put("did", 1)
                        }
                        "tap" -> {
                            assertTrue(panel)
                            assertEquals(1, action.getInt("id"))
                            pausedNow = true
                            JSONObject(paused.toString()).put("did", 1)
                        }
                        else -> error("Not a media control")
                    }
                }
                else -> error("Unexpected phone action")
            } }, { m, _ -> when {
                m.routing() -> "MEDIA_PANEL"
                m.verifying() -> if ("button \"재생\"" in m.screenPrompt()) "VERIFIED" else "MORE"
                "button \"재생\"" in m.screenPrompt() -> "done"
                "button \"일시정지\"" in m.screenPrompt() -> "tap \"일시정지\""
                else -> error("The current-media route must read notifications before asking for a screen action")
            } })
            assertNull(agent.run("노래 꺼 줘"))
            assertTrue(pausedNow)
        }
    }

    @Test fun animatedDragsAndCoordinateCyclesAreBounded() {
        for (cycle in listOf(false, true)) {
            val screen = view("button|Create|", app = "Player")
            val other = view("button|Playlist|", app = "Player")
            var actions = 0
            var current = screen
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    actions++
                    if (cycle) current = if (current === screen) other else screen
                    JSONObject(current.toString()).put("did", 1).put("repainted", true)
                }
                else -> current
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                !cycle -> "drag 500,0 500,400"
                current === screen -> "tap 941,933"
                else -> "back"
            } })
            assertNotNull(agent.run("노래 꺼 줘"))
            assertEquals(if (cycle) 4 else 2, actions)
        }
    }

    @Test fun stopsWhenNothingEverChanges() {
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> stopped
            else -> JSONObject(stopped.toString()).put("did", 1)
        } }, { m, _ -> if (m.routing()) "TASK" else "tap 5,5" }).run("해 줘")
        assertNotNull(said)
    }

    /** Settings with two sections, of which only the second one tells the version. */
    private fun settings(): (JSONObject) -> JSONObject {
        val screens = mapOf("홈" to view("item|설정|", app = "홈"), "설정" to view("item|일반|", "item|휴대전화 정보|", app = "설정"),
            "일반" to view("item|마우스|", app = "설정"), "휴대전화 정보" to view("item|안드로이드 버전 17|", app = "설정"))
        var at = "홈"
        return { order ->
            if (order.getString("op") == "apps") JSONObject().put("apps", JSONArray(listOf("설정"))) else {
                val steps = order.optJSONArray("steps") ?: JSONArray()
                for (i in 0 until steps.length()) steps.getJSONObject(i).let { step ->
                    at = when (step.getString("do")) {
                        "tap" -> step.optString("label").ifEmpty { screens.getValue(at).getJSONArray("elements").getJSONObject(step.getInt("id") - 1).getString("head") }
                        else -> "설정"
                    }
                }
                JSONObject(screens.getValue(at).toString()).put("did", steps.length())
            }
        }
    }

    @Test fun searchGoesOnWhereTheThingIsNot() {
        val thought = mutableListOf<Boolean>()
        val said = Agent(settings(), model("open 설정", "tap \"일반\"", "say 이 화면에 없어요.", "back", "tap \"휴대전화 정보\"", "say 17이에요.", thought = thought)).run("버전이 뭐야?")
        assertEquals("17이에요.", said)
        // It thinks only once it has gone wrong.
        assertEquals(listOf(false, false, false, true, true, true), thought)
    }

    @Test fun savedInformationIsLookedForBeforeAskingForIt() {
        val plan = ArrayDeque(listOf("say 주소를 알려 주세요.", "open 지도", "tap \"저장한 장소\"", "done"))
        val places = view("button|저장한 장소|", app = "지도", look = 2)
        val guided = view("item|안내 중|", app = "지도", look = 3)
        var screensVisited = 0
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("지도")))
            "start", "look" -> view(app = "홈")
            "act" -> {
                val action = order.list("steps").single()
                when (screensVisited++) {
                    0 -> { assertEquals("지도", action.getString("name")); JSONObject(places.toString()).put("did", 1) }
                    1 -> { assertEquals(1, action.getInt("id")); JSONObject(guided.toString()).put("did", 1) }
                    else -> error("Unexpected action")
                }
            }
            else -> error("Unexpected phone operation")
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.reading() -> m.observed()
            m.judgingReply() -> "LOST"
            m.verifying() -> if (screensVisited == 2 && "안내 중" in m.screenPrompt()) "VERIFIED" else "MORE"
            else -> plan.removeFirst().also {
                if (it.startsWith("open")) assertTrue("check saved information" in m.toString())
            }
        } })
        assertNull(agent.run("집으로 길 안내해 줘"))
        assertEquals(2, screensVisited)
    }

    @Test fun numberThatIsNotOnTheScreenIsNotBelieved() {
        assertEquals("17", unseen("안드로이드 17이에요.", view("item|안드로이드|")))
        assertNull(unseen("08:05이에요.", view("item|8:05|")))
        val said = Agent(settings(), model("open 설정", "say 안드로이드 16이에요.", "tap \"휴대전화 정보\"", "say 17이에요.")).run("버전이 뭐야?")
        assertEquals("17이에요.", said)
    }

    @Test fun searchEndsWhenTheThingIsNowhere() {
        assertEquals("요청하신 내용을 확인할 곳을 찾지 못했어요.", Agent(settings(), { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.reading()) messages.observed() else if (messages.judgingReply()) "LOST" else "say 이 화면에 없어요."
        }).run("버전이 뭐야?"))
        // In and out of the same section is no search either.
        assertEquals("여러 곳을 찾아봤지만 못 찾았어요. 찾아본 곳: 설정, 일반", Agent(settings(), { messages, _ ->
            val screen = messages.getJSONObject(messages.length() - 1).get("content").toString().substringAfter("Elements:").substringBefore("Steps already")
            if (messages.routing()) "TASK" else if ("마우스" in screen) "back" else if ("일반" in screen) "tap \"일반\"" else "open 설정"
        }).run("버전이 뭐야?"))
    }

    @Test fun theSameButtonMayLeadToOnePictureAfterAnother() {
        var pressed = 0
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("button|다음|", app = "사진", repainted = true).put("did", 1).also { pressed++ }
            else -> view("button|다음|", app = "사진")
        } }, model("tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "done")).run("다섯 장 넘겨 줘"))
        assertEquals(5, pressed)
    }

    @Test fun anAdvertisementInTheWayDoesNotEndTheRequest() {
        val replies = mutableListOf("open 설정", "say 광고가 떠 있어요.", "tap \"휴대전화 정보\"", "done")
        val said = Agent(settings(), { messages, _ ->
            when {
                messages.routing() -> "TASK"
                messages.reading() -> messages.observed()
                messages.verifying() -> "VERIFIED"
                messages.judgingReply() -> "WAIT"
                else -> replies.removeAt(0)
            }
        }).run("휴대전화 정보로 가 줘")
        assertNull(said)
        assertTrue(replies.isEmpty())
    }

    @Test fun whatIsAddedWhileTheModelThinksCountsAtOnce() {
        val wish = Asked("일반으로 가 줘")
        val asked = mutableListOf<String>()
        val replies = mutableListOf("open 설정", "tap \"일반\"", "tap \"휴대전화 정보\"", "done")
        var left = 0
        val orders = mutableListOf<String>()
        val phone = settings()
        assertNull(Agent({ order -> order.optJSONArray("steps")?.let { orders += it.toString() }; phone(order) }, { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.verifying()) {
                val prompt = messages.screenPrompt()
                assertTrue("안드로이드 버전 17" in prompt)
                // What was done for the old request is told as that, not as evidence for the new one.
                assertTrue("(when his request was still: 일반으로 가 줘) open 설정 -> done" in prompt)
                assertTrue("not wanted any more: 일반 화면." in prompt)
                "VERIFIED"
            } else if (messages.getJSONObject(0).optString("content").startsWith("A phone assistant was at work on a request when")) {
                assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").startsWith("Old request: 일반으로 가 줘\nNow: 휴대전화 정보로 가 줘\nSteps done:\nopen 설정 -> done"))
                left++
                "일반 화면"
            } else {
                asked += messages.getJSONObject(messages.length() - 1).getJSONArray("content").getJSONObject(1).getString("text")
                if (asked.size == 2) wish.change("아니 휴대전화 정보로", "휴대전화 정보로 가 줘")
                replies.removeAt(0)
            }
        }).run(wish))
        // The press that was chosen before he said it is not carried out.
        assertEquals(2, orders.size)
        assertTrue("\nRequest: 휴대전화 정보로 가 줘\n(Made for his old request and not wanted any more: 일반 화면." in asked[2])
        assertEquals(1, left)
        // What was done already is told apart from what is done for the new request.
        assertTrue("1. (when his request was still: 일반으로 가 줘) open 설정 -> done" in asked[2])
    }

    @Test fun aCorrectionCanRetryAnActionThatReachedTheOldLimit() {
        val wish = Asked("조명을 켜 줘")
        val off = view("button|조명|off")
        val on = view("button|조명|on", look = 2)
        var attempts = 0
        var offeredCorrection = false
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> off
            "act" -> if (++attempts <= 2) JSONObject(off.toString()).put("did", 0).put("refused", "temporarily unavailable")
                else JSONObject(on.toString()).put("did", 1)
            else -> error("Unexpected phone action")
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> if ("[on]" in m.screenPrompt()) "VERIFIED" else "MORE"
            attempts >= 3 -> "done"
            else -> {
                if (attempts == 2 && !offeredCorrection && "already tried here" in m.screenPrompt()) {
                    offeredCorrection = true
                    wish.change("지금 다시 켜 줘")
                }
                "tap \"조명\""
            }
        } })
        assertNull(agent.run(wish))
        assertTrue(offeredCorrection)
        assertEquals(3, attempts)
    }

    @Test fun pressingEndsWhereThePictureNeverStandsStill() {
        var pressed = 0
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("button|창 ${pressed++}|", "button|필터|", app = "사진").put("did", 1)
            else -> view("button|필터|", app = "사진")
        } }, { m, _ -> if (m.routing()) "TASK" else "tap \"필터\"" }).run("별로 실행해 줘")
        assertEquals(10, pressed)
        assertNotNull(said)
    }

    @Test fun recordKeepsTheLatestAndCanBeCleared() {
        val record = Record(folder.root, most = 100)
        for (n in 1..20) record.add("step", "model" to "tap \"$n\"\n", "why" to null)
        val lines = record.read(10_000).trim().lines().map(::JSONObject)
        assertEquals("tap \"20\"\n", lines.last().getString("model"))
        assertFalse(lines.last().has("why"))
        assertTrue(lines.size < 20)
        assertEquals(record.read(10_000), record.read(10_000, skip = 30) + record.read(30))
        record.clear()
        assertEquals("", record.read(10_000))
    }

    @Test fun oneMoreIsOnePress() {
        var level = 5
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("button|크게|", "item|${++level}|", app = "소리").put("did", 1)
            else -> view("button|크게|", "item|$level|", app = "소리")
        } }, { messages, _ ->
            val asked = messages.getJSONObject(messages.length() - 1).get("content").toString()
            // The model would press for ever, and is asked before it does so again.
            if (messages.routing()) "TASK" else if (messages.verifying()) {
                if (level == 7 && "successful changes" in asked) "VERIFIED" else "MORE"
            } else if ("Pressed: " in asked) {
                if ("Pressed: 2 times" in asked) "ALL" else "MORE"
            } else "tap \"크게\""
        }).run("두 칸 올려 줘")
        assertNull(said)
        assertEquals(7, level)
    }

    @Test fun aSentenceAfterTheEndBecomesARequestOfItsOwn() {
        val done = Asked("아침 일곱 시 알람 만들어 줘").apply { end(null) }
        assertEquals("여덟 시 알람 만들어 줘", joined("여덟 시 것도", done) { messages ->
            assertEquals("He asked: 아침 일곱 시 알람 만들어 줘\nAnswer: (done)\nNow he says: 여덟 시 것도", messages.getJSONObject(messages.length() - 1).getString("content"))
            " 여덟 시 알람 만들어 줘 "
        })
        assertEquals("여덟 시 것도", joined("여덟 시 것도", done) { "" })
    }

    @Test fun buttonsWithTheSameNameAreToldApartByWhatStandsBesideThem() {
        fun cart(vararg rows: Pair<String, String>) = view(*rows.map { "button|${it.second}|" }.toTypedArray(), app = "장보기").also { v ->
            rows.forEachIndexed { i, (goods, _) -> v.getJSONArray("elements").getJSONObject(i).put("beside", goods) }
        }
        val before = cart("식빵" to "담기", "우유" to "담기", "두유" to "담기")
        assertTrue("button \"담기\"#2 (next to 우유) @" in describe(before))
        val step = understand("tap \"담기\"#2", before).steps.single()
        assertEquals("tap \"담기\"#2 (next to 우유)", step.words)
        assertEquals("\"담기\"#2 (next to 우유)", step.button)
        // The number is an old one, or was left out: what stands beside it tells which one is meant.
        fun ids(reply: String, on: JSONObject = before) = understand(reply, on).steps.map { it.order.getInt("id") }
        assertEquals(listOf(2), ids("tap \"담기\" (next to 우유)"))
        assertEquals(listOf(2), ids("tap \"담기\"#3 (next to 우유)"))
        assertTrue("nothing called \"담기\"#2 (next to 계란)" in understand("tap \"담기\"#2 (next to 계란)", before).wrong!!)
        val priced = cart("우유식빵, 2,900원" to "담기", "우유, 2,500원" to "담기")
        assertNotNull(understand("tap \"담기\" (next to 우유, 2,400원)", priced).wrong)
        assertEquals(listOf(2), ids("tap \"담기\" (next to 우유)", priced))
        val other = cart("딸기우유, 2,900원" to "담기", "식빵, 2,900원" to "담기")
        assertNotNull(understand("tap \"담기\" (next to 우유)", other).wrong)
        val episodes = cart("1화" to "받기", "2화" to "받기", "3화" to "받기")
        assertEquals(listOf(3), ids("tap \"받기\"#2 (next to 3화)", episodes))
        assertNotNull(understand("tap \"받기\"#2 (next to 4화)", episodes).wrong)
        val alarms = cart("오전 6:30" to "알림", "오전 7:30" to "알림")
        assertEquals(listOf(2), ids("tap \"알림\" (next to 오전 7:30)", alarms))
        val fields = cart("제목" to "입력", "내용 (선택)" to "입력")
        val typed = understand("type \"입력\"#2 (next to 내용 (선택)) 회의 (3시) 준비", fields).steps.single()
        assertEquals(2, typed.order.getInt("id"))
        assertEquals("회의 (3시) 준비", typed.order.getString("text"))
        assertEquals(listOf(1), ids("tap \"담기\"#1 (next to 우유식빵)", priced))
        // Quotes beside it do not end the name, and what is typed stays as it is.
        val screens = cart("27\" 모니터" to "담기", "32\" 모니터" to "담기")
        assertEquals(listOf(2), ids(understand("tap \"담기\"#2", screens).steps.single().words, screens))
        assertEquals("Meet (next to station)", understand("type \"담기\" Meet (next to station)", before).steps.single().order.getString("text"))
        // Copied from the steps that are listed, alone and in a row.
        assertEquals(listOf(2, 3), understand("tap \"담기\"#2 (next to 우유) \"담기\"#3 (next to 두유)", before).steps.map { it.order.getInt("id") })
        val after = cart("식빵" to "담기", "우유" to "빼기", "두유" to "담기")
        assertEquals("done, appeared: \"빼기 (next to 우유)\"; gone: \"담기 (next to 우유)\"", difference(before, after))
        // Whether it is on comes before a long neighbour is cut.
        fun switches(state: String) = view("switch|알림|$state", "switch|알림|off").also { v ->
            listOf("카카오톡, 모든 알림과 소리 받기", "메일, 모든 알림과 소리 받기").forEachIndexed { i, app -> v.getJSONArray("elements").getJSONObject(i).put("beside", app) }
        }
        assertTrue(difference(switches("off"), switches("on")).startsWith("done, appeared: \"알림 [on] (next to"))
    }

    /** Two steppers, with [adults] at the first one and what is beside each of its buttons. */
    private fun steppers(adults: Int) = view("button|더하기|", "button|더하기|", app = "예약").also { v ->
        v.put("texts", JSONArray(listOf("성인", "$adults", "어린이", "0")))
        listOf("성인, $adults", "어린이, 0").forEachIndexed { i, who -> v.getJSONArray("elements").getJSONObject(i).put("beside", who) }
    }

    @Test fun pressesAreCountedBesideAValueThatTheyChange() {
        for (corrected in listOf(false, true)) {
            var adults = 1
            val wish = Asked("성인 ${if (corrected) "세" else "네"} 명으로 해 줘")
            assertNull(Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> { adults++; steppers(adults).put("did", 1) }
                else -> steppers(adults)
            } }, { m, _ ->
                val asked = m.getJSONObject(m.length() - 1).get("content").toString()
                when {
                    m.routing() -> "TASK"
                    m.counting() -> {
                        assertEquals("아니 네 명", m.countTurns().getString(0))
                        "TOTAL"
                    }
                    m.verifying() -> if (adults == 4) "VERIFIED" else "MORE"
                    asked.startsWith("Old request: ") -> "NONE"
                    "\nPressed: " in asked -> {
                        // What was pressed before he corrected himself counts as well.
                        if (corrected && adults == 3 && wish.said.size == 1) wish.change("아니 네 명", "성인 네 명으로 해 줘")
                        if ("Pressed: 3 times" in asked) "ALL" else "MORE"
                    }
                    else -> "tap \"더하기\""
                }
            }).run(wish))
            assertEquals(4, adults)
        }
    }

    @Test fun aCorrectedTotalCountsEarlierPressesEvenWhenTheOriginalRequestSaidMore() {
        for (correction in listOf("아니 세 단계", "아니 세 단계로 정정할게", "아니 세 단계 더 크게", "두 단계 말고 세 단계 더 크게",
            "아니 총 세 단계로 해 줘", "한 단계 더 말고 세 단계 더 크게", "아니 세 개로 해 줘", "아니 세 명", "No, make it three",
            "두 단계 말고 한 단계만 더 크게 해 줘", "아니 11단계 더 크게", "아니 열한 단계 더 크게", "총 셋으로 해 줘", "총 둘", "총 하나",
            "조금 더 말고 세 단계로 해 줘", "그거 말고 세 단계로 해 줘", "Instead of one more, make it three",
            "아니 3도 올려 줘", "아니 3분으로 해 줘", "아니 셋이요", "No, make it fifteen")) {
            val target = when {
                "한 단계만" in correction -> 1
                "총 하나" in correction -> 1
                "총 둘" in correction -> 2
                "열한" in correction || "11" in correction -> 11
                "fifteen" in correction -> 15
                else -> 3
            }
            val start = if ("make it fifteen" in correction) 12 else 0
            val pressesNeeded = target - start
            val revised = if (start == 0) "글자 $target 단계 더 크게 해 줘" else "글자 크기를 $target 로 맞춰 줘"
            var presses = 0
            val wish = Asked("글자 두 단계 더 크게 해 줘")
            fun screen() = view("button|크게|", "item|${start + presses}|")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    if (++presses == 1) {
                        wish.change("하나 더", "글자 한 단계 더 크게 해 줘")
                        wish.change(correction, revised)
                    }
                    screen().put("did", 1)
                }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> {
                    val turns = m.countTurns()
                    assertEquals(2, turns.length())
                    assertEquals("하나 더", turns.getString(0))
                    assertEquals(correction, turns.getString(1))
                    "TOTAL"
                }
                m.verifying() -> if (start + presses == target) "VERIFIED" else "MORE"
                m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
                m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") ->
                    if ("Pressed: $pressesNeeded time" in m.getJSONObject(m.length() - 1).getString("content")) "ALL" else "MORE"
                else -> "tap \"크게\""
            } })
            assertNull(correction, agent.run(wish))
            assertEquals(correction, target, start + presses)
        }
    }

    @Test fun oneMoreIsNotCreditedWithThePressBeforeItWasAskedFor() {
        for (words in listOf("조금만 더", "아니 조금만 더", "아니 한 번 더", "No, one more", "빨리 말고 천천히 한 번 더"))
            for (pace in listOf("천천히 해", "빨리 말고 천천히 해 줘", "아니 세게 눌러 줘", "아니 이번에는 천천히 눌러 줘", "아니 이 버튼 천천히")) {
                oneMore(words, pace, queued = true)
                oneMore(words, pace, queued = false)
            }
    }

    private fun oneMore(words: String, pace: String, queued: Boolean) {
        var size = 1
        var keptPace = queued
        var interpretedExtra = false
        val wish = Asked("글자 크게 해 줘")
        fun screen() = view("button|크게|", "item|$size|")
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                if (++size == 2) {
                    wish.change(words, "글자 조금 더 크게 해 줘")
                    if (queued) wish.change(pace, "글자 조금 더 천천히 크게 해 줘")
                }
                screen().put("did", 1)
            }
            else -> screen()
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.counting() -> {
                val turns = m.countTurns()
                if (interpretedExtra) {
                    assertEquals(listOf(pace), List(turns.length()) { turns.getString(it) })
                    "KEEP"
                } else {
                    assertEquals(if (queued) listOf(words, pace) else listOf(words), List(turns.length()) { turns.getString(it) })
                    interpretedExtra = true
                    "EXTRA"
                }
            }
            m.verifying() -> "VERIFIED"
            m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
            m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") -> "ALL"
            else -> {
                if (interpretedExtra && !keptPace) {
                    keptPace = true
                    wish.change(pace, "글자 조금 더 천천히 크게 해 줘")
                }
                "tap \"크게\""
            }
        } }).run(wish))
        assertEquals(3, size)
    }

    @Test fun anUnresolvedCountRevisionCannotAuthorizeAnotherPress() {
        for (failure in listOf("UNCLEAR", "EXTRA or TOTAL", "", "route unavailable", "scope unavailable", "next step unavailable", "completion unavailable", "cancelled")) {
            val wish = Asked("글자 두 단계 더 크게 해 줘")
            var presses = 0
            fun screen() = view("button|크게|", "item|$presses|")
            val cancelled = CancellationException("stopped")
            fun revise() = wish.change("아니 두 번 더", "글자 두 번 더 크게 해 줘")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    assertEquals(1, ++presses)
                    if (failure !in setOf("next step unavailable", "completion unavailable")) revise()
                    screen().put("did", 1)
                }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> {
                    if (presses != 0 && failure == "route unavailable") throw ServerFailure("offline")
                    "TASK"
                }
                m.counting() -> {
                    if (failure == "scope unavailable") throw ServerFailure("timeout")
                    if (failure == "cancelled") throw cancelled
                    failure
                }
                m.verifying() -> {
                    assertEquals("completion unavailable", failure)
                    revise()
                    throw ServerFailure("offline")
                }
                presses == 1 && failure == "next step unavailable" -> {
                    revise()
                    throw ServerFailure("offline")
                }
                presses == 1 && failure == "completion unavailable" -> "done"
                else -> "tap \"크게\""
            } })
            if (failure == "cancelled") {
                assertSame(cancelled, assertThrows(CancellationException::class.java) { agent.run(wish) })
                assertEquals(1, presses)
                continue
            }
            val said = agent.run(wish)
            assertEquals(failure, 1, presses)
            assertTrue(agent.done().single().second.single().startsWith("tap \"크게\" -> done"))
            val expected = if (failure.endsWith("unavailable")) "${if (failure == "scope unavailable") "timeout" else "offline"} 현재 상태에서 할 일을 다시 말씀해 주세요."
                else "어느 횟수인지 확인하지 못해 멈췄어요. 현재 상태에서 더 할 횟수와 대상을 다시 말씀해 주세요."
            assertEquals(Agent.Finish(expected, restate = true), agent.finish(wish.revision, said))
        }
    }

    @Test fun aLateCorrectionDoesNotRestartAfterAVerifiedPressButCanStartIfNothingWasPressed() {
        for (alreadyPressed in listOf(true, false)) {
            val wish = Asked("글자 한 단계 더 크게 해 줘")
            var presses = 0
            fun screen() = view("button|크게|", "item|$presses|")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> { ++presses; screen().put("did", 1) }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.verifying() -> "VERIFIED"
                alreadyPressed && presses == 0 -> "tap \"크게\""
                else -> "done"
            } })
            assertNull(agent.run(wish))
            wish.change("아니 세 단계", "글자 세 단계 더 크게 해 줘")
            val end = agent.finish(wish.revision, null)
            if (alreadyPressed) assertEquals(Agent.Finish("바뀐 요청을 이어서 처리하지 못했어요. 현재 상태에서 할 일을 다시 말씀해 주세요.", restate = true), end)
            else assertNull(end)
            assertEquals(if (alreadyPressed) 1 else 0, presses)
        }
    }

    @Test fun anUnreadPressIsNeitherCountedAsSuccessNorRepeatedAfterACorrection() {
        for (decision in listOf("TOTAL", "UNCLEAR", "KEEP", "offline")) {
            val wish = Asked("글자 두 단계 더 크게 해 줘")
            var taps = 0
            fun revise() = wish.change("아니 세 단계", "글자 세 단계 더 크게 해 줘")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    assertEquals(1, ++taps)
                    if (decision != "offline") revise()
                    JSONObject().put("did", 1).put("unseen", "no picture")
                }
                else -> view("button|크게|")
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> decision
                taps == 1 && decision == "offline" -> { revise(); throw ServerFailure("offline") }
                m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
                else -> "tap \"크게\""
            } })
            val said = agent.run(wish)
            assertEquals(1, taps)
            assertTrue(agent.finish(wish.revision, said)!!.restate)
            assertTrue("could not be read" in agent.done().single().second.single())
        }
    }

    @Test fun missingReadbackOfASecondPressDoesNotAuthorizeAThird() {
        for (again in listOf("tap \"크게\"", "tap \"크게\" \"크게\"")) {
            var taps = 0
            val wish = Asked("음량 두 칸 올려 줘")
            fun screen() = view("button|크게|", "item|음량 $taps|")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    taps += order.list("steps").size
                    assertTrue("Over-pressed: $taps", taps <= 2)
                    if (taps == 2) JSONObject().put("did", 1).put("unseen", "no picture") else screen().put("did", 1)
                }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") -> "MORE"
                taps < 2 -> "tap \"크게\""
                else -> again
            } })
            val said = agent.run(wish)
            assertNotNull(said)
            assertTrue(agent.finish(wish.revision, said)!!.restate)
            assertEquals(2, taps)
        }
    }

    @Test fun aPauseOrPaceChangeDoesNotStartANewAdjustment() {
        for (pause in listOf("wait", "scroll down")) for (slower in listOf(false, true)) {
            val wish = Asked("글자 두 단계 더 크게 해 줘")
            var paused = false
            var level = 0
            fun screen() = view("button|크게|", "item|크기 $level|")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    val step = order.list("steps").single().getString("do")
                    if (step == "tap") assertTrue("Repeated after $pause", ++level <= 2) else {
                        assertEquals(pause.substringBefore(' '), step)
                        paused = true
                        if (slower) wish.change("아니 천천히 눌러 줘", "글자 두 단계 더 천천히 크게 해 줘")
                    }
                    screen().put("did", 1)
                }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> "KEEP"
                m.verifying() -> if (level == 2) "VERIFIED" else "MORE"
                m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
                m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") ->
                    if ("Pressed: 2 times" in m.getJSONObject(m.length() - 1).getString("content")) "ALL" else "MORE"
                !paused && level == 1 -> pause
                else -> "tap \"크게\""
            } })
            assertNull(agent.run(wish))
            assertTrue(paused)
            assertEquals(2, level)
        }
    }

    @Test fun interveningActionsDoNotResetACorrectedTotal() {
        for (between in listOf("wait", "scroll down", "tap \"메뉴\"", "tap \"크게\"")) {
            val wish = Asked("글자 두 단계 더 크게 해 줘")
            var deliveries = 0
            var changes = 0
            fun screen() = view("button|크게|", "button|메뉴|", "item|$changes|")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    val step = order.list("steps").single()
                    if (++deliveries == 2) {
                        assertEquals(between.substringBefore(' '), step.getString("do"))
                        if (between.startsWith("tap")) assertEquals(if ("메뉴" in between) 2 else 1, step.getInt("id"))
                        wish.change("아니 세 단계", "글자 세 단계 더 크게 해 줘")
                    } else {
                        assertEquals(1, step.getInt("id"))
                        assertTrue(++changes <= 3)
                    }
                    screen().put("did", 1)
                }
                else -> screen()
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> if ("메뉴" in m.getJSONObject(m.length() - 1).getString("content")) "KEEP" else "TOTAL"
                m.verifying() -> if (changes == 3) "VERIFIED" else "MORE"
                m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
                m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") ->
                    if ("Pressed: 3 times" in m.getJSONObject(m.length() - 1).getString("content")) "ALL" else "MORE"
                deliveries == 1 -> between
                deliveries > 1 -> "tap \"크게\" \"크게\""
                else -> "tap \"크게\""
            } })
            assertNull(between, agent.run(wish))
            assertEquals(between, 3, changes)
        }
    }

    @Test fun anEarlierScreenDoesNotUseUpThePressOnTheNextOne() {
        val screens = listOf(view("button|다음|", "item|안내|"), view("button|시작하기|"),
            view("button|다음|", "item|첫 사진|"), view("button|다음|", "item|두 번째 사진|"))
        var at = 0
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> screens[++at].put("did", 1)
            else -> screens[at]
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> if (at == 3) "VERIFIED" else "MORE"
            m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") -> "ALL"
            at == 1 -> "tap \"시작하기\""
            at == 3 -> "done"
            else -> "tap \"다음\""
        } })
        assertNull(agent.run("다음 사진 보여 줘"))
        assertEquals(3, at)
    }

    @Test fun waitingOrScrollingBetweenScreensDoesNotSpendTheRequestedPress() {
        for (pause in listOf("wait", "scroll down")) nextPhoto(pause, unread = false)
    }

    @Test fun afterAnUnreadPressASeparateStepStillGetsItsOwnTurn() {
        for (pause in listOf(null, "wait", "scroll down")) nextPhoto(pause, unread = true)
    }

    private fun nextPhoto(pause: String?, unread: Boolean) {
        var taps = 0
        var waiting = false
        var checks = 0
        fun screen() = when {
            waiting -> view("item|불러오는 중|")
            taps == 0 -> view("button|다음|", "item|안내|")
            else -> view("button|다음|", if (taps == 1) "item|첫 사진|" else "item|두 번째 사진|")
        }
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val step = order.list("steps").single()
                if (waiting) {
                    assertEquals(pause!!.substringBefore(' '), step.getString("do"))
                    waiting = false
                    screen().put("did", 1)
                } else {
                    assertEquals(1, step.getInt("id"))
                    assertTrue("Passed the requested photo", ++taps <= 2)
                    waiting = taps == 1 && pause != null
                    if (taps == 1 && unread) JSONObject().put("did", 1).put("unseen", "no picture") else screen().put("did", 1)
                }
            }
            else -> screen()
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.verifying() -> {
                    assertEquals("The introduction is not a photo", 2, taps)
                    assertTrue("successful changes from pressing 다음: 1" in m.screenPrompt())
                    checks++
                    "VERIFIED"
                }
                "Before the earlier press:" in data -> if ("안내" in data && "첫 사진" in data) "DISTINCT" else "SAME"
                "Pressed:" in data -> "ALL"
                waiting -> pause!!
                taps == 1 -> "tap \"다음\" \"다음\""
                else -> "tap \"다음\""
            }
        })
        assertNull("$pause, unread=$unread", agent.run("다음 사진 보여 줘"))
        assertEquals(2, taps)
        assertEquals(1, checks)
    }

    @Test fun changedWordsAloneNeverMakeAnUnreadAdjustmentSafeToRepeat() {
        for (decision in listOf("SAME", "DISTINCT or SAME", "", "offline", "correction", "truncated")) {
            var taps = 0
            val wish = Asked("바람을 한 단계 올려 줘")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    assertEquals(1, ++taps)
                    JSONObject().put("did", 1).put("unseen", "no picture")
                }
                else -> view("button|올리기|", if (taps == 0) "item|약풍|" else "item|중풍|").put("truncated", decision == "truncated")
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> "KEEP"
                "Before the earlier press:" in m.getJSONObject(m.length() - 1).optString("content") -> when (decision) {
                    "truncated" -> error("Cannot distinguish incomplete screens")
                    "offline" -> throw ServerFailure("offline")
                    "correction" -> if (wish.said.size == 1) {
                        wish.change("천천히", "바람을 한 단계 천천히 올려 줘")
                        "DISTINCT"
                    } else "SAME"
                    else -> decision
                }
                m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
                else -> "tap \"올리기\""
            } })
            val said = agent.run(wish)
            if (decision == "offline") assertEquals("offline", said) else assertTrue(agent.finish(wish.revision, said)!!.restate)
            assertEquals(1, taps)
        }
    }

    @Test fun anUnreadBatchCannotBeMistakenForOneStepOfNavigation() {
        for (second in listOf("다음", "열기")) {
            var deliveries = 0
            val wish = Asked("다음 사진 보여 줘")
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    assertEquals(0, deliveries)
                    deliveries = order.list("steps").size
                    JSONObject().put("did", deliveries).put("unseen", "no picture")
                }
                "start" -> view("button|다음|", "button|열기|", "item|안내|")
                else -> view("button|다음|", "item|두 번째 사진|")
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                "Before the earlier press:" in m.getJSONObject(m.length() - 1).optString("content") -> "DISTINCT"
                deliveries == 0 -> "tap \"다음\" \"$second\""
                else -> "tap \"다음\""
            } })
            val said = agent.run(wish)
            assertTrue(agent.finish(wish.revision, said)!!.restate)
            assertEquals(2, deliveries)
        }
    }

    @Test fun anObservedSelectionAndNextBelongToTheGuideNotThePhoto() {
        val screens = listOf(view("button|밝게|", "button|다음|", "item|안내|"),
            view("button|다음|", "item|첫 사진|"), view("button|다음|", "item|두 번째 사진|"))
        val deliveries = mutableListOf<List<Int>>()
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val ids = order.list("steps").map { it.getInt("id") }
                deliveries += ids
                screens[deliveries.size].put("did", ids.size)
            }
            else -> screens[deliveries.size]
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.verifying() -> if ("두 번째 사진" in m.screenPrompt()) "VERIFIED" else "MORE"
                "Before the earlier press:" in data -> if ("안내" in data && "첫 사진" in data) "DISTINCT" else "SAME"
                "Pressed:" in data -> "ALL"
                deliveries.isEmpty() -> "tap \"밝게\" \"다음\""
                else -> "tap \"다음\""
            }
        })
        assertNull(agent.run("밝게 설정하고 다음 사진 보여 줘"))
        assertEquals(listOf(listOf(1, 2), listOf(1)), deliveries)
    }

    @Test fun aLaterButtonInABatchCanStartANewStage() {
        val screens = listOf(view("button|다음|", "item|안내 1쪽|"),
            view("button|다음|", "item|안내 2쪽|", "button|밝게|"),
            view("button|다음|", "item|안내 2쪽|", "button|밝게|selected"),
            view("button|다음|", "item|첫 사진|"), view("button|다음|", "item|두 번째 사진|"))
        val delivered = mutableListOf<Int>()
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val ids = order.list("steps").map { it.getInt("id") }
                delivered += ids
                screens[delivered.size].put("did", ids.size)
            }
            else -> screens[delivered.size]
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.verifying() -> if ("두 번째 사진" in m.screenPrompt()) "VERIFIED" else "MORE"
                "Before the earlier press:" in data -> if ("안내" in data) "DISTINCT" else "SAME"
                "Pressed:" in data -> "ALL"
                delivered.size == 1 -> "tap \"밝게\" \"다음\""
                else -> "tap \"다음\""
            }
        })
        assertNull(agent.run("밝게 설정하고 다음 사진 보여 줘"))
        assertEquals(listOf(1, 3, 1, 1), delivered)
    }

    @Test fun aSelectionBetweenStagesDoesNotSpendTheNextStagesPress() {
        val screens = listOf(view("button|다음|", "item|안내 1쪽|"),
            view("button|다음|", "button|밝게|", "item|표시 설정|"),
            view("button|다음|", "button|밝게|selected", "item|표시 설정|"),
            view("button|다음|", "item|설정 미리보기|"), view("item|설정 완료|"))
        val delivered = mutableListOf<Int>()
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                delivered += order.list("steps").single().getInt("id")
                if (delivered.size == 3) JSONObject().put("did", 1).put("unseen", "no picture")
                else screens[delivered.size].put("did", 1)
            }
            else -> screens[delivered.size]
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> if ("설정 완료" in m.screenPrompt()) "VERIFIED" else "MORE"
            "Before the earlier press:" in m.getJSONObject(m.length() - 1).optString("content") -> "DISTINCT"
            delivered.size == 1 -> "tap \"밝게\""
            delivered.size == 4 -> "done"
            else -> "tap \"다음\""
        } })
        assertNull(agent.run("밝은 화면을 선택하고 설정 마법사를 끝까지 진행해 줘"))
        assertEquals(listOf(1, 2, 1, 1), delivered)
    }

    @Test fun separateGuidePagesCanProgressPastTheRepeatLimit() {
        for (sameName in listOf(false, true)) finishGuide(sameName)
    }

    private fun finishGuide(sameName: Boolean) {
        var page = 1
        var chosen = false
        val choices = mutableListOf<Int>()
        fun label() = if (sameName) "사용" else "옵션 $page"
        fun screen() = if (page == 13) view("item|설정 완료|") else
            view("button|다음|", "button|${label()}|${if (chosen) "selected" else ""}", "item|설정 $page 단계|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val steps = order.list("steps")
                for (step in steps) {
                    if (step.getInt("id") == 2) {
                        assertFalse(chosen)
                        choices += page
                        chosen = true
                    } else {
                        assertTrue(chosen)
                        page++
                        chosen = false
                    }
                }
                screen().put("did", steps.size)
            }
            else -> screen()
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.verifying() -> if ("설정 완료" in m.screenPrompt()) "VERIFIED" else "MORE"
                "Before the earlier press:" in data -> "DISTINCT"
                "Pressed:" in data -> "MORE"
                page == 13 -> "done"
                chosen -> "tap \"다음\""
                else -> "tap \"${label()}\" \"다음\""
            }
        })
        assertNull(agent.run("각 단계의 옵션을 선택하고 설정 마법사를 끝까지 진행해 줘"))
        assertEquals((1..12).toList(), choices)
        assertEquals(13, page)
    }

    @Test fun aCorrectionCanStartTheGuideOverWithoutInheritingItsVisitedPages() {
        val wish = Asked("안내를 끝까지 넘겨 줘")
        var page = 1
        var restarted = false
        val pages = mutableListOf<Int>()
        fun screen() = view("button|다음|", "button|처음으로|", "item|안내 $page 쪽|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                if (order.list("steps").single().getInt("id") == 2) {
                    assertFalse(restarted)
                    restarted = true
                    page = 1
                } else {
                    pages += page++
                    if (!restarted && page == 13) wish.change("처음부터 다시 보여 줘", "안내를 처음부터 끝까지 다시 넘겨 줘")
                }
                screen().put("did", 1)
            }
            else -> screen()
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.counting() -> "KEEP"
                m.verifying() -> if (restarted && page == 13) "VERIFIED" else "MORE"
                data.startsWith("Old request:") -> "NONE"
                "Before the earlier press:" in data -> "DISTINCT"
                "Pressed:" in data -> "MORE"
                page < 13 -> "tap \"다음\""
                !restarted -> "tap \"처음으로\""
                else -> "done"
            }
        })
        assertNull(agent.run(wish))
        assertEquals((1..12).toList() + (1..12), pages)
    }

    @Test fun returningToAnEarlierPageWithATickingClockDoesNotBuyMorePresses() {
        var taps = 0
        fun screen() = view("button|다음|", "item|안내 ${1 + taps % 2}쪽|", "item|00:${10 + taps}|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                assertEquals(1, order.list("steps").single().getInt("id"))
                taps++
                screen().put("did", 1)
            }
            else -> screen()
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            "Before the earlier press:" in m.getJSONObject(m.length() - 1).optString("content") -> "DISTINCT"
            else -> "tap \"다음\""
        } })
        assertNotNull(agent.run("사용 안내를 끝까지 넘겨 줘"))
        assertEquals("Continued around the same two pages", 10, taps)
    }

    @Test fun aLongAdjustmentCanFinishInABatchAfterOnePress() {
        var level = 0
        fun screen() = view("button|크게|", "item|음량 $level|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val steps = order.list("steps")
                assertTrue(steps.all { it.getInt("id") == 1 })
                level += steps.size
                assertTrue(level <= 12)
                screen().put("did", steps.size)
            }
            else -> screen()
        } }, { m, _ ->
            val data = m.getJSONObject(m.length() - 1).optString("content")
            when {
                m.routing() -> "TASK"
                m.verifying() -> if (level == 12) "VERIFIED" else "MORE"
                "Before the earlier press:" in data -> "SAME"
                "Pressed:" in data -> if (level == 12) "ALL" else "MORE"
                level == 0 || level == 12 -> "tap \"크게\""
                else -> "tap" + " \"크게\"".repeat(12 - level)
            }
        })
        assertNull(agent.run("음량 12칸 올려 줘"))
        assertEquals(12, level)
    }

    @Test fun pressesBeforeAnOppositeChangeCannotProveTheNetResult() {
        val wish = Asked("음량 두 칸 올려 줘")
        var level = 0
        var deliveries = 0
        var checks = 0
        fun screen() = view("button|크게|", "button|작게|", "item|음량 $level|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                level += if (order.list("steps").single().getInt("id") == 1) 1 else -1
                when (++deliveries) {
                    2 -> wish.change("아니 한 칸만", "음량 한 칸만 올려 줘")
                    3 -> wish.change("아니 두 칸", "음량 두 칸 올려 줘")
                    4 -> fail("Do not try another press while the count and outcome disagree")
                }
                screen().put("did", 1)
            }
            else -> screen()
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.counting() -> "TOTAL"
            m.verifying() -> {
                checks++
                assertFalse("successful changes from pressing" in m.screenPrompt())
                "MORE"
            }
            m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
            m.getJSONObject(m.length() - 1).optString("content").contains("Pressed:") -> if (deliveries >= 2) "ALL" else "MORE"
            deliveries == 2 -> "tap \"작게\""
            else -> "tap \"크게\""
        } })
        val said = agent.run(wish)
        assertTrue(agent.finish(wish.revision, said)!!.restate)
        assertEquals(1, checks)
        assertEquals(1, level)
        assertEquals(3, deliveries)
    }

    @Test fun aCorrectedNumberIsEnteredAsAWholeEvenWhenItSharesKeysWithTheOldOne() {
        val wish = Asked("300 눌러 줘")
        val events = mutableListOf<List<Int>>()
        var displayed = ""
        fun screen() = view("button|0|", "button|3|", "button|5|", "button|지움|", "item|$displayed|")
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val ids = order.list("steps").map { it.getInt("id") }
                events += ids
                for (key in ids) displayed = if (key == 4) "" else displayed + "035"[key - 1]
                if (events.size == 1) wish.change("아니 500", "500 눌러 줘")
                screen().put("did", ids.size)
            }
            else -> screen()
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> if (displayed == "500") "VERIFIED" else "MORE"
            m.counting() -> error("Keys in dial are digits, not adjustments")
            m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> "NONE"
            events.isEmpty() -> "dial 300"
            events.size == 1 -> "tap \"지움\"\ndial 500"
            else -> "done"
        } })
        assertNull(agent.run(wish))
        assertEquals(listOf(listOf(2, 1, 1), listOf(4, 3, 1, 1)), events)
        assertEquals("500", displayed)
    }

    @Test fun aSecondLaunchCorrectionRetiresTheOldPressCount() {
        for (duringSelection in listOf(true, false)) {
            val wish = Asked("내 일정 보여 줘")
            val opened = mutableListOf<String>()
            var taps = 0
            fun change() = wish.change("아니 하늘", "하늘 열어 줘")
            fun phone(order: JSONObject) = when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> {
                    assertEquals(1, ++taps)
                    wish.change("아니 누리 열어 줘", "누리 열어 줘")
                    view("item|오늘|").put("did", 1)
                }
                "launchers" -> {
                    if (duringSelection && wish.words == "누리 열어 줘") change()
                    JSONObject().put("launchers", JSONObject().put("누리", "example.one/Main").put("하늘", "example.two/Main"))
                }
                "launch" -> {
                    opened += order.getString("name")
                    if (!duringSelection && opened.last() == "누리") change()
                    JSONObject().put("package", order.getString("component").substringBefore('/'))
                }
                else -> view("button|메뉴|")
            }
            val answer: (JSONArray, Boolean) -> String = { m, _ -> when {
                !m.routing() -> "tap \"메뉴\""
                taps == 0 -> "TASK"
                else -> "APP ${wish.words.substringBefore(' ')}"
            } }
            val first = Agent(::phone, answer)
            val said = first.run(wish)
            assertNull(first.finish(wish.revision, said))
            val last = Agent(::phone, answer, before = first.done())
            assertNull(last.run(wish))
            assertEquals(if (duringSelection) listOf("하늘") else listOf("누리", "하늘"), opened)
            assertEquals(1, taps)
        }
    }

    @Test fun aServerFailureWithoutACorrectionKeepsTheCauseAndFollowUp() {
        for (reason in listOf("Connect to Tailscale first.", "The server didn’t accept the API key.", "The server took too long to answer.")) {
            val wish = Asked("내 일정 보여 줘")
            var taps = 0
            val agent = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> view("item|오늘|").put("did", ++taps)
                else -> view("button|메뉴|")
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                taps == 0 -> "tap \"메뉴\""
                else -> throw ServerFailure(reason)
            } })
            val message = agent.run(wish)
            val end = agent.finish(wish.revision, message)!!
            assertFalse(end.restate)
            wish.end(end.message)
            assertEquals(reason, wish.reply)
            assertEquals(1, taps)
            assertEquals(wish.first, joined("다시 해 봐", wish) { m ->
                assertTrue("Answer: $reason" in m.getJSONObject(m.length() - 1).getString("content"))
                wish.first
            })
        }
    }

    @Test fun aCorrectionDuringAPriceCheckSupersedesThePendingPress() {
        val wish = Asked("우유 보여 줘")
        val shop = view("button|우유|", "button|두유|").also { it.list("elements")[0].put("doubt", "우유 2,500원") }
        val touched = mutableListOf<Int>()
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                touched += order.list("steps").single().getInt("id")
                view("item|두유|").put("did", 1)
            }
            else -> shop
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> "VERIFIED"
            m.getJSONObject(0).getString("content").startsWith("A phone assistant is about to press") -> {
                wish.change("아니 두유", "두유 보여 줘")
                "OPENS"
            }
            touched.isNotEmpty() -> "done"
            else -> if (wish.words == wish.first) "tap \"우유\"" else "tap \"두유\""
        } }).run(wish))
        assertEquals(listOf(2), touched)
        for (reply in listOf("OPENS or DOES", "OPENS? No, DOES.", "OPENS\nDOES", "", "DOES"))
            assertFalse(reply, harmless("우유 2,500원") { reply })
    }

    @Test fun whatTellsOfAPriceIsPressedOnlyWhenItIsFoundHarmless() {
        val card = "라온테이블 · 12,000원"
        for ((atOnce, harmless) in listOf(true to true, true to false, false to true, false to false)) {
            var asked = 0
            var opened = false
            val shop = view("button|라온테이블|", app = "주문").also { if (atOnce) it.getJSONArray("elements").getJSONObject(0).put("doubt", card) }
            val said = Agent({ order -> when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "act" -> if (order.getJSONArray("cleared").let { c -> (0 until c.length()).any { c.getString(it) == card } })
                    view("item|돈까스|", app = "주문", look = 2).put("did", 1).also { opened = true }
                    else JSONObject(shop.toString()).put("did", 0).put("refused", "left to the user's own hand: $card").put("doubt", card)
                else -> if (opened) view("item|돈까스|", app = "주문") else shop
            } }, { m, _ -> when {
                m.routing() -> "TASK"
                m.verifying() -> "VERIFIED"
                m.getJSONObject(0).optString("content").startsWith("A phone assistant is about to press") -> {
                    assertEquals(card, m.getJSONObject(m.length() - 1).getString("content"))
                    asked++
                    if (harmless) "OPENS." else "DOES"
                }
                opened -> "done"
                else -> {
                    // Being asked about is no failure of the press.
                    if (harmless) assertFalse("FAILED" in m.screenPrompt())
                    "tap \"라온테이블\""
                }
            } }).run("라온테이블 보여 줘")
            assertEquals(harmless, opened)
            assertEquals(if (harmless) null else "남은 버튼은 직접 눌러 주세요.", said)
            assertEquals(1, asked)
        }
    }

    @Test fun whatWasDoneIsKnownToWhoeverGoesOnWithTheRequest() {
        val phone = settings()
        val first = Agent(phone, { m, _ -> if (m.routing()) "TASK" else if (m.screenPrompt().contains("open 설정 -> done")) throw inc.`fun`.joyride.ServerFailure("no answer") else "open 설정" })
        assertThrows(inc.`fun`.joyride.ServerFailure::class.java) { first.run("일반으로 가 줘") }
        assertEquals("일반으로 가 줘", first.done().single().first)
        var told = ""
        // Nobody says what is left over: that does not end the request.
        assertNull(Agent(phone, { m, _ -> when {
            m.routing() -> "TASK"
            m.verifying() -> "VERIFIED"
            m.getJSONObject(m.length() - 1).get("content").toString().startsWith("Old request: ") -> throw inc.`fun`.joyride.ServerFailure("no answer")
            else -> { told = m.screenPrompt(); "done" }
        } }, before = first.done()).run("휴대전화 정보로 가 줘"))
        assertTrue("1. (when his request was still: 일반으로 가 줘) open 설정 -> done" in told)
    }

    @Test fun aSentenceDuringTheWorkMakesOneRequest() {
        val wish = Asked("내일 7시 알람 맞춰 줘")
        wish.change("아니 8시", changed("아니 8시", wish) { messages ->
            assertEquals("Request: 내일 7시 알람 맞춰 줘\nHe says: 아니 8시", messages.getJSONObject(messages.length() - 1).getString("content"))
            " 내일 8시 알람 맞춰 줘 "
        }!!)
        assertEquals("내일 8시 알람 맞춰 줘", wish.words)
        // Nobody could tell what it is now: his words are kept instead of being lost.
        wish.change("이름은 약", "")
        assertEquals("내일 8시 알람 맞춰 줘\nWhile you were at it he added: 이름은 약", wish.words)
        assertEquals("내일 7시 알람 맞춰 줘", wish.first)
        // He may go back to what he said first.
        changed("아니 처음 시간으로", wish) { messages ->
            assertTrue("\nHe said before: 내일 7시 알람 맞춰 줘 / 아니 8시 / 이름은 약\nHe says: 아니 처음 시간으로" in messages.getJSONObject(messages.length() - 1).getString("content"))
            ""
        }
    }

    @Test fun nothingIsDecidedWhileASentenceIsBeingUnderstood() = runBlocking {
        val wish = Asked("불 켜 줘")
        val listening = Listening()
        withTimeout(1_000) { listening.settled() }
        listening.hold()
        listening.hold()
        val waiting = async(Dispatchers.Default) { listening.settled(); wish.words }
        listening.release()
        delay(100)
        assertFalse(waiting.isCompleted)
        wish.change("아니 꺼", "불 꺼 줘")
        listening.release()
        assertEquals("불 꺼 줘", withTimeout(1_000) { waiting.await() })
        listening.hold()
        // A new session is independent. Cancelling a wait must not silently release an outstanding sentence.
        withTimeout(1_000) { Listening().settled() }
        assertNull(kotlinx.coroutines.withTimeoutOrNull(50) { listening.settled(); true })
        assertNull(kotlinx.coroutines.withTimeoutOrNull(50) { listening.settled(); true })
        listening.release()
        withTimeout(1_000) { listening.settled() }
    }

    @Test fun anUnknownAppIsThoughtAboutOnceAndThenAskedFor() {
        val thought = mutableListOf<Boolean>()
        val orders = mutableListOf<String>()
        val phone = settings()
        fun agent(vararg replies: String): Agent {
            val answers = model(*replies, thought = thought)
            return Agent({ order -> orders += order.getString("op"); phone(order) }, { messages, think ->
                if (messages.judgingReply()) "NAME" else answers(messages, think)
            })
        }
        assertEquals("어느 앱을 열까요?", agent("say 헬로라는 앱이 없어요.", "say 어느 앱을 열까요?").run("헬로 실행해 줘"))
        assertEquals(listOf(false, true), thought)
        assertFalse("act" in orders)
        assertNull(agent("say 설종이라는 앱이 없어요.", "open 설정", "done").run("설종 실행해 줘"))
    }

    @Test fun reachingTheAssistantDuringATaskIsNotCompletion() {
        val result = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("Veloride")))
            "start" -> view("item|Veloride|", app = "홈")
            "act" -> JSONObject().put("did", 1).put("self", true)
            else -> error("Unexpected phone action")
        } }, { m, _ -> if (m.routing()) "TASK" else "open Veloride" }).run("벨로라이드 열어서 설정 찾아 줘")
        assertEquals("Veloride 화면이 계속 열려 있어 멈췄어요.", result)
    }

    @Test fun onlyWhatIsSaidToJoyCounts() {
        assertEquals(Heard.NEW, sort("집으로 가 줘", null, false) { "NEW" })
        assertEquals(Heard.MORE, sort("회사로", "집으로 가 줘", true) { "more." })
        assertEquals(Heard.NONE, sort("감사합니다.", null, false) { "NONE" })
        assertEquals(Heard.NONE, sort("감사합니다.", null, false) { "I think it is thanks" })
        assertEquals(Heard.NONE, sort("그만", null, false) { "STOP" })
    }

    @Test fun distinguishStoppingPlaybackFromStoppingJoy() {
        fun classify(text: String, working: Boolean, first: String, second: String): Heard {
            val responses = listOf(first, second).iterator()
            return sort(text, "방금 목록을 찾아 줘", working) { responses.next() }
        }
        assertEquals(Heard.NEW, classify("노래 정지", false, "STOP", "new."))
        assertEquals(Heard.NEW, classify("노래 정지", true, "STOP", "NEW"))
        assertEquals(Heard.STOP, classify("그만해", true, "STOP", "stop."))
        assertEquals(Heard.NONE, classify("여기 지금 색 바꿀래?", true, "NEW", "NONE"))
    }

    /** A phone on which [refused] comes of pressing 최근 통화, and anything else leads to another screen. */
    private fun calls(refused: String): (JSONObject) -> JSONObject {
        val first = view("button|최근 통화|", "button|연락처|", app = "전화")
        val other = view("item|엄마|", app = "연락처", look = 2)
        var current = first
        return { order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("전화")))
            "start", "look" -> current
            else -> if (order.getJSONArray("steps").getJSONObject(0).optInt("id") == 2) JSONObject(other.toString()).put("did", 1).also { current = other }
                else JSONObject(first.toString()).put("did", 0).put("refused", refused)
        } }
    }

    @Test fun answersAreStillCheckedAfterAPressLeftToTheUser() {
        val refused = "left to the user's own hand: 최근 통화"
        val said = Agent(calls(refused), model("tap \"최근 통화\"", "tap \"연락처\"", "say 오후 7시 45분이에요.", "say 최근 통화는 직접 눌러 주세요."))
            .run("마지막 통화가 언제야?")
        assertEquals("최근 통화는 직접 눌러 주세요.", said)
        // Straight after the refusal, naming the button is the answer.
        assertEquals("최근 통화는 직접 눌러 주세요.", Agent(calls(refused), model("tap \"최근 통화\"", "say 최근 통화는 직접 눌러 주세요."))
            .run("마지막 통화가 언제야?"))
    }

    @Test fun stepsThatCannotBeDoneAreNotTriedForEver() {
        for ((reply, refused, end) in listOf(
            Triple("open 카카오", "no app called 카카오", "어떻게 해야 할지 찾지 못해 멈췄어요."),
            Triple("tap \"최근 통화\"", "left to the user's own hand: 최근 통화", "남은 버튼은 직접 눌러 주세요."),
            Triple("tap \"없는 버튼\"", "", "어떻게 해야 할지 찾지 못해 멈췄어요."))) {
            var asked = 0
            assertEquals(end, Agent(calls(refused), { m, _ -> if (m.routing()) "TASK" else reply.also { asked++ } }).run("해 줘"))
            assertTrue(reply, asked in 4..6)
        }
    }

    private fun blank(window: Int = 0, repainted: Boolean = false) = view(app = "스토어", repainted = repainted).put("window", window)

    /** A sheet that reports nothing. Each press reaches it and brings the next of [screens], then the sheet as it was. */
    private fun sheet(presses: MutableList<String>, vararg screens: JSONObject, onPress: () -> Unit = {}): (JSONObject) -> JSONObject {
        var current = blank()
        return { order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start", "look" -> current
            else -> {
                presses += order.list("steps").single().getString("do")
                onPress()
                current = screens.getOrNull(presses.size - 1) ?: blank()
                JSONObject(current.toString()).put("did", 1)
            }
        } }
    }

    /** Each tap on another point under another name, so that only the count of unanswered presses can end it. */
    private fun tapping(): (JSONArray, Boolean) -> String {
        var point = 0
        return { m, _ -> if (m.routing()) "TASK" else if ("button \"버튼\"" in m.screenPrompt()) "tap \"버튼\""
            else "tap ${++point * 100},500 \"칸$point\"" }
    }

    private fun pressHimself(item: String) = "이 화면은 제가 대신 누를 수 없어요. ‘$item’ 항목을 직접 눌러 주세요."

    @Test fun theSecondUnansweredPressInAWindowThatReportsNothingLeavesTheItemToHim() {
        val presses = mutableListOf<String>()
        val said = Agent(sheet(presses), { m, _ -> if (m.routing()) "TASK" else "tap 500,485 \"앱 및 기기 관리\"" }).run("해 줘")
        assertEquals(pressHimself("앱 및 기기 관리"), said)
        assertEquals(2, presses.size)
    }

    @Test fun aPointWithoutANameStillMakesASentence() {
        val presses = mutableListOf<String>()
        val said = Agent(sheet(presses), { m, _ -> if (m.routing()) "TASK" else "hold 500,485" }).run("해 줘")
        assertEquals("이 화면은 제가 대신 누를 수 없어요. 원하시는 항목을 직접 눌러 주세요.", said)
        assertEquals(2, presses.size)
    }

    @Test fun aDrawnWindowWhoseFirstPressWorksGoesOnThroughLaterMisses() {
        val presses = mutableListOf<String>()
        // The first press works, two miss, the fourth opens another window in which none is answered.
        val said = Agent(sheet(presses, blank(repainted = true), blank(), blank(), blank(1, repainted = true), blank(1), blank(1)),
            tapping()).run("해 줘")
        assertEquals(pressHimself("칸6"), said)
        assertEquals(6, presses.size)
    }

    @Test fun aCorrectionKeepsTheCountOfUnansweredPresses() {
        val wish = Asked("관리 열어 줘")
        val presses = mutableListOf<String>()
        var seen = ""
        val said = Agent(sheet(presses) { if (wish.words == wish.first) wish.change("관리 눌러", "관리 눌러 줘") },
            { m, _ -> when { m.routing() -> "TASK"; m.counting() -> "KEEP"; else -> "tap 500,485 \"관리\"".also { seen = m.getJSONObject(m.length() - 1).get("content").toString() } } }).run(wish)
        assertTrue(seen, "Request: 관리 눌러 줘" in seen)
        assertEquals(pressHimself("관리"), said)
        assertEquals(2, presses.size)
    }

    @Test fun aWindowThatBecomesReadableForgetsThatItAnswered() {
        val presses = mutableListOf<String>()
        // Its second press brings up words, so presses work there. Back with nothing to read, that is forgotten.
        val said = Agent(sheet(presses, blank(), view("button|버튼|", app = "스토어").put("window", 0)), tapping()).run("해 줘")
        assertEquals(pressHimself("칸4"), said)
        assertEquals(5, presses.size)
    }

    @Test fun aWindowThatBecomesReadableStartsTheCountAgain() {
        val presses = mutableListOf<String>()
        // After one dead press, words come and go with no press read back: only the screen itself tells of it.
        val readable = view("button|버튼|", app = "스토어").put("window", 0).put("unseen", "no picture")
        val said = Agent(sheet(presses, blank(), readable, blank().put("unseen", "no picture")), tapping()).run("해 줘")
        assertEquals(pressHimself("칸4"), said)
        assertEquals(5, presses.size)
    }

    @Test fun aDragScrollOrZoomThatChangedThePictureShowsThatTheWindowTakesTouches() {
        for (touch in listOf("drag 500,700 500,300", "scroll down 200,500", "zoom in 500,500")) {
            val presses = mutableListOf<String>()
            var point = 0
            val said = Agent(sheet(presses, blank(repainted = true)), { m, _ -> if (m.routing()) "TASK" else if (presses.isEmpty()) touch
                else "tap ${++point * 100},500 \"칸$point\"" }).run("해 줘")
            assertEquals(touch, "눌러 봤지만 화면이 바뀌지 않아 멈췄어요.", said)
            assertEquals(touch, 5, presses.size)
        }
        // Back is no touch: it only starts the count again.
        val presses = mutableListOf<String>()
        var point = 0
        val said = Agent(sheet(presses, blank(repainted = true)), { m, _ -> if (m.routing()) "TASK" else if (presses.isEmpty()) "back"
            else "tap ${++point * 100},500 \"칸$point\"" }).run("해 줘")
        assertEquals(pressHimself("칸2"), said)
        assertEquals(3, presses.size)
    }

    @Test fun aDragBetweenThePressesIsNotCounted() {
        val presses = mutableListOf<String>()
        val said = Agent(sheet(presses), { m, _ -> when {
            m.routing() -> "TASK"
            presses.size == 1 -> "drag 500,700 500,300"
            else -> "tap 500,485 \"관리\""
        } }).run("해 줘")
        assertEquals(pressHimself("관리"), said)
        assertEquals(listOf("tap", "drag", "tap"), presses)
    }

    @Test fun whatElseTheAppHoldsOpenBehindTheSheetDoesNotStartTheCountAgain() {
        val presses = mutableListOf<String>()
        val said = Agent(sheet(presses, blank().put("windows", JSONArray(listOf(0, 7)))),
            { m, _ -> if (m.routing()) "TASK" else "tap 500,485 \"관리\"" }).run("해 줘")
        assertEquals(pressHimself("관리"), said)
        assertEquals(2, presses.size)
    }

    @Test fun aCorrectionDuringTheSecondPressDoesNotBringAThird() {
        // A step that is no press still goes its way.
        for (first in listOf(null, "back")) {
            val wish = Asked("관리 열어 줘")
            val presses = mutableListOf<String>()
            val said = Agent(sheet(presses) { if (presses.size == 2) wish.change("설정 눌러", "설정 눌러 줘") }, { m, _ -> when {
                m.routing() -> "TASK"
                m.counting() -> "KEEP"
                "Request: 설정 눌러 줘" !in m.screenPrompt() -> "tap 500,485 \"관리\""
                first != null && presses.size == 2 -> first
                else -> "tap 300,300 \"설정\""
            } }).run(wish)
            assertEquals(pressHimself("설정"), said)
            assertEquals(listOfNotNull("tap", "tap", first), presses)
        }
    }

    /**
     * One press that changes nothing on [screen], then [reply], taken for [verdict] and borne out by the reader of the screen or not,
     * and the same press again. What was said, and how many presses there were.
     */
    private fun repliedAfterOnePress(screen: JSONObject, reply: String, verdict: String, checked: String = "UNKNOWN"): Pair<String?, Int> {
        var presses = 0
        return Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> JSONObject(screen.toString()).put("did", 1).also { presses++ }
            else -> screen
        } }, { m, _ -> when {
            m.routing() -> "TASK"
            m.judgingReply() -> verdict
            m.reading() -> m.observed()
            m.verifying() -> checked
            presses == 1 && "not supported" !in m.screenPrompt() -> "say $reply"
            else -> "tap 500,485 \"관리\""
        } }).run("관리 열어 줘") to presses
    }

    @Test fun afterAnUnansweredPressAReplyLeavingItToHimIsToldOnlyWhenItIsBorneOut() {
        val reply = "‘관리’ 항목을 직접 눌러 주세요."
        assertEquals(reply to 1, repliedAfterOnePress(blank(), reply, "HAND", "VERIFIED"))
        val claim = "설치는 끝냈어요. 실행은 직접 눌러 주세요."
        assertEquals(pressHimself("관리") to 2, repliedAfterOnePress(blank(), claim, "HAND"))
    }

    @Test fun afterAnUnansweredPressGivingUpNamesTheItem() {
        val reply = "관리 메뉴를 열 수 없어요."
        assertEquals(pressHimself("관리") to 1, repliedAfterOnePress(blank(), reply, "LOST"))
        // Where there is something to read, the reply is checked as any other.
        assertNotEquals(pressHimself("관리"), repliedAfterOnePress(view("button|버튼|"), reply, "LOST").first)
    }
}

package inc.`fun`.joyride.skydive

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
        assertEquals("nothing here is called \"9\"", understand("tap \"9\"", keypad).wrong)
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
    }

    private val stopped = view("button|시작|")
    private val runs = view("button|일시중지|", "item|12|", look = 2)

    /** Whether the model is asked if opening an app was all, which happens beside the question for the next step. */
    private fun JSONArray.opened() = getJSONObject(length() - 1).get("content").toString().startsWith("Request: ")
    private fun JSONArray.routing() = getJSONObject(0).optString("content").startsWith("Decide what the owner wants")

    /** Gives [replies] one after the other, and finds that what is not on a screen is no answer. */
    private fun model(vararg replies: String, thought: MutableList<Boolean> = mutableListOf()): (JSONArray, Boolean) -> String {
        val left = replies.toMutableList()
        return { messages, think ->
            val asked = messages.getJSONObject(messages.length() - 1).get("content").toString()
            when {
                messages.routing() -> "TASK"
                messages.opened() -> "MORE"
                !asked.startsWith("Request to a phone assistant") -> { thought += think; left.removeAt(0) }
                "화면에 없" in asked -> "LOST"
                else -> "FACT"
            }
        }
    }

    /** A phone with a stop watch; [replies] are the model's. */
    private fun agent(ways: Ways, orders: MutableList<String>, vararg replies: String): Agent {
        return Agent({ order ->
            orders += order.getString("op")
            when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray(listOf("시계")))
                "start" -> if (order.getBoolean("look")) stopped else JSONObject()
                "path" -> JSONObject(runs.toString()).put("did", order.getJSONArray("steps").length())
                else -> JSONObject(runs.toString()).put("did", order.getJSONArray("steps").length())
            }
        }, model(*replies), ways)
    }

    @Test fun learnedWayRunsAgainWithoutAskingForSteps() {
        val file = folder.newFile()
        file.delete()
        val first = mutableListOf<String>()
        assertNull(agent(Ways(file, "a / 16"), first, "tap \"시작\"", "done").run("시작해 줘"))
        assertEquals(listOf("start", "apps", "act"), first)
        val again = mutableListOf<String>()
        assertNull(agent(Ways(file, "a / 16"), again).run("시작해 줘"))
        assertEquals(listOf("start", "path"), again)
        assertEquals(listOf("일시중지"), Ways(file, "a / 16").exact("시작해 줘")!!.outcome)
        // Another version of Android has other screens.
        assertNull(Ways(file, "a / 17").exact("시작해 줘"))
    }

    @Test fun wayThatNoLongerFitsIsForgotten() {
        val ways = Ways(folder.newFile(), "a / 16")
        ways.learn("시작해 줘", listOf(JSONObject().put("do", "open").put("name", "시계"), JSONObject().put("do", "tap").put("label", "옛 버튼")), listOf("x"))
        val said = Agent({ order ->
            when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "start" -> JSONObject()
                else -> JSONObject(stopped.toString()).put("did", 1).put("refused", "not on this screen")
            }
        }, model("say 안 돼요."), ways).run("시작해 줘")
        assertEquals("안 돼요.", said)
        assertNull(ways.exact("시작해 줘")?.takeIf { it.outcome == listOf("x") })
    }

    /** A phone on which the learned way ends as [replay] says. */
    private fun replaying(ways: Ways, replay: JSONObject, vararg replies: String): Agent {
        return Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> JSONObject()
            "path" -> replay
            else -> JSONObject(runs.toString()).put("did", 1)
        } }, model(*replies), ways)
    }

    private val open = JSONObject().put("do", "open").put("name", "시계")

    @Test fun wayStaysWhenAllWasAlreadyAsWanted() {
        val ways = Ways(folder.newFile(), "a / 16")
        ways.learn("시작해 줘", listOf(open, JSONObject().put("do", "tap").put("label", "시작")), listOf("일시중지"))
        assertNull(replaying(ways, JSONObject(runs.toString()).put("did", 1).put("refused", "in another state than before: 시작"), "done").run("시작해 줘"))
        assertEquals(2, ways.exact("시작해 줘")!!.steps.length())
        assertEquals(listOf("일시중지"), ways.exact("시작해 줘")!!.outcome)
    }

    @Test fun wayThatWasTooShortGrows() {
        val ways = Ways(folder.newFile(), "a / 16")
        ways.learn("시작해 줘", listOf(open), emptyList())
        assertNull(replaying(ways, JSONObject(stopped.toString()).put("did", 1), "tap \"시작\"", "done").run("시작해 줘"))
        assertEquals(2, ways.exact("시작해 줘")!!.steps.length())
        assertEquals(listOf("일시중지"), ways.exact("시작해 줘")!!.outcome)
    }

    @Test fun stopsWhenNothingEverChanges() {
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> stopped
            else -> JSONObject(stopped.toString()).put("did", 1)
        } }, { m, _ -> if (m.routing()) "TASK" else "tap 5,5" }, Ways(folder.newFile(), "a")).run("해 줘")
        assertEquals("눌러 봤지만 화면이 바뀌지 않아 멈췄어요.", said)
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

    @Test fun searchGoesOnWhereTheThingIsNotAndRemembersTheStraightWay() {
        val ways = Ways(folder.newFile(), "a / 17")
        val thought = mutableListOf<Boolean>()
        val said = Agent(settings(), model("open 설정", "tap \"일반\"", "say 이 화면에 없어요.", "back", "tap \"휴대전화 정보\"", "say 17이에요.", thought = thought), ways).run("버전이 뭐야?")
        assertEquals("17이에요.", said)
        // It thinks only once it has gone wrong.
        assertEquals(listOf(false, false, false, true, true, true), thought)
        val way = ways.exact("버전이 뭐야?")!!
        assertTrue(way.answer)
        assertEquals(listOf("open 설정", "tap 휴대전화 정보"), List(way.steps.length()) { way.steps.getJSONObject(it) }.map { it.getString("do") + " " + it.optString("label", it.optString("name")) })
        // The next time only the answer is read anew.
        assertEquals("17이에요.", Agent(settings(), model("say 17이에요."), ways).run("버전이 뭐야?"))
    }

    @Test fun numberThatIsNotOnTheScreenIsNotBelieved() {
        assertEquals("17", unseen("안드로이드 17이에요.", view("item|안드로이드|")))
        assertNull(unseen("08:05이에요.", view("item|8:05|")))
        val said = Agent(settings(), model("open 설정", "say 안드로이드 16이에요.", "tap \"휴대전화 정보\"", "say 17이에요."), Ways(folder.newFile(), "a")).run("버전이 뭐야?")
        assertEquals("17이에요.", said)
    }

    @Test fun searchEndsWhenTheThingIsNowhere() {
        val ways = Ways(folder.newFile(), "a")
        assertEquals("이 화면에 없어요.", Agent(settings(), { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.length() == 1) "LOST" else "say 이 화면에 없어요."
        }, ways).run("버전이 뭐야?"))
        assertNull(ways.exact("버전이 뭐야?"))
        // In and out of the same section is no search either.
        assertEquals("여러 곳을 찾아봤지만 못 찾았어요. 찾아본 곳: 설정, 일반", Agent(settings(), { messages, _ ->
            val screen = messages.getJSONObject(messages.length() - 1).get("content").toString().substringAfter("Elements:").substringBefore("Steps already")
            if (messages.routing()) "TASK" else if ("마우스" in screen) "back" else if ("일반" in screen) "tap \"일반\"" else "open 설정"
        }, ways).run("버전이 뭐야?"))
    }

    @Test fun failedSearchTellsWhereItWasAndForgetsTheWay() {
        val ways = Ways(folder.newFile(), "a")
        ways.learn("버전이 뭐야?", listOf(JSONObject().put("do", "open").put("name", "설정"), JSONObject().put("do", "tap").put("label", "일반")), emptyList(), answer = true)
        val said = Agent(settings(), model("say 이 화면에 없어요.", "open 설정", "tap \"휴대전화 정보\"", "say 화면에 없어요.", "say 화면에 없어요.", "say 화면에 없어요.", "say 화면에 없어요."), ways).run("버전이 뭐야?")
        assertEquals("여러 곳을 찾아봤지만 못 찾았어요. 찾아본 곳: 설정, 휴대전화 정보", said)
        assertNull(ways.exact("버전이 뭐야?"))
    }

    @Test fun theSameButtonMayLeadToOnePictureAfterAnother() {
        var pressed = 0
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("button|다음|", app = "사진", repainted = true).put("did", 1).also { pressed++ }
            else -> view("button|다음|", app = "사진")
        } }, model("tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "tap \"다음\"", "done"), Ways(folder.newFile(), "a")).run("다섯 장 넘겨 줘"))
        assertEquals(5, pressed)
    }

    @Test fun anAdvertisementInTheWayDoesNotEndTheRequest() {
        val replies = mutableListOf("open 설정", "say 광고가 떠 있어요.", "tap \"휴대전화 정보\"", "done")
        val said = Agent(settings(), { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.opened()) "MORE" else if (messages.length() == 1) "WAIT" else replies.removeAt(0)
        }, Ways(folder.newFile(), "a")).run("휴대전화 정보로 가 줘")
        assertNull(said)
        assertTrue(replies.isEmpty())
    }

    @Test fun whatIsAddedWhileTheModelThinksCountsAtOnce() {
        val wish = Asked("일반으로 가 줘")
        val ways = Ways(folder.newFile(), "a")
        val asked = mutableListOf<String>()
        val replies = mutableListOf("open 설정", "tap \"일반\"", "tap \"휴대전화 정보\"", "done")
        val orders = mutableListOf<String>()
        val phone = settings()
        assertNull(Agent({ order -> order.optJSONArray("steps")?.let { orders += it.toString() }; phone(order) }, { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.opened()) "MORE" else {
                asked += messages.getJSONObject(messages.length() - 1).getJSONArray("content").getJSONObject(1).getString("text")
                if (asked.size == 2) wish.add("아니 휴대전화 정보로")
                replies.removeAt(0)
            }
        }, ways).run(wish.first) { wish.words })
        // The press that was chosen before he said it is not carried out.
        assertEquals(2, orders.size)
        assertTrue("아니 휴대전화 정보로" in asked[2] && "일반으로 가 줘" in asked[2])
        assertNull(ways.exact("일반으로 가 줘"))
    }

    @Test fun talkingOnDoesNotKeepTheWorkFromGoingOn() {
        val wish = Asked("일반으로 가 줘")
        val phone = settings()
        var acts = 0
        val agent = Agent({ order -> if (order.getString("op") == "act") acts++; phone(order) },
            { messages, _ -> if (messages.routing()) "TASK" else if (messages.opened()) "MORE" else "open 설정".also { wish.add("응") } }, Ways(folder.newFile(), "a"))
        agent.run(wish.first) { wish.words }
        assertTrue(acts > 1)
        // What was said last is known not to have counted.
        assertNotEquals(wish.words, agent.heard)
    }

    @Test fun aCorrectionLeavesTheLearnedWayOfThePlainRequest() {
        val ways = Ways(folder.newFile(), "a")
        ways.learn("버전이 뭐야?", listOf(JSONObject().put("do", "open").put("name", "설정"), JSONObject().put("do", "tap").put("label", "휴대전화 정보")), emptyList(), answer = true)
        val wish = Asked("버전이 뭐야?")
        Agent(settings(), { messages, _ ->
            if (messages.routing()) "TASK" else if (messages.length() == 1) "LOST" else {
                if (wish.words == wish.first) wish.add("아니 마우스 버전")
                "say 이 화면에 없어요."
            }
        }, ways).run(wish.first) { wish.words }
        assertNotNull(ways.exact("버전이 뭐야?"))
    }

    @Test fun anAppThatWasAllHeAskedForIsLeftAlone() {
        val ways = Ways(folder.newFile(), "a")
        val phone = settings()
        for (time in 1..2) {
            var acts = 0
            // The name was misheard, so the model would look for it inside the app.
            assertNull(Agent({ order -> if (order.getString("op") == "act") acts++; phone(order) }, { messages, _ ->
                if (messages.routing()) "TASK" else if (messages.opened()) "ALL"
                else if ("App in front: 홈" in messages.getJSONObject(messages.length() - 1).get("content").toString()) "open 설정" else "tap \"일반\""
            }, ways).run("설종 실행해 줘"))
            // The second time the way is known.
            assertEquals(if (time == 1) 1 else 0, acts)
        }
    }

    @Test fun pressingEndsWhereThePictureNeverStandsStill() {
        var pressed = 0
        val said = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> view("button|창 ${pressed++}|", "button|필터|", app = "사진").put("did", 1)
            else -> view("button|필터|", app = "사진")
        } }, { m, _ -> if (m.routing()) "TASK" else "tap \"필터\"" }, Ways(folder.newFile(), "a")).run("별로 실행해 줘")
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
            if (messages.routing()) "TASK" else if ("Pressed: " in asked) {
                if ("Pressed: 2 times" in asked) "ALL" else "MORE"
            } else "tap \"크게\""
        }, Ways(folder.newFile(), "a")).run("두 칸 올려 줘")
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

    @Test fun anUnknownAppIsThoughtAboutOnceAndThenAskedFor() {
        val thought = mutableListOf<Boolean>()
        val orders = mutableListOf<String>()
        val phone = settings()
        fun agent(vararg replies: String): Agent {
            val answers = model(*replies, thought = thought)
            return Agent({ order -> orders += order.getString("op"); phone(order) }, { messages, think ->
                if (messages.length() == 1) "NAME" else answers(messages, think)
            }, Ways(folder.newFile(), "a"))
        }
        assertEquals("어느 앱을 열까요?", agent("say 헬로라는 앱이 없어요.", "say 어느 앱을 열까요?").run("헬로 실행해 줘"))
        assertEquals(listOf(false, true), thought)
        assertFalse("act" in orders)
        assertNull(agent("say 설종이라는 앱이 없어요.", "open 설정", "done").run("설종 실행해 줘"))
    }

    @Test fun nothingIsPressedInVelorideItself() {
        var acts = 0
        assertNull(Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("Veloride")))
            "act" -> JSONObject().put("did", 1).put("self", true).also { acts++ }
            else -> view("item|Veloride|", app = "홈")
        } }, { m, _ -> if (m.routing()) "TASK" else "open Veloride" }, Ways(folder.newFile(), "a")).run("벨로라이드 열어 줘"))
        assertEquals(1, acts)
    }

    @Test fun onlyWhatIsSaidToJoyCounts() {
        assertEquals(Heard.NEW, sort("집으로 가 줘", null) { "NEW" })
        assertEquals(Heard.MORE, sort("회사로", "집으로 가 줘") { "more." })
        assertEquals(Heard.NONE, sort("감사합니다.", null) { "NONE" })
        // An answer that is none, and stopping when nothing is being done.
        assertEquals(Heard.NONE, sort("감사합니다.", null) { "I think it is thanks" })
        assertEquals(Heard.NONE, sort("그만", null) { "STOP" })
    }

    /** A phone on which [refused] comes of pressing 최근 통화, and anything else leads to another screen. */
    private fun calls(refused: String): (JSONObject) -> JSONObject {
        val first = view("button|최근 통화|", "button|연락처|", app = "전화")
        val other = view("item|엄마|", app = "연락처", look = 2)
        return { order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("전화")))
            "start", "look" -> first
            else -> if (order.getJSONArray("steps").getJSONObject(0).optInt("id") == 2) JSONObject(other.toString()).put("did", 1)
                else JSONObject(first.toString()).put("did", 0).put("refused", refused)
        } }
    }

    @Test fun answersAreStillCheckedAfterAPressLeftToTheUser() {
        val refused = "left to the user's own hand: 최근 통화"
        val said = Agent(calls(refused), model("tap \"최근 통화\"", "tap \"연락처\"", "say 오후 7시 45분이에요.", "say 최근 통화는 직접 눌러 주세요."),
            Ways(folder.newFile(), "a")).run("마지막 통화가 언제야?")
        assertEquals("최근 통화는 직접 눌러 주세요.", said)
        // Straight after the refusal, naming the button is the answer.
        assertEquals("최근 통화는 직접 눌러 주세요.", Agent(calls(refused), model("tap \"최근 통화\"", "say 최근 통화는 직접 눌러 주세요."),
            Ways(folder.newFile(), "a")).run("마지막 통화가 언제야?"))
    }

    @Test fun stepsThatCannotBeDoneAreNotTriedForEver() {
        for ((reply, refused, end) in listOf(
            Triple("open 카카오", "no app called 카카오", "어떻게 해야 할지 찾지 못해 멈췄어요."),
            Triple("tap \"최근 통화\"", "left to the user's own hand: 최근 통화", "남은 버튼은 직접 눌러 주세요."),
            Triple("tap \"없는 버튼\"", "", "어떻게 해야 할지 찾지 못해 멈췄어요."))) {
            var asked = 0
            assertEquals(end, Agent(calls(refused), { m, _ -> if (m.routing()) "TASK" else reply.also { asked++ } }, Ways(folder.newFile(), "a")).run("해 줘"))
            assertEquals(reply, 4, asked)
        }
    }
}

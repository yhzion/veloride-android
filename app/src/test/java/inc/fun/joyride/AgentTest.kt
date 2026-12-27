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

    /** A phone with a stop watch; [replies] are the model's. */
    private fun agent(ways: Ways, orders: MutableList<String>, vararg replies: String): Agent {
        val left = replies.toMutableList()
        return Agent({ order ->
            orders += order.getString("op")
            when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray(listOf("시계")))
                "start" -> if (order.getBoolean("look")) stopped else JSONObject()
                "path" -> JSONObject(runs.toString()).put("did", order.getJSONArray("steps").length())
                else -> JSONObject(runs.toString()).put("did", order.getJSONArray("steps").length())
            }
        }, { left.removeAt(0) }, ways)
    }

    @Test fun learnedWayRunsAgainWithoutTheModel() {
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
        val replies = mutableListOf("say 안 돼요.")
        val said = Agent({ order ->
            when (order.getString("op")) {
                "apps" -> JSONObject().put("apps", JSONArray())
                "start" -> JSONObject()
                else -> JSONObject(stopped.toString()).put("did", 1).put("refused", "not on this screen")
            }
        }, { replies.removeAt(0) }, ways).run("시작해 줘")
        assertEquals("안 돼요.", said)
        assertNull(ways.exact("시작해 줘")?.takeIf { it.outcome == listOf("x") })
    }

    /** A phone on which the learned way ends as [replay] says. */
    private fun replaying(ways: Ways, replay: JSONObject, vararg replies: String): Agent {
        val left = replies.toMutableList()
        return Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start" -> JSONObject()
            "path" -> replay
            else -> JSONObject(runs.toString()).put("did", 1)
        } }, { left.removeAt(0) }, ways)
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
        } }, { "tap 5,5" }, Ways(folder.newFile(), "a")).run("해 줘")
        assertEquals("눌러 봤지만 화면이 바뀌지 않아 멈췄어요.", said)
    }
}

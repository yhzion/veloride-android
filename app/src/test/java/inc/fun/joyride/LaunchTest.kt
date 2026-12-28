package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaunchTest {
    @get:Rule val folder = TemporaryFolder()
    private val ways by lazy { Ways(folder.newFile(), "test") }
    private val catalog = JSONObject().put("Tori", "example.bird/Main").put("토리나", "example.other/Main").put("Tori Go", "example.go/Main")
    private val opened = mutableListOf<String>()
    private val request = "토리 실행해줘"

    private fun phone(order: JSONObject): JSONObject = when (order.getString("op")) {
        "start" -> {
            assertFalse(order.getBoolean("look"))
            JSONObject()
        }
        "launchers" -> JSONObject().put("launchers", catalog)
        "launch" -> {
            val component = order.getString("component")
            assertEquals(catalog.getString(order.getString("name")), component)
            opened += component
            JSONObject().put("package", component.substringBefore('/'))
        }
        else -> error("An app launch must not act on the screen or replay a way: ${order.getString("op")}")
    }

    private fun replies(vararg answers: String): (JSONArray, Boolean) -> String {
        val rest = answers.iterator()
        return { messages, _ ->
            assertTrue(messages.getJSONObject(messages.length() - 1).get("content") is String)
            rest.next()
        }
    }

    @Test fun correctedLaunchNeverReplaysAnOldTapOrFollowsASimilarIcon() {
        val tap = JSONObject().put("do", "tap").put("label", "토리나")
        ways.learn(request, listOf(tap), emptyList())
        for (q in listOf(request, "토리 앱 좀 열어 줘")) {
            val model = replies("APP 토리", "Tori Go\nTori", "Tori = 토리\nTori Go = 토리 고")
            assertNull(Agent(::phone, model, ways).run(q))
        }
        assertEquals(listOf("example.bird/Main", "example.bird/Main"), opened)
    }

    @Test fun fullSpellingWinsInEitherOrderAndPreservesSignificantCharacters() {
        for ((name, label) in listOf("blue leaf" to "Blue Leaf", "ａｂ" to "AB", "소리" to "소리", "C++" to "C++", "星" to "星")) {
            val labels = listOf(label, label + " Plus", "C", "별빛")
            for (order in listOf(labels, labels.reversed()))
                assertEquals(label, launchLabel(name, order) { error("Exact name needs no inference") })
        }
        assertNull(launchLabel("NOVA", listOf("Nova", "no va")) { error("ambiguous") })
    }

    @Test fun theNameMayBeEasierToReadInTheOtherDirection() {
        catalog.put("루나", "example.moon/Main")
        val model = replies("APP Luna", "루나", "루나 = runa", "Luna = 루나")
        assertNull(Agent(::phone, model, ways).run("Open Luna"))
        assertEquals(listOf("example.moon/Main"), opened)
    }

    @Test fun neverLaunchAnInventedNameAPrefixOrAnAmbiguousReading() {
        catalog.put("Tory", "example.third/Main")
        for (answers in listOf(
            arrayOf("ASK"), arrayOf("APP 토리나"), arrayOf("APP 토리\nopen Tori"), arrayOf("APP 토리", "Unknown"),
            arrayOf("APP 토리", "Tori Go", "Tori Go = 토리 고", "토리 = Tori"), arrayOf("APP 토리", "Tori\nTory", "Tori = 토리\nTory = 토리"),
            arrayOf("APP 토리", "Tori\nTory", "Tori = 토리"), arrayOf("APP 토리", "Tori", "Tory = 토리"),
            arrayOf("APP 토리", "Tori\nTory", "Tori = 토리\nTori = 토리 고"))) {
            assertNotNull(Agent(::phone, replies(*answers), ways).run(request))
        }
        catalog.put("Tori", "")
        assertNotNull(Agent(::phone, replies("APP Tori"), ways).run("Open Tori"))
        assertTrue(opened.isEmpty())
    }

    @Test fun aChangedRequestIsNotLaunched() {
        val wish = Asked(request)
        val model = replies("APP 토리", "Tori", "Tori = 토리")
        val agent = Agent(::phone, { messages, think -> model(messages, think).also {
            if (it == "Tori = 토리") wish.add("아니 다른 거")
        } }, ways)
        agent.run(request) { wish.words }
        assertTrue(opened.isEmpty())
        assertNotEquals(wish.words, agent.heard)
    }

    @Test fun onlyTheRequestedPackageCountsAsSuccess() {
        for (after in listOf(JSONObject().put("package", "example.other"), JSONObject().put("error", "launcher changed"))) {
            val agent = Agent({ order -> if (order.getString("op") == "launch") after else phone(order) }, replies("APP Tori"), ways)
            assertNotNull(agent.run("Launch Tori"))
        }
    }

    @Test fun openingAnAppAsPartOfATaskStillDoesTheTask() {
        var done = false
        fun view(app: String) = JSONObject().put("app", app).put("package", "example.$app").put("look", 1).put("image", "x")
            .put("elements", JSONArray()).put("texts", JSONArray()).put("did", 1)
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("지도")))
            "start" -> view("홈")
            "act" -> {
                val action = order.getJSONArray("steps").getJSONObject(0)
                if (action.optString("do") == "tap") done = action.getInt("x") == 200
                view("지도")
            }
            else -> error("Unexpected launch-only route")
        } }, { m, _ ->
            val prompt = m.getJSONObject(m.length() - 1).get("content")
            when {
                prompt is String && prompt.startsWith("Request:") -> "MORE"
                prompt is String -> "TASK"
                "App in front: 홈" in prompt.toString() -> "open 지도"
                done -> "done"
                else -> "tap 200,300"
            }
        }, ways)
        assertNull(agent.run("지도 열어서 집으로 안내해 줘"))
        assertTrue(done)
    }
}

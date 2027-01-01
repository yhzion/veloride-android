package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LaunchTest {
    private val catalog = JSONObject().put("Tori", "example.bird/Main").put("토리나", "example.other/Main").put("Tori Go", "example.go/Main")
    private val opened = mutableListOf<String>()

    // Requests paired with the route the model should return. Also used as offline prompt cases.
    private val launchOnly = listOf(
        "토리 실행해줘" to "APP 토리",
        "토리 앱 좀 열어 줘" to "APP 토리",
    )
    private val missingName = "앱 좀 열어 줘" to "ASK"
    private val withAction = "지도 열어서 집으로 안내해 줘" to "TASK"
    private val request = launchOnly.first().first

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
        else -> error("An app launch must not act on the screen: ${order.getString("op")}")
    }

    private fun replies(vararg answers: String): (JSONArray, Boolean) -> String {
        val rest = answers.iterator()
        return { messages, _ ->
            assertTrue(messages.getJSONObject(messages.length() - 1).get("content") is String)
            rest.next()
        }
    }

    @Test fun appLaunchNeverFollowsASimilarIcon() {
        for ((q, route) in launchOnly) {
            val model = replies(route, "Tori Go\nTori", "Tori = 토리\nTori Go = 토리 고")
            assertNull(Agent(::phone, model).run(q))
        }
        assertEquals(listOf("example.bird/Main", "example.bird/Main"), opened)
    }

    @Test fun aCorrectionToLaunchOnlyPreservesTheTaskDespiteEarlierActions() {
        val history = listOf("알림 찾아 줘" to listOf("open 설정 -> done"))
        assertNull(Agent(::phone, replies("APP Tori"), before = history).run("Open Tori"))
        assertEquals(listOf("example.bird/Main"), opened)
    }

    @Test fun aWindowThatCannotBeReadAfterTheLaunchIsLeftToHim() {
        val agent = Agent({ order ->
            if (order.getString("op") != "launch") phone(order)
            else JSONObject().put("error", "left to the user's own hand: a window kept from this assistant is in front")
        }, replies("APP Tori"), phrase = { it.told.name })
        assertEquals("UNREADABLE_WINDOW", agent.run("Open Tori"))
    }

    @Test fun aMissingNameNeedsNeitherTheScreenNorTheCatalog() {
        val agent = Agent({ order ->
            assertEquals("start", order.getString("op"))
            phone(order)
        }, replies(missingName.second))
        assertNotNull(agent.run(missingName.first))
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
        assertNull(Agent(::phone, model).run("Open Luna"))
        assertEquals(listOf("example.moon/Main"), opened)
    }

    @Test fun theObjectParticleAndAppNounDoNotHideASingleLetterLauncher() {
        catalog.put("X", "example.letter/Main")
        for (request in listOf("X를 열어 줘", "X앱 켜 줘", "X앱을 실행해 줘")) {
            opened.clear()
            assertNull(Agent(::phone, replies("APP X")).run(request))
            assertEquals(listOf("example.letter/Main"), opened)
        }
    }

    @Test fun switchingKeepsTheFullInstalledNameAndNeverChoosesBetweenTwoReadings() {
        catalog.put("솔로", "example.word/Main")
        for (answer in listOf("APP 솔로", "APP 솔")) {
            opened.clear()
            assertNull(Agent(::phone, replies(answer)).run("솔로 전환해 줘"))
            assertEquals(listOf("example.word/Main"), opened)
        }
        catalog.put("솔", "example.short/Main")
        opened.clear()
        for (answer in listOf("APP 솔로", "APP 솔"))
            assertNotNull(Agent(::phone, replies(answer)).run("솔로 전환해 줘"))
        assertTrue(opened.isEmpty())
    }

    @Test fun bothPossibleNamesAreReadBackBeforeSwitchingAcrossScripts() {
        fun choose(vararg responses: String): String? {
            val answers = responses.iterator()
            return requestedLabel("루미로 전환해 줘", "루미로", listOf("Lumi", "Lumiro")) { answers.next() }
        }
        assertEquals("Lumiro", choose("?", "Lumiro", "Lumiro = 루미로"))
        assertEquals("Lumi", choose("Lumi", "?", "Lumi = 루미"))
        assertNull(choose("Lumi", "Lumiro", "Lumi = 루미\nLumiro = 루미로"))
        assertNull(choose("Lumi", "Lumiro", "Lumiro = 루미로"))
        assertNull(choose("Lumi", "Not installed"))
    }

    @Test fun aSwitchRequestDoesNotMakeTheDirectionPartOfTheName() {
        catalog.put("X", "example.letter/Main")
        for (answer in listOf("APP X", "APP X로")) {
            opened.clear()
            assertNull(Agent(::phone, replies(answer)).run("X로 전환해 줘"))
            assertEquals(listOf("example.letter/Main"), opened)
        }
        catalog.put("솔로", "example.word/Main").put("솔", "example.short/Main")
        for (answer in listOf("APP 솔로", "APP 솔로로")) {
            opened.clear()
            assertNull(Agent(::phone, replies(answer)).run("솔로로 전환해 줘"))
            assertEquals(listOf("example.word/Main"), opened)
        }
    }

    @Test fun aSingleLetterCannotBeSubstitutedForAMixedScriptWord() {
        catalog.put("R", "example.letter/Main").put("R로", "example.word/Main")
        assertNotNull(Agent(::phone, replies("APP R")).run("R로 실행해줘."))
        assertTrue(opened.isEmpty())
        catalog.put("솔", "example.short/Main")
        assertNotNull(Agent(::phone, replies("APP 솔")).run("솔로 실행해줘."))
        assertTrue(opened.isEmpty())
        assertNull(Agent(::phone, replies("APP R로")).run("R로 실행해줘."))
        assertEquals(listOf("example.word/Main"), opened)
    }

    @Test fun neverLaunchAnInventedNameAPrefixOrAnAmbiguousReading() {
        catalog.put("Tory", "example.third/Main")
        for (answers in listOf(
            arrayOf("ASK"), arrayOf("APP 토리나"), arrayOf("APP 토리\nopen Tori"), arrayOf("APP 토리", "Unknown"),
            arrayOf("APP 토리", "Tori Go", "Tori Go = 토리 고", "토리 = Tori"), arrayOf("APP 토리", "Tori\nTory", "Tori = 토리\nTory = 토리"),
            arrayOf("APP 토리", "Tori\nTory", "Tori = 토리"), arrayOf("APP 토리", "Tori", "Tory = 토리"),
            arrayOf("APP 토리", "Tori\nTory", "Tori = 토리\nTori = 토리 고"))) {
            assertNotNull(Agent(::phone, replies(*answers)).run(request))
        }
        catalog.put("Tori", "")
        assertNotNull(Agent(::phone, replies("APP Tori")).run("Open Tori"))
        assertTrue(opened.isEmpty())
    }

    @Test fun aChangedRequestIsNotLaunched() {
        val wish = Asked(request)
        val model = replies("APP 토리", "Tori", "Tori = 토리")
        val agent = Agent(::phone, { messages, think -> model(messages, think).also {
            if (it == "Tori = 토리") wish.change("아니 다른 거")
        } })
        agent.run(wish)
        assertTrue(opened.isEmpty())
        assertNotEquals(wish.words, agent.heard)
    }

    @Test fun onlyTheRequestedPackageCountsAsSuccess() {
        for (after in listOf(JSONObject().put("package", "example.other"), JSONObject().put("error", "launcher changed"))) {
            val agent = Agent({ order -> if (order.getString("op") == "launch") after else phone(order) }, replies("APP Tori"))
            assertNotNull(agent.run("Launch Tori"))
        }
    }

    @Test fun aTaskCannotFinishJustBecauseTheAppOpened() {
        val home = JSONObject().put("app", "Home").put("package", "example.home").put("look", 1)
            .put("image", "x").put("elements", JSONArray()).put("texts", JSONArray())
        val player = JSONObject(home.toString()).put("app", "Tori").put("package", "example.player").put("look", 2)
            .put("did", 1).put("texts", JSONArray(listOf("Playback paused")))
        var opened = false
        var verifications = 0
        val request = "Open Tori and start playing"
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("Tori")))
            "start" -> home
            "act" -> {
                assertFalse(opened)
                assertEquals("Tori", order.list("steps").single().getString("name"))
                opened = true
                player
            }
            else -> error("Unexpected phone action")
        } }, { m, _ ->
            val content = m.getJSONObject(m.length() - 1).get("content")
            when {
                m.getJSONObject(0).optString("content").startsWith("Independently check") -> {
                    assertTrue("Playback paused" in content.toString())
                    assertTrue(request in content.toString())
                    verifications++
                    "MORE"
                }
                content is String && content.startsWith("Foreground app:") -> error("An app transition must not bypass outcome verification")
                content is String -> "TASK"
                else -> if (opened) "done" else "open Tori"
            }
        })
        assertEquals("요청하신 결과를 확인하지 못했어요.", agent.run(request))
        assertEquals(1, verifications)
    }

    @Test fun openingAnAppAsPartOfATaskStillDoesTheTask() {
        var atStart = false
        var done = false
        fun view(app: String) = JSONObject().put("app", app).put("package", "example.$app").put("look", 1).put("image", "x")
            .put("elements", JSONArray()).put("texts", JSONArray()).put("did", 1)
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray(listOf("지도")))
            "start" -> {
                assertTrue(order.getBoolean("look"))
                view("홈")
            }
            "act" -> {
                val action = order.list("steps").single()
                if (!atStart) {
                    assertEquals("open", action.getString("do"))
                    assertEquals("지도", action.getString("name"))
                    atStart = true
                } else {
                    assertEquals("tap", action.getString("do"))
                    assertEquals(200, action.getInt("x"))
                    done = true
                }
                view("지도")
            }
            else -> error("Unexpected launch-only route")
        } }, { m, _ ->
            val prompt = m.getJSONObject(m.length() - 1).get("content")
            when {
                m.getJSONObject(0).optString("content").startsWith("Independently check") -> if (done) "VERIFIED" else "MORE"
                prompt is String -> withAction.second
                "App in front: 홈" in prompt.toString() -> "open 지도"
                done -> "done"
                else -> "tap 200,300"
            }
        })
        assertNull(agent.run(withAction.first))
        assertTrue(done)
    }
}

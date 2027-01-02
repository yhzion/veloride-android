package inc.`fun`.joyride.skydive

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** When a request reached its stages, with a clock that only the made-up model and phone move on. */
class PaceTest {
    private var now = 0L
    private val lines = mutableListOf<String>()

    private fun pace(since: Long = 0) = Pace("speech", since, { now * 1_000_000 }) { lines += it }

    /** One switch, and an app to open. Every look takes 10 ms; an input goes out 5 ms after its order and is looked at for 100 ms. */
    private inner class Phone {
        private var on = false
        private var looks = 0
        private var app = "시작"

        private fun screen() = JSONObject().put("look", ++looks).put("app", app).put("package", "app.$app").put("image", "x")
            .put("repainted", false).put("texts", JSONArray()).put("elements", JSONArray().put(JSONObject().put("role", "switch")
                .put("label", "알파").put("head", "알파").put("state", if (on) "on" else "off").put("x", 500).put("y", 200)))

        private fun sent(answer: JSONObject) = answer.also { now += 105 }.put("ms", JSONObject().put("since_input", 100))

        fun hands(order: JSONObject): JSONObject = when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray().put("설정"))
            "launchers" -> JSONObject().put("launchers", JSONObject().put("설정", "app.settings/Main"))
            "launch" -> sent(JSONObject().put("package", "app.settings"))
            "start" -> if (order.getBoolean("look")) screen().also { now += 10 } else JSONObject()
            "act" -> {
                val step = order.getJSONArray("steps").getJSONObject(0)
                if (step.getString("do") == "open") app = "설정" else on = true
                sent(screen().put("did", 1))
            }
            else -> screen().also { now += 10 }
        }
    }

    /** The route takes 200 ms, a step 1,000 ms, everything else 300 ms. */
    private fun model(route: String, vararg steps: String): (JSONArray, Boolean) -> String {
        val rest = steps.iterator()
        return { messages, _ ->
            val rules = messages.getJSONObject(0).optString("content")
            val screen = messages.getJSONObject(messages.length() - 1).get("content") is JSONArray
            when {
                rules.startsWith("Decide what") -> route.also { now += 200 }
                rules.startsWith("Independently check") -> "VERIFIED".also { now += 300 }
                screen -> rest.next().also { now += 1000 }
                else -> "NONE".also { now += 300 }
            }
        }
    }

    private fun carryOut(wish: Asked, model: (JSONArray, Boolean) -> String) {
        assertNull(Agent(Phone()::hands, model).run(wish))
        wish.revision.pace!!.over("done")
    }

    private fun at(stage: String) = Regex("$stage (\\d+)").find(lines.last())!!.groupValues[1].toInt()

    @Test fun onlyOpeningAnAppNeedsNeitherGoalNorStep() {
        carryOut(Asked("설정 열어 줘", pace = pace()), model("APP 설정"))
        // The input left 100 ms before the answer that tells of it.
        assertEquals(listOf("pace speech open: routed 200, app 200, acted 205, confirmed 305, done 305 ms"), lines)
    }

    @Test fun aRequestOnTheScreenTellsGoalLookStepAndInputApart() {
        carryOut(Asked("알파 켜 줘", pace = pace()), model("TASK", "tap \"알파\"", "done"))
        assertTrue(lines.single(), lines.single().startsWith("pace speech screen: routed 200, goal "))
        assertEquals(at("goal") + 10, at("looked"))
        assertEquals(at("looked") + 1000, at("planned"))
        assertEquals(at("planned") + 5, at("acted"))
        // The second step and the check of the result come after the first input.
        assertTrue(lines.single(), at("confirmed") >= at("acted") + 1300)
    }

    @Test fun openingAnAppAsTheFirstOfMoreStepsIsAKindOfItsOwn() {
        carryOut(Asked("설정 열어서 알파 켜 줘", pace = pace()), model("TASK", "open 설정", "tap \"알파\"", "done"))
        assertTrue(lines.single(), lines.single().startsWith("pace speech open+screen: routed 200, "))
        assertEquals(at("planned") + 5, at("acted"))
    }

    @Test fun aCorrectionEndsTheOldPaceAndIsCountedFromItsOwnEnd() {
        val wish = Asked("알파 켜 줘", pace = pace())
        val answers = model("TASK", "tap \"알파\"", "tap \"알파\"", "done")
        var corrected = false
        now = 50
        val agent = Agent(Phone()::hands, { messages, think ->
            answers(messages, think).also {
                // He said it while the first step was being decided, and it was understood 700 ms after he had ended.
                if (!corrected && messages.getJSONObject(messages.length() - 1).get("content") is JSONArray) {
                    corrected = true
                    val next = pace(since = 700)
                    next.reached(Stage.JOINED)
                    wish.change("알파 켜라고", "알파 켜 줘", next)
                }
            }
        })
        assertNull(agent.run(wish))
        wish.revision.pace!!.over("done")
        assertEquals(2, lines.size)
        assertTrue(lines[0], Regex("pace speech screen: routed 250, goal \\d+, looked \\d+, changed \\d+ ms").matches(lines[0]))
        assertTrue(lines[1], lines[1].startsWith("pace speech screen: joined 700, routed 900, "))
        assertTrue(lines[1], at("planned") < at("acted") && at("acted") < at("confirmed"))
    }

    @Test fun whatIsStoppedTellsHowFarItCameAndNothingAfterwards() {
        val wish = Asked("알파 켜 줘", pace = pace())
        val answers = model("TASK")
        assertThrows(CancellationException::class.java) {
            Agent(Phone()::hands, { messages, think ->
                if (messages.getJSONObject(messages.length() - 1).get("content") is JSONArray) throw CancellationException("stopped")
                answers(messages, think)
            }).run(wish)
        }
        val pace = wish.revision.pace!!
        pace.over("stopped")
        pace.reached(Stage.PLANNED)
        pace.acted(0, open = true)
        pace.over("done")
        assertTrue(lines.single(), Regex("pace speech screen: routed 200, goal \\d+, looked \\d+, stopped \\d+ ms").matches(lines.single()))
    }

    @Test fun aCorrectionWhileAnInputIsLookedAtDoesNotHideThatInput() {
        val wish = Asked("알파 켜 줘", pace = pace())
        val phone = Phone()
        var corrected = false
        val agent = Agent({ order ->
            phone.hands(order).also {
                if (order.getString("op") == "act" && !corrected) {
                    corrected = true
                    // The input left 100 ms ago, and the order has not returned yet.
                    wish.change("알파 켜라고", "알파 켜 줘", pace())
                    assertTrue(lines.isEmpty())
                    now += 40
                    it.getJSONObject("ms").put("since_input", 140)
                }
            }
        }, model("TASK", "tap \"알파\"", "done"))
        // What he is told does not matter here: whether the press still counts is the model's to say.
        agent.run(wish)
        assertEquals(1, lines.size)
        assertEquals(at("planned") + 5, at("acted"))
        assertEquals(at("acted") + 100, at("changed"))
    }

    @Test fun anInputAfterTheEndIsNotCounted() {
        val pace = pace()
        pace.ordering {
            now = 100
            pace.over("stopped")
            now = 300
            pace.acted(ago = 50, open = true)
        }
        assertEquals("pace speech unrouted: stopped 100 ms", lines.single())
    }

    @Test fun anOrderAfterTheEndWritesNoSecondLine() {
        val pace = pace()
        pace.over("changed")
        pace.ordering { pace.acted(ago = 0, open = true) }
        assertEquals("pace speech unrouted: changed 0 ms", lines.single())
    }

    @Test fun anOrderThatFailsStillLetsTheLineGo() {
        val pace = pace()
        assertThrows(IllegalStateException::class.java) {
            pace.ordering {
                pace.over("stopped")
                error("the phone is gone")
            }
        }
        assertEquals("pace speech unrouted: stopped 0 ms", lines.single())
    }

    @Test fun whatIsDoneOverAfterNoiseKeepsItsFirstTime() {
        val pace = pace()
        now = 100
        pace.routed(RequestRoute.Task)
        now = 400
        pace.routed(RequestRoute.App("설정"))
        pace.reached(Stage.ROUTED)
        pace.over("told")
        assertEquals("pace speech screen: routed 100, told 400 ms", lines.single())
    }

    @Test fun theLineHoldsNoWordOfTheRequestOrTheScreen() {
        carryOut(Asked("설정 열어서 알파 켜 줘", pace = pace()), model("TASK", "open 설정", "tap \"알파\"", "done"))
        assertTrue(lines.single(), Regex("[a-z+]+( [a-z+]+)*: ([a-z]+ \\d+(, )?)+ ms").matches(lines.single()))
    }
}

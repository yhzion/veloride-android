package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScrollTest {
    private val empty = JSONObject().put("elements", JSONArray())

    @Test fun aPointPicksAListAndEndsTheBatch() {
        for (way in listOf("up", "down", "left", "right")) {
            val plain = understand("scroll $way", empty).steps.single().order
            assertEquals(way, plain.getString("way"))
            assertFalse(plain.has("x") || plain.has("y"))
            val at = understand("scroll $way 0, 1000\nback", empty).steps.single().order
            assertEquals("scroll", at.getString("do"))
            assertEquals(way, at.getString("way"))
            assertEquals(0, at.getInt("x"))
            assertEquals(1000, at.getInt("y"))
        }
        for (bad in listOf("-1,50", "1001,1", "2,1001", "1,999999999999999999", "500", "1,2 3,4"))
            assertTrue(bad, understand("scroll down $bad", empty).steps.isEmpty())
    }

    /** Real Agent loop, scripted model. The screen can keep changing outside the selected list, so that
     * neither an identical screen nor the idle limit can stand in for the per-action repetition guard. */
    private fun attempts(command: String, goal: Int? = null, sibling: Boolean = true, evidence: Boolean = true,
        list: (Int) -> String = { "a" }, rows: (Int) -> List<String>): Int {
        var actions = 0
        fun screen(n: Int): JSONObject {
            val selected = rows(n)
            val labels = if (sibling) selected + "Other list $n" else selected
            return JSONObject().put("app", "Test").put("package", "stage").put("image", "frame$n").put("look", n + 1)
                .put("texts", JSONArray()).put("repainted", true).put("elements", JSONArray(labels.mapIndexed { i, label ->
                    JSONObject().put("head", label).put("label", label).put("state", "").put("role", "item")
                        .put("x", if (i < selected.size) 250 else 750).put("y", 200 + 100 * i + 5 * n)
                }))
        }
        val agent = Agent({ order -> when (order.getString("op")) {
            "start" -> screen(0)
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                val step = order.list("steps").single()
                assertEquals(command.substringBefore(' '), step.getString("do"))
                val before = actions++
                screen(actions).put("did", 1).apply {
                    if (evidence && step.getString("do") == "scroll") put("scroll", JSONObject().put("list", list(before))
                        .put("before", JSONArray(rows(before))).put("after", JSONArray(rows(actions))))
                }
            }
            else -> error("unexpected operation")
        } }, { messages, _ ->
            val rules = messages.getJSONObject(0).optString("content")
            when {
                rules.startsWith("Decide what the owner wants") -> "TASK"
                rules.startsWith("Independently check") -> "VERIFIED"
                actions == goal -> "done"
                else -> command
            }
        })
        val answer = agent.run("목록 끝까지 확인해 줘")
        if (goal == null) assertNotNull(answer) else assertNull("$command stopped after $actions: $answer", answer)
        return actions
    }

    private val limits = mapOf("scroll down 250,500" to 4, "scroll down" to 10)

    @Test fun overlappingPagesWithNewRowsPassBothRepetitionLimitsButNotTheRequestBudget() {
        for (command in limits.keys) {
            fun page(n: Int) = (n..n + 4).map { "Row $it" }
            assertEquals(16, attempts(command, goal = 16, sibling = false, rows = ::page))
            assertEquals(40, attempts(command, sibling = false, rows = ::page))
        }
    }

    @Test fun positionsPicturesClocksAndOtherListsDoNotCountAsNewRows() {
        for ((command, limit) in limits) {
            // No coordinates change in the first case: only the picture does. In the second, a row moves too.
            assertEquals(2, attempts(command, sibling = false) { emptyList() })
            assertEquals(2, attempts(command, sibling = false) { listOf("Fixed") })
            assertEquals(limit, attempts(command) { listOf("Fixed") })
            assertEquals(limit, attempts(command, sibling = false) { listOf("Fixed 10:${it.toString().padStart(2, '0')}") })
            assertEquals(limit, attempts(command, evidence = false) { listOf("Other $it") })
        }
        assertEquals(4, attempts("drag 250,800 250,200") { listOf("Row $it") })
        assertEquals(10, attempts("back") { listOf("Row $it") })
    }

    @Test fun onlyTheFirstTripToTheSecondPageIsProgress() {
        for ((command, limit) in limits) {
            // Each page has two unseen words on first arrival. Record both, not just the first one.
            assertEquals(limit + 1, attempts(command) { n -> if (n % 2 == 0) listOf("A", "B") else listOf("C", "D") })
            // One new page between failures must not erase the failures already counted.
            assertEquals(limit + 1, attempts(command) { n -> listOf(if (n < 3) "A" else "B") })
        }
    }

    @Test fun theSameRowsInASecondListAreNewThere() {
        assertEquals(24, attempts("scroll down", goal = 24, list = { if (it < 12) "a" else "b" }) { listOf("Row ${it % 12}") })
    }
}

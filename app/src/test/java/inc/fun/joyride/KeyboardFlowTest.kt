package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KeyboardFlowTest {
    private fun checkDismissal(initial: String, truncated: Boolean = false) {
        var keyboard = initial
        var look = 0
        var backs = 0
        var proposedBack = false
        var proposedFocus = false
        var verifiedHidden = false

        fun view() = flowScreen(flowElement("input", "입력").put("beside", "").put("doubt", ""), keyboard = keyboard)
            .put("windows", JSONArray().put(7))
            .put("image", if (keyboard == "SHOWN") "aW1l" else "Zm9ybQ==")
            .apply { if (truncated) put("truncated", true) }
        fun screen() = view().put("look", ++look)

        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "start", "look" -> screen()
            "act" -> {
                assertEquals(look, order.getInt("look"))
                val batch = order.list("steps")
                val step = batch.single()
                assertEquals("back", step.getString("do"))
                assertEquals(true, step.get("dismissKeyboard"))
                assertEquals("SHOWN", keyboard)
                backs++
                keyboard = "HIDDEN"
                screen().put("did", batch.size).put("repainted", true)
            }
            else -> error("Unexpected operation: $order")
        } }, { messages, _ ->
            val system = messages.getJSONObject(0).getString("content")
            when {
                system.startsWith("Decide what the owner wants") -> "TASK"
                system.startsWith("You operate") -> when {
                    !proposedBack -> {
                        proposedBack = true
                        "back"
                    }
                    backs == 1 && !proposedFocus -> {
                        assertEquals("HIDDEN", keyboard)
                        val focus = "tap \"입력\""
                        val step = understand(focus, view()).steps.single().order
                        assertEquals("tap", step.getString("do"))
                        assertEquals(1, step.getInt("id"))
                        proposedFocus = true
                        focus
                    }
                    else -> "done"
                }
                system.startsWith("Independently check") -> {
                    val text = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
                        .getJSONObject(1).getString("text")
                    val beforeSteps = text.substringBefore("\n\nSteps already done:")
                    assertTrue("Keyboard: $keyboard" in beforeSteps)
                    if (truncated) assertTrue("Element list truncated" in beforeSteps)
                    assertTrue("Request: 키보드 내려 줘" in text)
                    verifiedHidden = keyboard == "HIDDEN"
                    "VERIFIED" // Even an optimistic verifier cannot resolve UNKNOWN.
                }
                else -> error("Unexpected model request: ${system.take(60)}")
            }
        })
        val result = agent.run("키보드 내려 줘")
        assertTrue("The planner must propose Back", proposedBack)
        assertEquals(if (initial == "SHOWN") 1 else 0, backs)
        if (initial == "UNKNOWN") {
            assertFalse(result.isNullOrBlank())
        } else {
            assertNull(result)
            assertEquals("HIDDEN", keyboard)
            assertTrue(verifiedHidden)
        }
        if (initial == "SHOWN") assertTrue("The planner must attempt to refocus the input", proposedFocus)
    }

    @Test fun dismissesOnceAndVetoesRefocus() = checkDismissal("SHOWN")
    @Test fun dismissesOnTruncatedScreen() = checkDismissal("SHOWN", truncated = true)
    @Test fun alreadyHiddenNeverNavigatesBack() = checkDismissal("HIDDEN")
    @Test fun unknownCannotNavigateOrFinishSilently() = checkDismissal("UNKNOWN")
}

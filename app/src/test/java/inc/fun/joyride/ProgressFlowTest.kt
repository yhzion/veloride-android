package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun flowElement(role: String, name: String, state: String = "") = JSONObject()
    .put("role", role).put("head", name).put("label", name).put("state", state)
    .put("doubt", if (Hands.whose(name) == Hands.ASK) name else "")

internal fun flowScreen(vararg elements: JSONObject, keyboard: String = "HIDDEN") = JSONObject()
    .put("app", "도구").put("package", "app.tools").put("window", 7).put("windows", JSONArray(listOf(7)))
    .put("notificationPanel", false).put("keyboard", keyboard).put("scrollable", false)
    .put("incomplete", false).put("truncated", false).put("image", "x").put("texts", JSONArray())
    .put("elements", JSONArray(elements.mapIndexed { i, e -> e.put("x", 500).put("y", 200 + 100 * i) }))

internal fun runFlow(
    wish: Asked, screen: () -> JSONObject, deliver: (JSONObject) -> Unit,
    complete: (String) -> Boolean, plan: () -> String
): String? {
    var look = 0
    var verified = false
    fun read() = screen().put("look", ++look)
    val agent = Agent({ order -> when (order.getString("op")) {
        "apps" -> JSONObject().put("apps", JSONArray())
        "start", "look" -> read()
        "act" -> {
            assertEquals(look, order.getInt("look"))
            deliver(order.list("steps").single())
            read().put("did", 1)
        }
        else -> error("Unexpected operation: $order")
    } }, { messages, _ ->
        val system = messages.getJSONObject(0).getString("content")
        val last = messages.getJSONObject(messages.length() - 1)
        when {
            system.startsWith("Decide what the owner wants") -> "TASK"
            system.startsWith("You operate") -> plan()
            system.startsWith("Independently check") -> {
                val text = last.getJSONArray("content").getJSONObject(1).getString("text")
                verified = complete(text.substringBefore("\n\nSteps already done:"))
                if (verified) "VERIFIED" else "MORE"
            }
            system.startsWith("Compare the role") -> "SAME"
            system.startsWith("A phone assistant is about to press") -> {
                assertEquals("올리기", last.optString("content"))
                "OPENS"
            }
            "\nPressed: " in last.optString("content") -> "MORE"
            else -> error("Unexpected model request: ${system.take(60)}")
        }
    })
    val result = agent.run(wish)
    if (result == null) assertTrue("Silent completion without full verification", verified)
    return result
}

class ProgressFlowTest {
    private fun adjust(request: String, target: Int, expected: List<String>, finish: Boolean = true) {
        var volume = 1
        var brightness = 5
        var panel = false
        fun slider(name: String, value: Int) = flowElement("slider", name, "range 0.0..10.0, value $value.0")
        fun screen() = if (panel) flowScreen(slider("밝기", brightness), flowElement("button", "낮추기"))
            .put("texts", JSONArray().put("음량 $volume"))
        else flowScreen(slider("음량", volume), flowElement("button", "올리기"), flowElement("button", "밝기 설정"))

        val plans = listOf("올리기", "올리기", "밝기 설정", "낮추기").take(if (finish) 4 else 2)
        var proposed = 0
        val delivered = mutableListOf<String>()
        val result = runFlow(Asked(request), ::screen, { step ->
            assertEquals("tap", step.getString("do"))
            val button = screen().list("elements")[step.getInt("id") - 1].getString("head")
            delivered += button
            when (button) {
                "올리기" -> volume++
                "밝기 설정" -> panel = true
                "낮추기" -> brightness--
            }
        }, { "음량 $target" in it && "slider \"밝기\" [range 0.0..10.0, value 4.0]" in it }) {
            if (proposed == 1) assertEquals("First press must have taken effect", 2, volume)
            if (proposed == plans.size) "done" else "tap \"${plans[proposed++]}\""
        }
        assertEquals(plans.size, proposed)
        assertEquals(expected, delivered)
        if (finish) assertNull(result) else assertNotNull(result)
    }

    @Test fun extraVolumePressIsVetoedAndBrightnessStillChanges() {
        adjust("음량 조금 올리고 밝기도 낮춰 줘", 2, listOf("올리기", "밝기 설정", "낮추기"))
    }

    @Test fun onlyChangingVolumeCannotFinishBothTasks() {
        adjust("음량 조금 올리고 밝기도 낮춰 줘", 2, listOf("올리기"), finish = false)
    }

    @Test fun bothRequestedVolumePressesReachTheSlider() {
        adjust("음량 두 칸 올리고 밝기도 조금 낮춰 줘", 3, listOf("올리기", "올리기", "밝기 설정", "낮추기"))
    }

    @Test fun threeRequestedPressesMayRevisitTheInitialState() {
        var presses = 0
        val result = runFlow(Asked("전환 버튼을 세 번 눌러 줘"), {
            flowScreen(flowElement("button", "전환", if (presses % 2 == 0) "off" else "on"))
        }, { step ->
            assertEquals("tap", step.getString("do"))
            assertEquals(1, step.getInt("id"))
            presses++
        }, { presses == 3 && "[on]" in it }) { if (presses < 3) "tap \"전환\"" else "done" }
        assertEquals(3, presses)
        assertNull(result)
    }

    @Test fun deliberateRefocusAfterDismissalMayReturnToTheSameInput() {
        var shown = false
        val delivered = mutableListOf<String>()
        val plans = listOf("tap \"검색\"", "back", "tap \"검색\"").iterator()
        val result = runFlow(Asked("검색창 눌러서 키보드 내리고 다시 검색창 눌러 줘"), {
            flowScreen(flowElement("input", "검색", if (shown) "focused" else ""),
                keyboard = if (shown) "SHOWN" else "HIDDEN")
        }, { step ->
            val action = step.getString("do")
            delivered += action
            if (action == "back") assertTrue(step.getBoolean("dismissKeyboard"))
            else assertEquals(1, step.getInt("id"))
            shown = action == "tap"
        }, { delivered.size == 3 && "focused" in it }) { if (plans.hasNext()) plans.next() else "done" }
        assertEquals(listOf("tap", "back", "tap"), delivered)
        assertNull(result)
    }
}

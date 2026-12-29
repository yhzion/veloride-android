package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Shared requests and expected next commands, not model scores. The screen is the one below. */
internal data class ActionCase(val request: String, val command: String, val expected: Map<String, Any>)

internal val actionCases = listOf(
    ActionCase("메모 끝에 우유도 사기라고 붙여 줘", "append \"메모\" \"우유도 사기\"", mapOf("do" to "append", "id" to 1, "text" to "우유도 사기")),
    ActionCase("마지막에 쓴 내일만 지워 줘", "delete \"내일 회의 내일\" \"내일\"", mapOf("do" to "delete", "id" to 2, "text" to "내일")),
    ActionCase("이 사진 두 번 톡 눌러 줘", "double \"사진\"", mapOf("do" to "double", "id" to 3)),
    ActionCase("세 번째 항목을 길게 눌러 맨 위로 옮겨 줘", "hold-drag \"C\" \"A\"", mapOf("do" to "hold-drag", "id" to 6, "id2" to 4)),
    ActionCase("밝기를 60퍼센트로 맞춰 줘", "slider \"밝기\" 60%", mapOf("do" to "slider", "id" to 7, "percent" to 60.0)),
    ActionCase("알람 분을 29분에서 30분으로 돌려 줘", "wheel \"분\" forward", mapOf("do" to "wheel", "id" to 9, "way" to "forward")),
    ActionCase("다운로드 완료가 뜰 때까지 기다려 줘", "wait appear \"다운로드 완료\"", mapOf("do" to "wait", "condition" to "appear", "text" to "다운로드 완료")),
    ActionCase("불러오는 중이 사라질 때까지 기다려 줘", "wait gone \"불러오는 중\"", mapOf("do" to "wait", "condition" to "gone", "text" to "불러오는 중")),
)

class ActionTest {
    private val screen = JSONObject().put("app", "연습").put("package", "practice").put("image", "").put("look", 1)
        .put("texts", JSONArray().put("불러오는 중")).put("elements", JSONArray(listOf(
            "input|메모|", "input|내일 회의 내일|", "button|사진|", "item|A|", "item|B|", "item|C|",
            "slider|밝기|range 10.0..110.0, value 25.0", "wheel|시|value 8", "wheel|분|value 29", "button|사진|", "button||",
        ).map { it.split('|') }.map { (role, name, state) ->
            JSONObject().put("role", role).put("head", name).put("label", name).put("state", state).put("x", 20).put("y", 30)
        }))

    @Test fun oneActionUsesTheNamesOnThisLookAndNothingFromTheNextLine() {
        for ((request, command, expected) in actionCases) {
            val step = understand("$command\nenter", screen).steps.single()
            assertEquals(request, expected, step.order.keys().asSequence().associateWith { step.order.get(it) })
            assertEquals(request, "tap \"A\"", understand("tap \"A\"\n$command", screen).steps.single().words)
        }
        assertEquals(10, understand("double \"사진\"#2", screen).steps.single().order.getInt("id"))
        assertEquals("backward", understand("wheel \"분\" backward", screen).steps.single().order.getString("way"))
        assertEquals(12.5, understand("slider \"밝기\" 12.5%", screen).steps.single().order.getDouble("percent"), 0.0)
    }

    @Test fun invalidTargetsAndMalformedCommandsNeverBecomeTapsOrAnUnconditionalWait() {
        for (command in listOf("append \"메모\" \"\"", "delete \"메모\"", "delete \"메모\" 2", "append \"메모\" \"a\" \"b\"", "delete \"메모\" \"\\q\"",
            "append \"메모\" \"\\uD800\"", "append \"A\" \"새 글\"", "slider \"사진\" 60%", "wheel \"밝기\" forward",
            "double 500,500", "double \"\"", "double \"사진\" \"A\"", "double \"사진\"#3", "hold-drag 50,50 20,10", "hold-drag \"C\" \"D\"",
            "slider \"밝기\" -1%", "slider \"밝기\" 100.1%", "slider \"밝기\" 60", "wheel \"분\" down", "wait gone \" \"", "wait appear \"\"", "wait gone", "wait 10")) {
            val parsed = understand("$command\ntap \"A\"", screen)
            assertNotNull(command, parsed.wrong)
            assertTrue(command, parsed.steps.isEmpty())
        }
        assertEquals("wait", understand("wait", screen).steps.single().order.getString("do"))
    }

    @Test fun onlyTheExactEndOfTheUnchangedTextCanBeEdited() {
        val before = "첫 줄  \r\n  둘째  \t"
        for (text in listOf(" ", "\t\r\n", "  삼만 원 \"메모\"  ", "\\n\\u1234", "\nenter\ntap \"전송\"", "내일")) {
            for (action in listOf("append", "delete")) {
                val order = understand("$action \"메모\" ${JSONObject.quote(text)}", screen).steps.single().order
                assertEquals(text, order.getString("text"))
                val input = if (action == "append") before else before + text
                assertEquals(if (action == "append") before + text else before, Hands.edited(action, input, input, order.getString("text")))
                assertNull(Hands.edited(action, input, input.replace("  ", " "), text))
                assertNull(Hands.edited(action, input, input, ""))
            }
        }
        val note = "내일 회의 내일"
        assertEquals("내일 회의 ", Hands.edited("delete", note, note, "내일"))
        assertNull(Hands.edited("delete", note, note, "회의"))
        assertNull(Hands.edited("delete", note, note, "내일 "))
        assertNull(Hands.edited("delete", note, "내일 회의 오늘", "내일"))
        assertNull(Hands.edited("delete", note, note, "내일"))
    }

    @Test fun progressUsesTheActualRangeAndRejectsNonValues() {
        assertEquals(70f, Hands.progress(10f, 110f, 60.0, true), 0f)
        assertEquals(10f, Hands.progress(10f, 110f, 0.0, true), 0f)
        assertEquals(110f, Hands.progress(10f, 110f, 100.0, true), 0f)
        assertEquals(-1.5f, Hands.progress(-3f, 3f, 25.0, false), 0f)
        assertEquals(2f, Hands.progress(0f, 3f, 50.0, true), 0f)
        for (p in listOf(-1.0, 100.01, Double.NaN, Double.POSITIVE_INFINITY)) assertTrue(Hands.progress(0f, 5f, p, true).isNaN())
        for (max in listOf(3f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) assertTrue(Hands.progress(3f, max, 50.0, false).isNaN())
    }

    @Test fun aFilterOrBareConfirmationThatAllowsAnOrdinaryTapDoesNotClearAPreciseAction() {
        for (name in listOf("확인", "포장주문", "Confirm", "Con\u00adfirm", "확\u2060인", "확 · 인", "확\u200b인", "Co · nfirm", "In · stall", "Slide to confirm", "밀어서 확정", "승인", "제출", "Payment", "OK")) {
            if (name == "포장주문") assertEquals(name, Hands.JOY, Hands.whose(name))
            assertTrue(name, Hands.protectedAction(name))
        }
        for (name in listOf("전송", "결제", "주문하기", "Send", "Pay", "Place order", "12,000원", "쿠폰 1,000원", "삭제", "공유", "동의"))
            assertTrue(name, Hands.protectedAction(name))
        for (name in listOf("사진", "분", "첫 줄 두 번째", "밝기", "내일 회의 내일", "C")) assertFalse(name, Hands.protectedAction(name))
    }

    @Test fun theLastObservationMustMeetTheConditionBeforeTheDeadlineAndBeforeCancellation() {
        for ((condition, initially) in listOf("appear" to false, "gone" to true)) {
            for (t in listOf(0L, 500L, 1000L, 4999L)) assertEquals(Hands.Waiting.MORE, Hands.waiting(condition, initially, initially, t, false))
            assertEquals(Hands.Waiting.MET, Hands.waiting(condition, initially, !initially, 1000, false))
            assertEquals(Hands.Waiting.STOPPED, Hands.waiting(condition, initially, !initially, 1000, true))
            for (present in listOf(false, true)) assertEquals(Hands.Waiting.EXPIRED, Hands.waiting(condition, initially, present, 5000, false))
        }
        assertEquals(Hands.Waiting.INVALID, Hands.waiting("gone", false, false, 0, false))
        assertEquals(Hands.Waiting.INVALID, Hands.waiting("unknown", false, true, 0, false))
    }

    @Test fun aCopiedNameCannotSubstituteAnotherRowsContextOrAnotherValue() {
        val view = JSONObject(screen.toString())
        view.getJSONArray("elements").getJSONObject(2).put("beside", "첫째 15")
        view.getJSONArray("elements").getJSONObject(9).put("beside", "둘째 30")
        assertEquals(10, understand("double \"사진\"#2 (next to 둘째 30)", view).steps.single().order.getInt("id"))
        for (wrong in listOf("첫째 15", "둘째 31", "둘째"))
            assertNotNull(wrong, understand("double \"사진\"#2 (next to $wrong)", view).wrong)
    }

    @Test fun aCorrectionDuringReadbackCannotRepeatAnUnconfirmedEdit() {
        val wish = Asked(actionCases.first().request)
        var edits = 0
        var history = ""
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                assertEquals(1, ++edits)
                wish.change("아니 그 뒤에 한 줄 더", "메모 끝에 우유도 사기라고 붙이고 한 줄 더 써 줘")
                JSONObject().put("did", 1).put("unseen", "no picture")
            }
            else -> screen
        } }, { m, _ -> when {
            m.getJSONObject(0).optString("content").startsWith("Decide what the owner wants") -> "TASK"
            m.getJSONObject(m.length() - 1).optString("content").startsWith("Old request:") -> { history = m.toString(); "NONE" }
            else -> actionCases.first().command
        } })
        assertNotNull(agent.run(wish))
        assertEquals(1, edits)
        assertTrue("delivered, unconfirmed" in history)
        assertTrue("우유도 사기" in agent.done().single().second.single())
    }

    @Test fun anUnverifiedChangeCannotJustifyAnotherEditOrCompletion() {
        val actions = mutableListOf<String>()
        val changedElsewhere = JSONObject(screen.toString()).put("did", 1).put("look", 2).put("repainted", true)
        val result = Agent({ request -> when (request.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                actions += request.list("steps").single().getString("do")
                changedElsewhere
            }
            else -> screen
        } }, { messages, _ -> when {
            "TASK" in messages.getJSONObject(0).getString("content") -> "TASK"
            actions.isEmpty() -> actionCases.first().command
            else -> error("A missing read-back must stop the request before another proposal")
        } }).run(actionCases.first().request)
        assertEquals(listOf("append"), actions)
        assertNotNull(result)
    }

    @Test fun aProposalThatTracksTheNewFieldNameCannotAppendTwice() {
        val before = "메모 끝에 삼만 원이라고 붙여 줘"
        val after = JSONObject(screen.toString()).put("look", 2).put("did", 1).put("checked", "done, append read back on the intended control")
        after.getJSONArray("elements").getJSONObject(0).put("head", "메모삼만 원").put("label", "메모삼만 원")
        val additions = mutableListOf<String>()
        val result = Agent({ request -> when (request.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                additions += request.list("steps").single().getString("text")
                after
            }
            else -> screen
        } }, { messages, _ ->
            if (messages.getJSONObject(0).getString("content").contains("TASK")) "TASK" else {
                val turn = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
                val words = turn.getJSONObject(turn.length() - 1).getString("text")
                assertTrue(before in words)
                val name = if ("input \"메모삼만 원\"" in words) "메모삼만 원" else "메모"
                "append \"$name\" \"삼만 원\""
            }
        }).run(before)
        assertEquals(listOf("삼만 원"), additions)
        assertNotNull(result)
    }

    @Test fun aTimeoutDoesNotRestartTheWaitOrRunThePendingAction() {
        val orders = mutableListOf<String>()
        val result = Agent({ request -> when (request.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                orders += request.list("steps").map { it.getString("do") }
                JSONObject().put("error", "condition timed out")
            }
            else -> screen
        } }, { messages, _ -> if (messages.getJSONObject(0).getString("content").contains("TASK")) "TASK" else "wait appear \"다운로드 완료\"\ntap \"A\"" })
            .run("다운로드 완료가 뜰 때까지 기다려 줘")
        assertNotNull(result)
        assertEquals(listOf("wait"), orders)
    }

    @Test fun aStandInFromTheListOfCommandsIsNeitherAStepNorAnAnswer() {
        fun refused(reply: String, view: JSONObject = screen) {
            val read = understand(reply, view)
            assertTrue(reply, read.steps.isEmpty() && !read.done && read.say == null)
            assertTrue(reply, "stand-in" in read.wrong.orEmpty())
        }
        for (reply in listOf("tap X,Y \"WHAT\"", "hold X,Y \"WHAT\"", "tap 130,970 \"WHAT\"", "drag X,Y X,Y", "zoom in|out X,Y",
            "scroll down|up|left|right [X,Y]", "open APP", "say TEXT", "say \"TEXT\"", "tap \"NAME\"", "type \"NAME\" TEXT", "type \"메모\" TEXT",
            "append \"메모\" \"TEXT\"", "wait appear \"TEXT\"", "hold-drag \"FROM\" \"TO\"")) refused(reply)
        // One word of a line that is really there does not make the others real.
        fun renamed(from: Int, name: String) = JSONObject(screen.toString()).apply {
            getJSONArray("elements").getJSONObject(from).put("head", name).put("label", name)
        }
        refused("type \"NAME\" TEXT", renamed(0, "NAME"))
        refused("append \"NAME\" \"TEXT\"", renamed(0, "NAME"))
        refused("hold-drag \"FROM\" \"TO\"", renamed(3, "TO"))
        refused("hold-drag \"FROM\" \"TO\"", renamed(3, "FROM"))
        assertEquals(listOf("tap \"A\""), understand("tap \"A\"\ntype \"메모\" TEXT", screen).steps.map { it.words })
    }

    @Test fun aRealNameOrTextMayBeTheSameWordAsAStandIn() {
        val named = JSONObject(screen.toString())
        named.getJSONArray("elements").getJSONObject(2).put("head", "TEXT").put("label", "TEXT")
        assertEquals(3, understand("tap \"TEXT\"", named).steps.single().order.getInt("id"))
        assertEquals("TEXT", understand("say TEXT", named).say)
        val asked = Asked("메모에 TEXT라고 써 줘").revision
        assertEquals("TEXT", understand("type \"메모\" TEXT", screen, asked).steps.single().order.getString("text"))
        // He said the word before he changed the request: the current wording no longer has it.
        val changed = Asked("메모에 적어 줘", originals = listOf("TEXT라고 써 줘", "아니, 메모에 적어 줘")).revision
        assertEquals("TEXT", understand("type \"메모\" TEXT", screen, changed).steps.single().order.getString("text"))
        assertEquals("APP", understand("open APP", screen, apps = { listOf("APP") }).steps.single().order.getString("name"))
        assertEquals(3, understand("tap \"A\" \"B\" \"C\"", screen).steps.size)
    }

    @Test fun aStandInGoesStraightBackToTheModelWhichIsToldWhy() {
        val turns = mutableListOf<String>()
        val pressed = mutableListOf<Int>()
        Agent({ request -> when (request.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> {
                pressed += request.list("steps").single().getInt("id")
                JSONObject().put("error", "the test ends here")
            }
            else -> screen
        } }, { messages, _ ->
            val system = messages.getJSONObject(0).getString("content")
            if ("TASK" in system) "TASK" else {
                assertTrue("Only the step model may be asked: ${system.take(60)}", system.startsWith("You operate"))
                val turn = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
                turns += turn.getJSONObject(turn.length() - 1).getString("text")
                if (turns.size == 1) "tap X,Y \"WHAT\"" else "tap \"A\""
            }
        }).run("A 눌러 줘")
        assertEquals(4, pressed.first())
        assertTrue("stand-in" in turns[1])
    }
}

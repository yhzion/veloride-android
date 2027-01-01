package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** A synthetic private record editor. The task engine, step parser and evidence checks are real. */
class TaskRecordsTest {
    private val rows = mutableListOf<String>()
    private var hidden = false
    private var modifications = 0
    private var serial = 0
    private val delivered = mutableListOf<String>()

    private fun form(): JSONObject {
        val view = if (rows.isEmpty()) flowScreen(
            flowElement("button", "비공개", if (hidden) "on" else "off"), flowElement("button", "저장")
        ) else flowScreen(flowElement("button", "세 시로 변경")).put("texts", JSONArray(rows))
        return view.put("look", ++serial)
    }

    private fun apply(wish: String, expected: String, vararg proposals: String): TextResult {
        val owner = object : TextRun {
            override fun ready() = Unit
            override fun progressed(count: Int) = Unit
            override fun finished(result: TextResult) = Unit
            override fun closed() = Unit
        }
        val work = TextWork(owner).apply { ready() }
        val asked = checkNotNull(work.start(owner, wish))
        val plans = proposals.iterator()
        var visible = form()
        var clock = 0L
        val engine = TextEngine(work, "example.owner", { true }, { true }, front = { visible.getString("package") }, launcher = null, moved = { 0L }, now = { clock += 500; clock },
            paused = { fail("He has not left") }, send = { order, guard ->
            guard()
            when (order.getString("op")) {
                "launchers" -> JSONObject().put("launchers", JSONObject())
                "start", "look" -> form().also { visible = it }
                "act" -> {
                    assertEquals(serial, order.getInt("look"))
                    val step = order.list("steps").single()
                    assertEquals("tap", step.getString("do"))
                    val name = visible.list("elements")[step.getInt("id") - 1].getString("head")
                    delivered += name
                    when (name) {
                        "비공개" -> hidden = !hidden
                        "저장" -> rows += (if (hidden) "비공개" else "공개") + " 연습 두 시"
                        "세 시로 변경" -> {
                            rows[0] = rows.single().replace("두 시", "세 시")
                            modifications++
                        }
                        else -> fail("Unexpected control")
                    }
                    form().put("did", 1).also { visible = it }
                }
                else -> error("Unrequested action")
            }
        }, ask = { messages, _ ->
            val system = messages.getJSONObject(0).getString("content")
            when {
                system.startsWith("Decide what the owner wants") -> "TASK"
                system.startsWith("You operate") -> if (plans.hasNext()) "tap \"${plans.next()}\"" else "done"
                system.startsWith("Independently check this proposed") -> "SAFE"
                system.startsWith("Independently check the entire") -> {
                    val parts = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
                    val screen = parts.getJSONObject(1).getString("text").substringBefore("\n\nSteps already done:")
                    if (expected in screen && rows.singleOrNull() == expected) "VERIFIED" else "UNKNOWN"
                }
                else -> error("Unexpected model request: ${system.take(50)}")
            }
        }, progress = work::progress)
        return engine.execute(asked, asked.revision)
    }

    @Test fun onePrivateRecordIsFilledInThenEditedInPlaceOnceTheOwnerHasSavedIt() {
        assertSame(TextResult.Press, apply("두 시 연습 일정을 비공개로 등록해 줘", "비공개 연습 두 시", "비공개", "저장"))
        assertTrue(rows.isEmpty())
        rows += "비공개 연습 두 시" // The owner presses Save.
        assertSame(TextResult.Verified, apply("기존 연습 일정을 세 시로 변경하고 비공개를 유지해 줘", "비공개 연습 세 시", "세 시로 변경"))
        assertEquals(listOf("비공개 연습 세 시"), rows)
        assertEquals(1, modifications)
        assertEquals(listOf("비공개", "세 시로 변경"), delivered)
    }

    @Test fun aVisibleRecordWithTheWrongPrivacyDoesNotProveCompletion() {
        rows += "공개 연습 두 시"
        assertSame(TextResult.Uncertain, apply("연습 일정을 비공개로 등록해 줘", "비공개 연습 두 시"))
        assertTrue(delivered.isEmpty())
    }
}

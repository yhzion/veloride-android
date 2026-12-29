package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StepProgressTest {
    private fun element(role: String, name: String, state: String = "",
        doubt: String = if (Hands.whose(name) == Hands.ASK) name else "") = JSONObject()
        .put("role", role).put("head", name).put("label", name).put("state", state)
        .put("beside", "").put("doubt", doubt).put("x", 20).put("y", 40)

    private fun view(look: Int, keyboard: String = "HIDDEN") = JSONObject()
        .put("look", look).put("app", "연습").put("package", "sample").put("window", 4)
        .put("windows", JSONArray(listOf(4))).put("notificationPanel", false).put("truncated", false)
        .put("keyboard", keyboard).put("incomplete", false).put("scrollable", false).put("texts", JSONArray())
        .put("elements", JSONArray().put(element("input", "제목")).put(element("input", "본문")).put(element("button", "목록")))

    private fun panel(look: Int, level: Int, subject: String = "음량", up: String = "크게", down: String = "작게") =
        view(look).put("elements", JSONArray()
            .put(element("button", up)).put(element("button", down))
            .put(element("slider", subject, "range 0.0..10.0, value $level.0")))

    private fun steps(view: JSONObject, proposal: String) = understand(proposal, view).steps.also { check(it.isNotEmpty()) }
    private fun StepProgress.veto(view: JSONObject, proposal: String) = refusal(view, steps(view, proposal))
    private fun StepProgress.observed(before: JSONObject, proposal: String, after: JSONObject) =
        record(before, steps(before, proposal), after.put("did", 1))

    @Test fun keyboardOnlyRequiresCurrentEvidenceAndNeverSuppliesAnAction() {
        val progress = StepProgress("키보드 내려줘")
        val shown = view(1, "SHOWN")
        val hidden = view(2)
        assertTrue(progress.requestsDismissal)
        assertTrue(progress.needsHidden)
        assertFalse(progress.dismissed(shown))
        val proposal = steps(shown, "back")
        assertNull(progress.refusal(shown, proposal))
        assertTrue(proposal.single().order.getBoolean("dismissKeyboard"))
        assertFalse(progress.dismissed(shown))
        assertNotNull(progress.constrainBack(hidden, proposal.single()))
        progress.record(shown, proposal, hidden.put("did", 1))
        assertTrue(progress.dismissed(hidden))
        assertFalse(progress.dismissed(view(3, "SHOWN")))
        assertFalse(progress.dismissed(view(4, "UNKNOWN")))
        assertNotNull(progress.veto(hidden, "back"))
        assertNotNull(progress.veto(hidden, "tap \"제목\""))
        assertNotNull(progress.veto(hidden, "tap \"목록\""))
        assertNotNull(progress.veto(hidden, "tap 20,40 \"제목\""))
        assertNotNull(progress.veto(hidden, "type \"본문\" 내용"))
        assertNull(progress.refusal(hidden, emptyList()))
    }

    @Test fun compoundDismissalAllowsFollowUpBackTypingAndTaps() {
        for (wish in listOf("키보드 닫고 뒤로 가 줘", "키보드 내리고 이전 화면으로 가 줘")) {
            val backAfter = StepProgress(wish)
            val shown = view(1, "SHOWN")
            val hidden = view(2)
            assertNotNull(wish, backAfter.veto(view(1, "UNKNOWN"), "back"))
            val firstBack = steps(shown, "back")
            assertNull(wish, backAfter.refusal(shown, firstBack))
            assertTrue(wish, firstBack.single().order.getBoolean("dismissKeyboard"))
            assertNotNull(wish, backAfter.refusal(hidden, firstBack))
            backAfter.record(shown, firstBack, hidden.put("did", 1))
            val secondBack = steps(hidden, "back")
            assertNull(wish, backAfter.refusal(hidden, secondBack))
            assertFalse(wish, secondBack.single().order.has("dismissKeyboard"))
        }

        val writeThenHide = StepProgress("메모에 우유 쓰고 키보드 내려 줘")
        assertTrue(writeThenHide.requestsDismissal)
        assertTrue(writeThenHide.needsHidden)
        assertNull(writeThenHide.veto(view(1), "type \"본문\" 우유"))
        assertNull(writeThenHide.veto(view(1), "tap \"본문\""))

        val openList = StepProgress("키보드를 숨기고 목록 열어 줘")
        assertTrue(openList.dismissed(view(1)))
        assertNull(openList.veto(view(1), "tap \"목록\""))
        assertNull(openList.veto(view(1), "tap \"목록\" \"본문\""))
        assertNotNull(openList.veto(view(1), "back"))
        assertNotNull(openList.veto(view(1, "UNKNOWN"), "back"))
    }

    @Test fun dismissalBackRefusesUnknownAndHiddenUnlessWishAlsoAsksToGoBack() {
        for (wish in listOf("키보드 내려 줄래?", "키보드 좀 내려 줄래?", "조이야 키보드 내려 줘",
            "Can you hide the keyboard?", "키보드 내리고 메모 제목 읽어 줘", "키보드를 숨기고 목록 열어 줘",
            "키보드 내리고 하나가 남았는지 읽어 줘", "Hide the keyboard and check feedback")) {
            val progress = StepProgress(wish)
            assertTrue(wish, progress.requestsDismissal)
            for (state in listOf(view(1, "UNKNOWN"), view(2))) {
                val back = steps(state, "back").single()
                assertNotNull(wish, progress.constrainBack(state, back))
                assertFalse(wish, back.order.has("dismissKeyboard"))
            }
            val shown = view(3, "SHOWN")
            val back = steps(shown, "back").single()
            assertNull(wish, progress.constrainBack(shown, back))
            assertTrue(wish, back.order.getBoolean("dismissKeyboard"))
        }
        for (wish in listOf("키보드 내리고 뒤 화면으로 가 줘", "키보드 닫고 목록으로 돌아가 줘",
            "키보드 내리고 여기서 나가 줘", "키보드 내리고 빠져나가 줘", "키보드 내리고 빠져나와 줘",
            "Hide the keyboard and go back", "Dismiss the keyboard, previous screen", "Close the keyboard and return")) {
            val progress = StepProgress(wish)
            assertTrue(wish, progress.requestsDismissal)
            assertNotNull(wish, progress.veto(view(1, "UNKNOWN"), "back"))
            val hiddenBack = steps(view(2), "back")
            assertNull(wish, progress.refusal(view(2), hiddenBack))
            assertFalse(wish, hiddenBack.single().order.has("dismissKeyboard"))
        }
        assertNull(StepProgress("뒤로 가 줘").veto(view(1, "UNKNOWN"), "back"))
    }

    @Test fun unknownMissingOrUnstableIsNeitherHiddenNorSafeForBack() {
        val progress = StepProgress("키보드 내려줘")
        for (view in listOf(view(1, "UNKNOWN"), view(1).apply { remove("keyboard") },
            view(1).apply { remove("incomplete") }, view(1).put("incomplete", true),
            view(1).put("unseen", true), view(1).put("restless", true), view(1).put("error", "lost"))) {
            assertFalse(progress.dismissed(view))
            val back = steps(view, "back").single()
            assertNotNull(progress.constrainBack(view, back))
            assertFalse(back.order.has("dismissKeyboard"))
        }
    }

    @Test fun aVisibleKeyboardCountsEvenOnAnIncompleteOrRestlessScreen() {
        for (view in listOf(view(1, "SHOWN").put("incomplete", true), view(1, "SHOWN").put("restless", true))) {
            val progress = StepProgress("키보드 내려줘")
            assertFalse(progress.dismissed(view))
            val dismiss = steps(view, "back").single()
            assertNull(progress.constrainBack(view, dismiss))
            assertTrue(dismiss.order.getBoolean("dismissKeyboard"))
            val navigate = steps(view, "back").single()
            assertNull(StepProgress("뒤로 가 줘").constrainBack(view, navigate))
            assertFalse(navigate.order.has("dismissKeyboard"))
            assertNotNull(StepProgress("키보드 내리지 마").veto(view, "back"))
        }
    }

    @Test fun truncatedViewStillReportsKeyboardState() {
        val progress = StepProgress("키보드 내려줘")
        val shown = view(1, "SHOWN").put("truncated", true)
        val hidden = view(2).put("truncated", true)
        val back = steps(shown, "back").single()
        assertFalse(progress.dismissed(shown))
        assertNull(progress.constrainBack(shown, back))
        assertTrue(back.order.getBoolean("dismissKeyboard"))
        assertTrue(progress.dismissed(hidden))
        assertNotNull(progress.constrainBack(hidden, steps(hidden, "back").single()))
        assertNull(StepProgress("키보드 닫고 뒤로 가 줘").veto(hidden, "back"))
    }

    @Test fun negationAndOrdinaryNavigationHaveNoDismissalGoal() {
        for (wish in listOf("키보드 내리지 마", "키보드를 닫지 말고 제목 써 줘", "키보드 내려 주지 마",
            "키보드 안 내리고 뒤로 가 줘", "키보드 안 닫아도 돼", "Don't hide the keyboard")) {
            val progress = StepProgress(wish)
            assertFalse(wish, progress.requestsDismissal)
            assertFalse(progress.dismissed(view(1)))
            assertNotNull(wish, progress.veto(view(1, "SHOWN"), "back"))
            assertNotNull(wish, progress.veto(view(1, "UNKNOWN"), "back"))
            assertNull(wish, progress.veto(view(1), "back"))
        }
        assertFalse(StepProgress("키보드 소리 낮춰 줘").requestsDismissal)
        val back = steps(view(1), "back")
        assertNull(StepProgress("뒤로 가 줘").refusal(view(1), back))
        assertFalse(back.single().order.has("dismissKeyboard"))
        val navigation = StepProgress("이전 화면으로 가 줘")
        for (state in listOf(view(2, "SHOWN"), view(3), view(4, "UNKNOWN"))) {
            val plain = steps(state, "back")
            assertNull(navigation.refusal(state, plain))
            assertFalse(plain.single().order.has("dismissKeyboard"))
        }
    }

    @Test fun showComplaintVisibilityAndKeypadPhrasesAreClassifiedAccurately() {
        for (wish in listOf("키보드 꺼내 줘", "자판 꺼내 줘")) {
            val progress = StepProgress(wish)
            assertFalse(wish, progress.requestsDismissal)
            assertFalse(wish, progress.dismissed(view(1)))
            assertNull(wish, progress.veto(view(1), "back"))
            val back = steps(view(2, "SHOWN"), "back")
            assertNull(wish, progress.refusal(view(2, "SHOWN"), back))
            assertFalse(wish, back.single().order.has("dismissKeyboard"))
        }
        for (wish in listOf("키보드 안 보이게 해 줘", "키보드 안 내려가는데 내려 줘", "자판 안 보이게 해 줘")) {
            val progress = StepProgress(wish)
            assertTrue(wish, progress.requestsDismissal)
            assertTrue(wish, progress.needsHidden)
            assertTrue(wish, progress.dismissed(view(1)))
            assertNotNull(wish, progress.veto(view(1), "back"))
            assertNotNull(wish, progress.veto(view(1), "tap \"제목\""))
            val back = steps(view(2, "SHOWN"), "back")
            assertNull(wish, progress.refusal(view(2, "SHOWN"), back))
            assertTrue(wish, back.single().order.getBoolean("dismissKeyboard"))
        }
        for (wish in listOf("키패드 내려 줘", "키패드 닫아 줘", "키패드 내리지 마")) {
            val progress = StepProgress(wish)
            assertFalse(wish, progress.requestsDismissal)
            assertNull(wish, progress.veto(view(1), "back"))
            val back = steps(view(2, "SHOWN"), "back")
            assertNull(wish, progress.refusal(view(2, "SHOWN"), back))
            assertFalse(wish, back.single().order.has("dismissKeyboard"))
        }
    }

    @Test fun explicitlyRequestedTypingAndRefocusCanFollowDismissal() {
        for (wish in listOf("키보드 내리고 제목에 다시 입력해 줘", "키보드를 닫고 입력창을 다시 눌러 줘",
            "키보드 내렸다가 다시 올려 줘", "키보드 닫은 후 검색창 다시 탭해 줘", "Hide the keyboard then refocus the field")) {
            val progress = StepProgress(wish)
            progress.observed(view(0), "tap \"제목\"", view(1, "SHOWN"))
            progress.observed(view(1, "SHOWN"), "back", view(2))
            assertTrue(wish, progress.dismissed(view(2)))
            assertFalse(wish, progress.needsHidden)
            assertNull(wish, progress.veto(view(2), "tap \"제목\""))
            assertNull(wish, progress.veto(view(2), "type \"본문\" 수정"))
            val back = steps(view(3, "SHOWN"), "back")
            assertNull(wish, progress.refusal(view(3, "SHOWN"), back))
            assertTrue(wish, back.single().order.getBoolean("dismissKeyboard"))
        }
        val first = StepProgress("제목 입력하고 키보드 내려 줘")
        assertNull(first.veto(view(1), "type \"제목\" 예시"))
        first.observed(view(1), "tap \"제목\"", view(2, "SHOWN"))
        first.observed(view(2, "SHOWN"), "back", view(3))
        assertNotNull(first.veto(view(3), "tap \"제목\""))
    }

    @Test fun returningToTheSameStateBlocksOnlyTheSameActionOnTheSameField() {
        val progress = StepProgress("메모 확인해 줘")
        val a = view(1)
        val b = view(2, "SHOWN")
        val again = view(3)
        progress.observed(a, "tap \"제목\"", b)
        assertNull(progress.veto(b, "tap \"제목\""))
        progress.observed(b, "back", again)
        assertNotNull(progress.veto(again, "tap \"제목\""))
        assertNotNull(progress.veto(view(4), "tap \"본문\" \"제목\""))
        assertNull(progress.veto(again, "tap \"본문\""))
        assertNull(progress.veto(again, "type \"제목\" 새 제목"))
        assertNull(progress.veto(view(4).put("window", 7), "tap \"제목\""))
        assertNull(progress.veto(view(4).put("texts", JSONArray(listOf("다른 메모"))), "tap \"제목\""))
        assertNull(StepProgress(progress.wish).veto(again, "tap \"제목\""))
    }

    @Test fun anUnobservedOrPartialTransitionDoesNotEstablishACycle() {
        for (b in listOf(view(2, "UNKNOWN"), view(2, "SHOWN").put("unseen", true),
            view(2, "SHOWN").put("incomplete", true), view(2, "SHOWN").put("restless", true),
            view(2, "SHOWN").put("ready", JSONObject()), view(2, "SHOWN").put("refused", "moved"))) {
            val progress = StepProgress("항목 확인해 줘")
            progress.observed(view(1), "tap \"제목\"", b)
            progress.observed(b, "back", view(3))
            assertNull(progress.veto(view(3), "tap \"제목\""))
        }
    }

    @Test fun aThirdPressNeedsTheSameLoopAndMustRespectDeliberateRepeats() {
        fun page(look: Int, name: String) = view(look).put("texts", JSONArray(listOf(name)))
        val press = "tap \"목록\""
        val first = page(1, "안내")
        val second = page(2, "선택")
        for (wish in listOf("안내 끝내 줘", "목록 세 번 눌러 줘")) {
            val progress = StepProgress(wish)
            progress.observed(first, press, second)
            assertNull(progress.veto(second, press))
            progress.observed(second, press, page(3, "안내"))
            if ("세 번" in wish) assertNull(progress.veto(page(4, "안내"), press))
            else assertNotNull(progress.veto(page(4, "안내"), press))
            assertNull(progress.veto(page(4, "새 단계"), press))
        }
    }

    private val compound = "음량 조금 올리고 밝기도 낮춰 줘"
    private val louder = "tap \"크게\""

    @Test fun anObservedSingleAdjustmentIsProtectedWhileOtherWorkRemains() {
        val progress = StepProgress(compound)
        assertNull(progress.veto(panel(1, 3), louder))
        progress.observed(panel(1, 3), louder, panel(2, 4))
        assertNotNull(progress.veto(panel(2, 4), louder))
        assertNotNull(progress.veto(panel(3, 4), "tap \"작게\" \"크게\""))
        assertNull(progress.veto(panel(3, 4), "tap \"작게\""))
        assertNull(progress.veto(panel(3, 3), louder))
        assertNull(progress.veto(panel(3, 4, "밝기"), louder))
        progress.observed(panel(3, 4, "밝기"), "tap \"작게\"", panel(4, 3, "밝기"))
        assertNotNull(progress.veto(panel(4, 3, "밝기"), "tap \"작게\""))
        assertNotNull(progress.veto(panel(5, 4), louder))
        assertNull(StepProgress(compound).veto(panel(5, 4), louder))
    }

    @Test fun deliberateCountsAbsoluteValuesAndUnfinishedAdjustmentsCanContinue() {
        for (wish in listOf("음량 두 칸 올리고 밝기도 조금 낮춰 줘", "음량 7까지 올리고 밝기도 조금 낮춰 줘",
            "음량 조금 올리고 음량 한 칸 더 올려 줘", "음량 끝까지 올리고 밝기도 조금 낮춰 줘",
            "음량 조금 올리고 한 번 더 올려 줘", "음량 다섯 단계 올리고 밝기는 한 칸 낮춰 줘")) {
            val progress = StepProgress(wish)
            progress.observed(panel(1, 3), louder, panel(2, 4))
            assertNull(wish, progress.veto(panel(2, 4), louder))
        }
    }

    @Test fun anOppositeChangeOrAGuideDoesNotSpendTheRequestedAdjustment() {
        val progress = StepProgress(compound)
        progress.observed(panel(1, 3), louder, panel(2, 2))
        assertNull(progress.veto(panel(2, 2), louder))
        progress.observed(panel(3, 3).put("texts", JSONArray(listOf("안내"))), louder, panel(4, 4))
        assertNull(progress.veto(panel(4, 4), louder))
        val batch = steps(panel(5, 3), "tap \"크게\" \"크게\"")
        progress.record(panel(5, 3), batch, panel(6, 4).put("did", 2))
        assertNull(progress.veto(panel(6, 4), louder))
    }

    @Test fun onlyStrictReadbackCanSpendAnAdjustment() {
        val before = panel(1, 3)
        for (after in listOf(panel(2, 3), panel(2, 11), panel(1, 4), panel(2, 4).put("did", 0),
            panel(2, 4).put("unseen", true), panel(2, 4).put("ready", JSONObject()), panel(2, 4).put("incomplete", true),
            panel(2, 4).put("toast", "changed"), panel(2, 4).put("texts", JSONArray(listOf("안내 2단계"))))) {
            val progress = StepProgress(compound)
            if (!after.has("did")) after.put("did", 1)
            progress.record(before, steps(before, louder), after)
            val check = if (after.optBoolean("unseen") || after.optBoolean("incomplete")) panel(3, 4) else after
            assertNull(progress.veto(check, louder))
        }
    }

    @Test fun anObservedAskAdjustmentIsVetoedOnRepeatWhileDefaultObservedStaysJoyOnly() {
        for (label in listOf("음량 올리기", "올리기")) {
            val raise = "tap \"$label\""
            val before = panel(1, 3, up = label, down = "낮추기")
            val after = panel(2, 4, up = label, down = "낮추기")
            assertEquals(label, Hands.ASK, Hands.whose(label))
            assertEquals(label, label, before.list("elements")[0].getString("doubt"))
            assertNull(label, Adjustment.observed(steps(before, raise).single(), before,
                panel(2, 4, up = label, down = "낮추기").put("did", 1)))
            assertNotNull(label, Adjustment.observed(steps(before, raise).single(), before,
                panel(2, 4, up = label, down = "낮추기").put("did", 1), allowAsk = true))

            val otherDoubtBefore = panel(1, 3, up = label, down = "낮추기").apply {
                list("elements")[0].put("doubt", "다른 경고")
            }
            val otherDoubtAfter = panel(2, 4, up = label, down = "낮추기").apply {
                list("elements")[0].put("doubt", "다른 경고")
            }.put("did", 1)
            assertNull(label, Adjustment.observed(steps(otherDoubtBefore, raise).single(), otherDoubtBefore,
                otherDoubtAfter, allowAsk = true))

            val progress = StepProgress(compound)
            assertNull(label, progress.veto(before, raise))
            progress.observed(before, raise, after)
            assertNotNull(label, progress.veto(panel(2, 4, up = label, down = "낮추기"), raise))
            assertNull(label, progress.veto(panel(3, 4, up = label, down = "낮추기"), "tap \"낮추기\""))
            assertNull(label, progress.veto(panel(3, 3, up = label, down = "낮추기"), raise))
            assertNull(label, progress.veto(panel(3, 4, "밝기", up = label, down = "낮추기"), raise))

            val rejected = StepProgress(compound)
            rejected.observed(before, raise, panel(2, 4, up = label, down = "낮추기").put("toast", "changed"))
            assertNull(label, rejected.veto(panel(2, 4, up = label, down = "낮추기"), raise))
        }
        val joyWithDoubtBefore = panel(1, 3).apply { list("elements")[0].put("doubt", "크게") }
        val joyWithDoubtAfter = panel(2, 4).apply { list("elements")[0].put("doubt", "크게") }.put("did", 1)
        assertNull(Adjustment.observed(steps(joyWithDoubtBefore, louder).single(), joyWithDoubtBefore,
            joyWithDoubtAfter, allowAsk = true))
    }

    @Test fun unfinishedOrDeliberatelyCountedAskAdjustmentsCanContinue() {
        val raise = "tap \"음량 올리기\""
        val before = panel(1, 3, up = "음량 올리기", down = "음량 낮추기")
        for (wish in listOf("음량 조금 올려 줘", "음량 두 칸 올리고 밝기도 조금 낮춰 줘",
            "음량 7까지 올리고 밝기도 조금 낮춰 줘", "음량 끝까지 올리고 밝기도 조금 낮춰 줘",
            "음량 조금 올리고 한 번 더 올려 줘")) {
            val progress = StepProgress(wish)
            progress.observed(before, raise, panel(2, 4, up = "음량 올리기", down = "음량 낮추기"))
            assertNull(wish, progress.veto(panel(2, 4, up = "음량 올리기", down = "음량 낮추기"), raise))
        }
    }
}

package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.Told
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TextRunTest {
    // Distinct callbacks can be equal. Neither gets to use the other's invitation or approval.
    private class Owner(override val avoid: String? = null) : TextRun {
        val events = mutableListOf<Any>()
        override fun ready() { events += "ready" }
        override fun progressed(count: Int) { events += count }
        override fun finished(result: TextResult) { events += result }
        override fun closed() { events += "closed" }
        override fun equals(other: Any?) = other is Owner
        override fun hashCode() = 1
    }

    @Test fun oneOwnerOneTaskAndNoDeliveryDuringReview() = runBlocking {
        val owner = Owner()
        val stale = Owner()
        val work = TextWork(owner)
        val goal = "  Café 2\n세 칸  "
        assertNull(work.start(owner, goal))
        work.ready()
        work.ready()
        assertNull(work.start(stale, goal))
        for (invalid in listOf(" ", "a\t", "b\u0000", "x\uD800", "x".repeat(1601))) assertNull(work.start(owner, invalid))
        val request = work.start(owner, goal)!!
        val first = request.revision
        assertEquals(goal, first.words)
        assertNull(first.rawSpeech)
        assertNull(request.trace)
        assertNull(work.start(owner, "different task"))
        assertFalse(work.pause(stale))
        assertFalse(work.guide(owner, "unsolicited"))
        assertFalse(work.cancel(stale))
        work.progress(first, 1)
        assertTrue(work.pause(owner))
        assertFalse(work.pause(owner))
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { work.next() }
        assertFalse(work.guide(stale, "wrong owner"))
        assertFalse(work.guide(owner, "\r"))
        assertSame(first, request.revision)
        work.progress(first, 2)
        assertFalse(work.finish(first, TextResult.Verified))
        assertFalse(waiting.isCompleted)
        val add = "  À 7:05, not 7:50  "
        assertTrue(work.guide(owner, add))
        val second = waiting.await()
        assertSame(request.revision, second)
        assertNotSame(first, second)
        assertEquals(listOf(goal, add), second.said)
        assertEquals(listOf(goal, add), second.originals)
        assertNull(second.rawSpeech)
        assertTrue(second.words.endsWith(add))
        assertFalse(work.guide(owner, "repeat"))
        assertFalse(work.finish(first, TextResult.Verified))
        work.progress(second, 1)
        work.progress(second, 2)
        val result = TextResult.Reply("매표소")
        assertTrue(work.finish(second, result))
        assertTrue(request.ended)
        assertEquals(result.text, request.reply)
        assertFalse(work.pause(owner))
        assertFalse(work.finish(second, TextResult.Blocked))
        assertNull(work.start(owner, goal))
        work.close()
        work.close()
        assertEquals(listOf("ready", 1, 2, result, "closed"), owner.events)
        assertTrue(stale.events.isEmpty())
    }

    @Test fun cancellationIsNotSessionCloseAndNoLateResultWins() {
        for (paused in listOf(false, true)) {
            val owner = Owner()
            val work = TextWork(owner)
            work.ready()
            val turn = work.start(owner, "Find a place")!!.revision
            if (paused) assertTrue(work.pause(owner))
            assertTrue(work.cancel(owner))
            assertFalse(work.guide(owner, "go on"))
            work.progress(turn, 5)
            assertFalse(work.finish(turn, TextResult.Reply("late")))
            assertEquals(listOf("ready"), owner.events)
            work.close()
            assertEquals(listOf("ready", "closed"), owner.events)
        }
        val owner = Owner()
        val work = TextWork(owner)
        work.close()
        work.ready()
        assertNull(work.start(owner, "late start"))
        assertEquals(listOf("closed"), owner.events)
    }

    @Test fun onlyLiveUnmutedVoiceCanAcquireMicrophone() {
        assertTrue(microphoneAllowed(4, 4, 4, true, false))
        assertFalse(microphoneAllowed(4, 4, 4, true, true))
        assertFalse(microphoneAllowed(4, 4, 4, false, false))
        assertFalse(microphoneAllowed(0, 0, 0, true, false))
        assertFalse(microphoneAllowed(4, 3, 4, true, false))
        assertFalse(microphoneAllowed(4, 4, 5, true, false))
        assertTrue(projectionAllowed(4, 4, true, true, false))
        assertTrue(projectionAllowed(4, 4, false, false, true))
        assertFalse(projectionAllowed(4, 4, true, false, true))
        assertFalse(projectionAllowed(4, 4, false, false, false))
        assertFalse(projectionAllowed(0, 0, true, false, false))
        assertFalse(projectionAllowed(3, 4, true, true, false))
        val speech = Asked("눈", rawSpeech = "눈")
        speech.change("아니 문", "문")
        assertEquals("아니 문", speech.revision.rawSpeech)
        assertEquals("문", speech.words)
    }

    /** Real parser, history, safety and verifiers. Only the blocking Android and model boundaries are synthetic. */
    private class Phone(val goal: String = "Where is the meeting?", avoid: String? = null) {
        val owner = Owner(avoid)
        val work = TextWork(owner).apply { ready() }
        val wish = work.start(owner, goal)!!
        var serial = 0
        var label = "Details"
        var role = "button"
        var facts = "Meeting in hall A"
        var pkg = if (avoid == null) "example.notes" else "example.launcher"
        var route = if (goal.endsWith('?')) "ANSWER" else "TASK"
        var plan = "say Hall A"
        var observation = "OBSERVED: Meeting in hall A"
        var kind = "FACT"
        var answerEvidence = "ANSWER"
        var rewrite = "UNKNOWN"
        var actionEvidence = "VERIFIED"
        var safe = "SAFE"
        var readable = true
        var frameReadable = true
        var onView: (JSONObject) -> Unit = {}
        var beforeInput: () -> Unit = {}
        var onInput: (JSONObject) -> Unit = {}
        var onVerify: () -> Unit = {}
        var onPlan: () -> Unit = {}
        /** What he has opened over the task's app: another app, a prompt (""), or nothing. */
        var over: String? = null
        var clock = 10_000L
        var movedAt = 0L
        var onNap: () -> Unit = {}
        val paused = mutableListOf<String?>()
        val plans = mutableListOf<String>()
        val actions = mutableListOf<String>()
        val checks = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val orders = mutableListOf<Pair<String, String>>()
        var observedPrivateFrame = false
        private val engine = TextEngine(work, "example.owner", { readable && over == null }, { frameReadable }, ::send, ::ask, work::progress,
            front = { (over ?: pkg).ifEmpty { null } }, launcher = "example.launcher", moved = { movedAt }, now = { clock }, paused = paused::add,
            nap = { clock += 80; onNap() }, note = notes::add)

        /** He looks at [app] for [ms] while the next step is planned. */
        fun leaves(app: String, ms: Long) {
            val back = clock + ms
            onPlan = { over = app; onPlan = {} }
            onNap = { if (clock >= back) over = null }
        }

        fun execute() = engine.execute(wish, wish.revision)

        private fun view(): JSONObject {
            val element = JSONObject().put("head", label).put("label", label).put("role", role)
                .put("state", "").put("x", 40).put("y", 500)
            return JSONObject().put("app", if (owner.avoid != null && pkg == "example.launcher") "Home" else "Notes")
                .put("package", pkg).put("image", "synthetic")
                .put("window", 7).put("windows", JSONArray(listOf(7))).put("look", ++serial)
                .put("truncated", false).put("incomplete", false).put("keyboard", "HIDDEN")
                .put("elements", JSONArray().put(element)).put("texts", JSONArray().put(facts)).also(onView)
        }

        private fun send(order: JSONObject, guard: () -> Unit): JSONObject {
            val op = order.getString("op")
            if (op == "act" || op == "launch") beforeInput()
            guard()
            orders += op to pkg
            return when (op) {
                "launchers" -> JSONObject().put("launchers", JSONObject().put("Notes", "example.notes/Main")
                    .put("Owner", "example.owner/Main").put("Caller", "example.caller/Main").put("Other", ""))
                "launch" -> {
                    actions += order.getString("component")
                    if (owner.avoid != null) pkg = order.getString("component").substringBefore('/')
                    JSONObject().put("package", pkg)
                }
                "start", "look" -> view()
                "act" -> {
                    assertEquals(serial, order.getInt("look"))
                    val step = order.getJSONArray("steps").getJSONObject(0)
                    actions += step.optString("text", step.getString("do"))
                    onInput(step)
                    view().put("did", 1)
                }
                else -> error("Unexpected phone operation $op")
            }
        }

        private fun ask(messages: JSONArray, think: Boolean): String {
            if ("private-frame" in messages.toString()) observedPrivateFrame = true
            val rules = messages.getJSONObject(0).getString("content")
            val last = messages.getJSONObject(messages.length() - 1)
            return when {
                rules.startsWith("Decide what the owner wants") -> route
                rules.startsWith("You operate") -> {
                    val parts = last.getJSONArray("content")
                    plans += parts.getJSONObject(parts.length() - 1).getString("text")
                    onPlan()
                    plan
                }
                rules.startsWith("Independently check this proposed") -> safe
                rules.startsWith("Read the current phone screen") -> {
                    assertTrue(think)
                    checks += "read"
                    observation
                }
                rules.startsWith("Classify the proposed") -> kind
                rules.startsWith("Answer the owner's request from these observations") -> rewrite
                rules.startsWith("Independently check what Joy") -> {
                    assertTrue(think)
                    assertTrue(last.getString("content").contains(observation.removePrefix("OBSERVED: ")))
                    checks += "answer"
                    onVerify()
                    answerEvidence
                }
                rules.startsWith("Independently check the entire") -> {
                    assertTrue(think)
                    checks += "action"
                    onVerify()
                    actionEvidence
                }
                else -> error("Unexpected model request")
            }
        }
    }

    @Test fun aFailedHomeLaunchDoesNotGrantWorkAndManualRunsNeverLaunchHome() {
        val owner = Owner("example.caller")
        val work = TextWork(owner).apply { ready() }
        var launches = 0
        assertNull(work.start(Owner("example.caller"), "Open Notes") { error("wrong owner") })
        assertNull(work.start(owner, "Open Notes") { launches++; false })
        assertEquals(1, launches)
        assertFalse(work.pause(owner))
        val manual = Owner()
        val other = TextWork(manual).apply { ready() }
        assertNotNull(other.start(manual, "Open Notes") { error("manual pairing already left for Home") })
    }

    private fun inNotes(step: String) = Phone("Open details", "example.caller").apply {
        plan = "open Notes"
        onPlan = { if (pkg == "example.notes") { plan = step; onPlan = {} } }
    }

    @Test fun aHandoffNeedsHomeNotMerelyAnyReadableApp() {
        for (other in listOf("example.caller", "example.notes", "")) {
            val phone = Phone(avoid = "example.caller").apply { pkg = other }
            assertSame(other, TextResult.Blocked, phone.execute())
            assertTrue(phone.orders.isEmpty())
        }
        val ok = Phone("Open Notes", "example.caller").apply { route = "APP Notes" }
        assertSame(TextResult.Verified, ok.execute())
        assertEquals("start" to "example.launcher", ok.orders.first())
        assertEquals(listOf("example.notes/Main"), ok.actions)
        val manual = Phone().apply { pkg = "example.caller" }
        assertTrue(manual.execute() is TextResult.Reply)
    }

    @Test fun theCallerCannotBeOpenedFromTheCatalogOrTouchedInsideTheInputLock() {
        for (open in listOf(true, false)) {
            val phone = Phone("Open Caller", "example.caller").apply {
                if (open) route = "APP Caller" else plan = "open Caller"
            }
            assertFalse(phone.execute() is TextResult.Verified)
            assertTrue(phone.orders.any { it.first == "launchers" })
            assertTrue(phone.actions.isEmpty())
        }
        val icon = Phone("Open Caller", "example.caller").apply { label = "Caller"; plan = "tap \"Caller\"" }
        assertSame(TextResult.Blocked, icon.execute())
        assertTrue(icon.actions.isEmpty())
        var intercepted = false
        val queued = inNotes("tap \"Details\"").apply {
            beforeInput = { if (pkg == "example.notes") { intercepted = true; pkg = "example.caller" } }
        }
        assertSame(TextResult.Blocked, queued.execute())
        assertTrue(intercepted)
        assertEquals(listOf("example.notes/Main"), queued.actions)
    }

    @Test fun neitherTheImmediateReadbackNorAWindowFollowingAnInputCanAdoptTheCaller() {
        for (whenChanged in listOf("readback", "following", "stale frame")) {
            val phone = inNotes("tap \"Details\"").apply {
                onInput = {
                    plan = "done"
                    movedAt = clock + 50
                    if (whenChanged == "following") onPlan = { pkg = "example.caller" }
                    else {
                        if (whenChanged == "readback") pkg = "example.caller"
                        onView = { it.put("package", "example.caller").put("image", "private-frame").put("texts", JSONArray().put("private-frame")) }
                    }
                }
            }
            assertFalse(whenChanged, phone.execute() is TextResult.Verified)
            assertEquals(whenChanged, listOf("example.notes/Main", "tap"), phone.actions)
            assertFalse(whenChanged, phone.observedPrivateFrame)
            assertTrue(whenChanged, phone.orders.none { it.second == "example.caller" })
        }
    }

    @Test fun onlyTheCurrentOwnerCanReturnToTheObservedTaskForGuidance() {
        val owner = Owner("example.caller")
        val work = TextWork(owner).apply { ready() }
        val first = work.start(owner, "See details")!!.revision
        work.observed(first, "example.notes")
        work.observed(first, "example.caller")
        assertTrue(work.pause(owner))
        work.observed(first, "example.late")
        val resumed = mutableListOf<String?>()
        assertFalse(work.guide(Owner("example.caller"), "change", resumed::add))
        assertTrue(resumed.isEmpty())
        assertTrue(work.guide(owner, "change", resumed::add))
        assertEquals(listOf("example.notes"), resumed)
        assertFalse(work.finish(first, TextResult.Reply("late")))
        val manual = Phone()
        assertTrue(manual.work.pause(manual.owner))
        assertTrue(manual.work.guide(manual.owner, "change") { error("manual guidance should not launch") })
    }

    @Test fun sensitiveRepliesAndOwnerButtonsStayLocalOnAHandoff() {
        for (answer in listOf("access token: abc", "access_token=abc", "Your password is spring", "비밀번호", "인증번호", "vr1:", "123456")) {
            assertSame(answer, TextResult.Blocked, textAnswer(answer))
        }
        for (name in listOf("Save", "Send")) {
            val phone = inNotes("tap \"$name\"").apply { label = name }
            assertSame(name, TextResult.Press, phone.execute())
            assertEquals(listOf("example.notes/Main"), phone.actions)
        }
    }

    @Test fun aFactNeedsIndependentAnswerEvidenceAndStableReadback() {
        val phone = Phone()
        val reply = phone.execute() as TextResult.Reply
        assertEquals("Hall A", reply.text)
        assertFalse(reply.toString().contains(reply.text))
        assertEquals(listOf("read", "answer"), phone.checks)
        assertEquals(3, phone.serial)
        for (answer in listOf("say Hall A", "Hall A")) {
            for (verdict in listOf("UNKNOWN", "VERIFIED", "ANSWER plus more")) {
                val rejected = Phone().apply { plan = answer; answerEvidence = verdict }
                assertSame(TextResult.Uncertain, rejected.execute())
                val expected = if (verdict == "UNKNOWN") listOf("read", "answer") else listOf("read", "answer", "answer")
                assertEquals(expected, rejected.checks)
            }
            val moved = Phone().apply { plan = answer; onVerify = { facts = "Meeting in hall B" } }
            assertSame(TextResult.Uncertain, moved.execute())
            assertEquals(listOf("read", "answer"), moved.checks)
            assertSame(TextResult.Uncertain, Phone().apply { plan = answer; observation = "UNKNOWN" }.execute())
        }
        val bare = Phone().apply { plan = "Hall A" }
        assertEquals("Hall A", (bare.execute() as TextResult.Reply).text)
        assertEquals(listOf("read", "answer"), bare.checks)
        for (broken in listOf("tap Details", "done, Hall A", "say", "Hall A\nHall B")) {
            val rejected = Phone().apply { plan = broken }
            assertFalse(broken, rejected.execute() is TextResult.Reply)
            assertTrue(broken, rejected.checks.isEmpty() && rejected.actions.isEmpty())
        }
        for (kind in listOf("DONE", "LOST", "WAIT", "FACT extra", "HAND", "NAME")) {
            val rejected = Phone().apply { this.kind = kind }
            val result = rejected.execute()
            if (kind == "HAND" || kind == "NAME") assertSame(TextResult.Blocked, result)
            else assertSame(TextResult.Uncertain, result)
            assertEquals(listOf("read"), rejected.checks)
        }
    }

    @Test fun aRefusedAnswerIsWrittenOnceFromTheReadingAndCheckedAgain() {
        fun refusedFirst(text: String, second: String = "ANSWER") = Phone().apply {
            plan = "say Hall A"
            rewrite = text
            answerEvidence = "UNKNOWN"
            onVerify = { if (checks.count { it == "answer" } == 2) answerEvidence = second }
        }
        val written = refusedFirst("The meeting is in hall A")
        assertEquals("The meeting is in hall A", (written.execute() as TextResult.Reply).text)
        assertEquals(listOf("read", "answer", "read", "answer"), written.checks)
        val twice = refusedFirst("say The meeting is in hall A", second = "UNKNOWN")
        assertSame(TextResult.Uncertain, twice.execute())
        assertEquals(listOf("read", "answer", "read", "answer"), twice.checks)
        for (unusable in listOf("UNKNOWN", "unknown.", "say Hall A\nand more", "Hall 4271")) {
            val refused = refusedFirst(unusable)
            assertSame(unusable, TextResult.Uncertain, refused.execute())
            assertEquals(unusable, listOf("read", "answer"), refused.checks)
        }
        val missing = refusedFirst("The meeting is not on this screen")
        missing.onVerify = { missing.kind = "LOST" }
        assertSame(TextResult.Uncertain, missing.execute())
        assertEquals(listOf("read", "answer"), missing.checks)
        val moved = refusedFirst("say The meeting is in hall A")
        moved.onVerify = {
            if (moved.checks.count { it == "answer" } == 2) { moved.answerEvidence = "ANSWER"; moved.facts = "Meeting in hall B" }
        }
        assertSame(TextResult.Uncertain, moved.execute())
        assertTrue("${moved.notes}", "screen changed before the answer" in moved.notes)
    }

    @Test fun aRouteCopiedWithItsMeaningIsStillThatRoute() {
        val phone = Phone().apply { route = "ANSWER — a question or lookup requiring a factual reply, including after navigating." }
        assertEquals("Hall A", (phone.execute() as TextResult.Reply).text)
        val copied = "ANSWER — a question or lookup requiring a factual reply, including after navigating."
        for (route in listOf("ANSWER, then tap Delete", "BLOCK — ambiguous", "ANSWER — ambiguous, requires a secret",
            "$copied\nBLOCK — ambiguous, requires a secret, prompt acceptance, security or consequential action.")) {
            val refused = Phone().apply { this.route = route }
            assertSame(TextResult.Blocked, refused.execute())
            assertTrue(route, refused.actions.isEmpty() && refused.checks.isEmpty())
        }
    }

    @Test fun aTextTaskNotesWhereItStoppedWithoutAnyContent() {
        // Markers for everything that is private; none may reach the log.
        fun phone() = Phone("Where is the Quokka meeting?").apply {
            pkg = "example.ibex"; label = "Lynxlabel"; facts = "Meeting in Zebrahall"; observation = "OBSERVED: Meeting in Zebrahall"; plan = "say Zebrahall"
            onView = { it.put("app", "Okapiapp") }
        }
        val secrets = listOf("Quokka", "ibex", "Lynxlabel", "Okapiapp", "Zebrahall", "Yakhall", "4271")
        val moved = phone().apply { onView = { it.put("app", "Okapiapp"); if ("read" in checks) it.getJSONArray("texts").put(0, "Meeting in Yakhall") } }
        val invented = phone().apply { plan = "say Zebrahall 4271" }
        val malformed = phone().apply { observation = "Meeting in Zebrahall" }
        val found = phone()
        for ((run, reason) in listOf(moved to "screen differs: text 0", invented to "number not on screen", malformed to "screen read not in the asked form", found to null)) {
            val result = run.execute()
            if (reason == null) assertEquals("Zebrahall", (result as TextResult.Reply).text) else {
                assertSame(reason, TextResult.Uncertain, result)
                assertTrue("$reason: ${run.notes}", reason in run.notes)
            }
            assertTrue("${run.notes}", run.notes.lastOrNull()?.startsWith("ended ") == true)
            for (note in run.notes) for (secret in secrets) assertFalse(note, note.contains(secret, ignoreCase = true))
        }
    }

    @Test fun aModelFailureAfterATapIsNotedWithoutItsText() {
        val phone = Phone("Open details").apply {
            plan = "tap \"Details\""
            onPlan = { if (plans.size == 2) throw ServerFailure(Sentence(Told.SERVER_TIMEOUT)) }
        }
        val result = phone.execute()
        assertEquals(listOf("tap"), phone.actions)
        assertSame(TextResult.Uncertain, result)
        assertTrue("${phone.notes}", phone.notes.any { it.startsWith("model failed after a tap") })
        assertTrue("${phone.notes}", phone.notes.last().startsWith("ended "))
        for (note in phone.notes) assertFalse(note, note.contains("Details", ignoreCase = true))
    }

    @Test fun aMalformedAnswerVerdictIsRetriedWithoutAcceptingItsText() {
        val phone = Phone().apply {
            answerEvidence = "ANSWER: Hall A"
            onVerify = {
                if (checks.count { it == "answer" } == 2) answerEvidence = "ANSWER"
            }
        }
        assertEquals("Hall A", (phone.execute() as TextResult.Reply).text)
        assertEquals(listOf("read", "answer", "answer"), phone.checks)
    }

    @Test fun onlyActionVerificationCanCompleteAnAction() {
        val wrongKind = Phone("Show the meeting")
        assertSame(TextResult.Uncertain, wrongKind.execute())
        assertEquals(listOf("read"), wrongKind.checks)
        val question = Phone().apply { plan = "done" }
        assertSame(TextResult.Uncertain, question.execute())
        assertTrue(question.checks.isEmpty())
        val yes = Phone("Show the meeting").apply { plan = "done" }
        assertSame(TextResult.Verified, yes.execute())
        assertEquals(listOf("action"), yes.checks)
        assertEquals(3, yes.serial)
        for (evidence in listOf("ANSWER", "UNKNOWN", "VERIFIED except time")) {
            val no = Phone("Show the meeting").apply { plan = "done"; actionEvidence = evidence }
            assertSame(TextResult.Uncertain, no.execute())
            assertEquals(listOf("action"), no.checks)
        }
        val late = Phone("Show the meeting").apply {
            plan = "done"
            onVerify = { assertTrue(work.pause(owner)) }
        }
        assertSame(TextResult.Uncertain, late.execute())
        assertFalse(late.work.finish(late.wish.revision, TextResult.Verified))
        assertEquals(listOf("ready"), late.owner.events)
    }

    @Test fun aLookupNeverUsesASpokenButtonCorrectionOrCompletesFromAnActionVerdict() {
        val wish = Asked("색쌍 버튼을 눌러 줘!", rawSpeech = "색쌍 버튼을 눌러 줘!")
        var looks = 0
        val agent = Agent({ order ->
            when (order.getString("op")) {
                "start" -> JSONObject().put("app", "Demo").put("package", "example.test").put("look", ++looks)
                    .put("image", "synthetic").put("texts", JSONArray()).put("elements", JSONArray().put(JSONObject()
                        .put("role", "button").put("head", "색상").put("label", "색상").put("state", "")
                        .put("beside", "").put("doubt", "").put("x", 345).put("y", 680)))
                "apps" -> JSONObject().put("apps", JSONArray())
                else -> error("A lookup must not press a corrected button")
            }
        }, { messages, _ ->
            val rules = messages.getJSONObject(0).getString("content")
            when {
                rules.startsWith("Decide what the owner wants") -> "ANSWER"
                rules.startsWith("You operate") -> "done"
                else -> error("Unexpected correction or action verification")
            }
        }, phrase = { it.told.name }, decide = { error("Unexpected adjustment") })
        assertSame(TextResult.Uncertain, agent.runText(wish, wish.revision) {})
        assertEquals(1, looks)
    }

    @Test fun aRepaintDuringActionVerificationCannotEstablishSuccess() {
        val phone = Phone("Show the meeting").apply {
            plan = "done"
            onVerify = { onView = { it.put("repainted", true) } }
        }
        assertSame(TextResult.Uncertain, phone.execute())
        assertEquals(listOf("action"), phone.checks)
    }

    @Test fun revisePrivateEntryInPlaceWithoutRepeatingTheInitialStep() {
        val phone = Phone("  Write Café 1 in my private draft  ").apply {
            role = "input"
            label = "Title"
            plan = "type \"Title\" Café 1"
            onInput = { step ->
                facts = step.getString("text")
                if (actions.size == 1) assertTrue(work.pause(owner)) else plan = "done"
            }
        }
        val prior = phone.wish.revision
        assertSame(TextResult.Uncertain, phone.execute())
        assertEquals(listOf("Café 1"), phone.actions)
        assertFalse(phone.work.finish(prior, TextResult.Verified))
        assertEquals(listOf("ready"), phone.owner.events)
        assertTrue(phone.work.guide(phone.owner, "  Instead Café 2  "))
        phone.plan = "type \"Title\" Café 2"
        val result = phone.execute()
        assertSame(TextResult.Verified, result)
        assertTrue(phone.plans[1].contains("type \"Title\" Café 1 -> done"))
        assertTrue(phone.plans[1].contains("  Instead Café 2  "))
        assertEquals(listOf("Café 1", "Café 2"), phone.actions)
        assertTrue(phone.work.finish(phone.wish.revision, result))
        assertEquals(listOf("ready", 1, 2, TextResult.Verified), phone.owner.events)
    }

    @Test fun quotesTheModelPutsAroundTextAreNotTyped() {
        val phone = Phone("Write Café 1 in my private draft").apply {
            role = "input"
            label = "Title"
            plan = "type \"Title\" \"Café 1\""
            onInput = { step ->
                facts = step.getString("text")
                plan = "done"
            }
        }
        assertSame(TextResult.Verified, phone.execute())
        assertEquals(listOf("Café 1"), phone.actions)
    }

    @Test fun enterIsNeverSentAndTheTaskGoesOnWithoutIt() {
        val phone = Phone("Write Café 1 in my private draft").apply {
            plan = "enter"
            onPlan = { if (plans.size > 1) plan = "done" }
        }
        assertSame(TextResult.Verified, phone.execute())
        assertTrue(phone.actions.isEmpty())
        assertTrue(phone.plans[1].contains("enter is not available"))
        val stubborn = Phone().apply { plan = "enter" }
        assertSame(TextResult.Uncertain, stubborn.execute())
        assertTrue(stubborn.actions.isEmpty())
    }

    @Test fun queuedInputMustStillOwnThisExactRevisionInsideHandsLock() {
        for (loss in listOf("pause", "guide", "cancel", "close", "unreadable")) {
            var queued = false
            val phone = Phone("Open details").apply {
                plan = "tap \"Details\""
                beforeInput = {
                    queued = true
                    when (loss) {
                        "pause" -> assertTrue(work.pause(owner))
                        "guide" -> { assertTrue(work.pause(owner)); assertTrue(work.guide(owner, "instead wait")) }
                        "cancel" -> assertTrue(work.cancel(owner))
                        "close" -> work.close()
                        "unreadable" -> readable = false
                    }
                }
            }
            val result = phone.execute()
            assertTrue(loss, queued)
            assertTrue(loss, phone.actions.isEmpty())
            assertSame(loss, if (loss == "unreadable") TextResult.Blocked else TextResult.Uncertain, result)
        }
    }

    @Test fun anUnseenDeliveryCannotBeCreditedOrRetriedAfterApproval() {
        val phone = Phone("Open details").apply {
            plan = "tap \"Details\""
            onInput = { assertTrue(work.pause(owner)); onView = { it.put("unseen", "no matching frame") } }
        }
        assertSame(TextResult.Uncertain, phone.execute())
        assertTrue(phone.work.guide(phone.owner, "Open details"))
        assertSame(TextResult.Uncertain, phone.execute())
        assertEquals(listOf("tap"), phone.actions)
        assertEquals(listOf("ready"), phone.owner.events)
    }

    @Test fun aButtonThatOnlyNamesSavedThingsIsStillTapped() {
        for (name in listOf("저장한 장소", "저장공간", "Saved places", "Save the date: Kim wedding", "Save 20% on shoes")) {
            val phone = Phone("Find details").apply {
                label = name
                plan = "tap \"$name\""
                onInput = { plan = "done" }
            }
            phone.execute()
            assertEquals(name, listOf("tap"), phone.actions)
        }
    }

    @Test fun ownerControlsAndSecurityAreNotUnlockedByGuidanceOrModel() {
        // What he can press himself is told apart; what gives access is never suggested to him.
        val his = listOf("Approve" to false, "Send" to true, "Delete" to true, "OK" to true, "Permissions" to false, "Sign in" to false,
            "확인" to true, "완료" to true, "보내기" to true, "승인" to false, "동의" to false, "권한 허용" to false,
            "저장" to true, "알람 저장" to true, "저장하고 닫기" to true, "Save" to true, "Save changes" to true,
            "저장 버튼" to true, "저장/닫기" to true, "Save, button" to true, "Save&close" to true, "S\u00adave" to true, "Event · Save" to true)
        for ((name, press) in his) {
            val phone = Phone("Find details").apply {
                assertTrue(work.pause(owner))
                assertTrue(work.guide(owner, "Tap $name"))
                label = name
                plan = "tap \"$name\""
            }
            assertSame(name, if (press) TextResult.Press else TextResult.Blocked, phone.execute())
            assertTrue(name, phone.actions.isEmpty())
        }
        // The words that tell what a button stands for are often not on the button.
        for (words in listOf("Enable accessibility access?", "이 앱에 마이크 권한이 필요합니다.")) for (asText in listOf(true, false)) {
            val phone = Phone("Find details").apply {
                label = "OK"
                plan = "tap \"OK\""
                if (asText) facts = words
                else onView = { it.getJSONArray("elements").put(JSONObject().put("head", words).put("label", words).put("role", "item").put("state", "").put("x", 500).put("y", 200)) }
            }
            assertSame("$words $asText", TextResult.Blocked, phone.execute())
            assertTrue(phone.actions.isEmpty())
        }
        for (command in listOf("tap 40,500 \"Details\"", "tap \"Details\" \"Details\"", "notifications", "open Owner")) {
            val phone = Phone().apply { plan = command }
            assertSame(command, TextResult.Blocked, phone.execute())
            assertTrue(command, phone.actions.isEmpty())
        }
        val changed = Phone().apply { plan = "tap \"Details\""; onView = { if (serial == 2) it.put("window", 8) } }
        assertSame(TextResult.Uncertain, changed.execute())
        assertTrue(changed.actions.isEmpty())
        val denied = Phone().apply { plan = "tap \"Details\""; safe = "UNKNOWN" }
        assertSame(TextResult.Blocked, denied.execute())
        assertTrue(denied.actions.isEmpty())
    }

    @Test fun aDelegatedTaskIsShownTheFormOfAnAnswerButNothingItMayNotDo() {
        fun shown(literal: Boolean): List<Pair<String, String>> {
            val view = JSONObject().put("app", "Notes").put("elements", JSONArray()).put("texts", JSONArray()).put("keyboard", "HIDDEN")
            val all = conversation(listOf("Notes"), view, emptyList(), "Where is the meeting?", "synthetic", literal)
            return (1 until all.length() - 1 step 2).map {
                assertEquals("assistant", all.getJSONObject(it + 1).getString("role"))
                all.getJSONObject(it).get("content").toString() to all.getJSONObject(it + 1).getString("content")
            }
        }
        val spoken = shown(false)
        val literal = shown(true)
        assertTrue(literal.any { it.second.startsWith("tap ") } && literal.any { it.second.startsWith("say ") } && literal.any { it.second == "done" })
        assertEquals(literal, spoken.filter { it in literal })
        for ((_, reply) in literal) assertTrue(reply, Regex("(?:tap \"[^\"]+\"(?:#\\d+)?|scroll down|back|done|say .+)").matches(reply))
        assertTrue(spoken.any { "dial " in it.second })
    }

    @Test fun theTaskWaitsWhileHeLooksAtAnotherAppAndGoesOnWhereItWas() {
        for (app in listOf("example.caller", "example.owner", SYSTEM_UI, "example.launcher")) {
            val phone = Phone("Open details").apply {
                plan = "tap \"Details\""
                onInput = { plan = "done" }
                leaves(app, 20_000)
            }
            val result = phone.execute()
            assertSame(app, TextResult.Verified, result)
            assertEquals(app, listOf("tap"), phone.actions)
            assertEquals(app, listOf("Notes", null), phone.paused)
            assertTrue(phone.work.finish(phone.wish.revision, result))
            assertEquals(app, listOf("ready", 1, TextResult.Verified), phone.owner.events)
        }
    }

    @Test fun whatWasDoneBeforeHeLeftIsStillDoneAfterwards() {
        val phone = Phone("Open details").apply {
            plan = "tap \"Details\""
            onInput = { plan = "done"; facts = "Meeting at two"; leaves("example.caller", 20_000) }
        }
        assertSame(TextResult.Verified, phone.execute())
        assertEquals(listOf("tap"), phone.actions)
        assertEquals(3, phone.plans.size)
        assertTrue(phone.plans[2], "tap \"Details\" -> done" in phone.plans[2])
        assertFalse(phone.plans[2], "when his request was still" in phone.plans[2])
    }

    @Test fun theFirstLookWaitsUntilTheScreenStandsStill() {
        val phone = Phone("Show the meeting").apply {
            plan = "done"
            over = ""
            onNap = { over = if (clock < 10_400 || clock in 10_800..11_200) "" else null }
            onView = { if (serial == 1) assertTrue("$clock", clock in 12_200..12_400) }
        }
        assertSame(TextResult.Verified, phone.execute())
        assertTrue(phone.paused.isEmpty())
        val never = Phone("Show the meeting").apply { over = "" }
        assertSame(TextResult.Blocked, never.execute())
        assertEquals(0, never.serial)
        assertTrue(never.clock in 15_000..15_100)
    }

    @Test fun nothingIsPressedWhileHeIsAwayAndItEndsWhenHeStaysAway() {
        val gone = Phone("Open details").apply { plan = "tap \"Details\""; leaves("example.caller", 1_000_000) }
        val began = gone.clock
        assertSame(TextResult.Blocked, gone.execute())
        assertTrue(gone.actions.isEmpty())
        assertTrue(gone.clock - began in 121_000..122_000)
        for (stop in listOf<Phone.() -> Unit>({ work.pause(owner) }, { work.cancel(owner) }, { work.close() })) {
            val phone = Phone("Open details").apply {
                plan = "tap \"Details\""
                leaves("example.caller", 20_000)
                onNap = { if (over != null) stop() }
            }
            phone.execute()
            assertTrue(phone.actions.isEmpty())
            assertTrue(phone.clock <= 11_200)
        }
    }

    @Test fun theHomeScreenRightAfterAnInputIsHisLeaving() {
        val phone = Phone("Open details").apply {
            plan = "tap \"Details\""
            onInput = {
                plan = "done"
                onPlan = {
                    val back = clock + 20_000
                    pkg = "example.launcher"
                    movedAt = clock + 500
                    onPlan = {}
                    onNap = { if (clock >= back) pkg = "example.notes" }
                }
            }
        }
        assertSame(TextResult.Verified, phone.execute())
        assertEquals(listOf("Notes", null), phone.paused)
        assertEquals(listOf("tap"), phone.actions)
    }

    @Test fun aPromptIsNotTakenForHisLeaving() {
        for (prompt in listOf("", "com.android.permissioncontroller", "com.android.settings")) {
            val phone = Phone("Open details").apply { plan = "tap \"Details\""; leaves(prompt, 1_000_000) }
            assertSame(prompt, TextResult.Blocked, phone.execute())
            assertTrue(phone.clock <= 13_000)
            assertTrue(prompt, phone.paused.isEmpty() && phone.actions.isEmpty())
        }
    }

    @Test fun anInputThatHeCoveredIsLookedAtWhenHeIsBackAndNeverSentAgain() {
        for ((next, away, result) in listOf(
            Triple("done", 20_000L, TextResult.Verified), Triple("tap \"Details\"", 20_000L, TextResult.Uncertain), Triple("done", 1_000_000L, TextResult.Uncertain))) {
            val phone = Phone("Open details").apply {
                plan = "tap \"Details\""
                onInput = {
                    val back = clock + away
                    plan = next
                    over = "example.caller"
                    onView = { it.put("unseen", "no matching frame") }
                    onNap = { if (clock >= back) { over = null; onView = {} } }
                }
            }
            assertSame("$next $away", result, phone.execute())
            assertEquals(listOf("tap"), phone.actions)
            if (away < 120_000) assertTrue(phone.plans[1], "could not be read right after it" in phone.plans[1])
        }
    }

    @Test fun anAppThatTheTaskOpenedSlowlyIsNotTakenForHisLeaving() {
        for ((after, own) in listOf(1_000L to true, 9_000L to false)) {
            val phone = Phone("Open details").apply {
                plan = "tap \"Details\""
                onInput = {
                    plan = "done"
                    onPlan = { pkg = "example.maps"; movedAt = clock + after; onPlan = {} }
                }
            }
            assertSame(if (own) TextResult.Verified else TextResult.Blocked, phone.execute())
            assertEquals(if (own) emptyList<String>() else listOf("Notes"), phone.paused)
            assertEquals(listOf("tap"), phone.actions)
        }
    }

    @Test fun maskedPixelsCannotBeRescuedByLabelsKeyboardOrCursor() {
        assertFalse(visibleContent(120, 240) { _, _ -> 0 })
        assertFalse(visibleContent(120, 240) { _, _ -> -1 })
        assertFalse(visibleContent(120, 240) { x, y -> if (y < 18 || y >= 120 || x in 55..65 && y in 72..80) -1 else 0 })
        assertTrue(visibleContent(120, 240) { x, _ -> if (x < 60) 0 else -1 })
        val masked = Phone().apply { frameReadable = false }
        assertSame(TextResult.Blocked, masked.execute())
        assertTrue(masked.plans.isEmpty())
    }

    @Test fun refuseUnreadableAndSensitiveScreensBeforePlanning() {
        val cases = listOf<Phone.() -> Unit>(
            { readable = false }, { pkg = "example.owner" }, { pkg = "com.android.permissioncontroller" },
            { facts = "Verification code" }, { onView = { it.put("incomplete", true) } },
            { onView = { it.put("truncated", true) } }, { onView = { it.put("image", "") } },
            { onView = { it.put("texts", JSONArray()).put("elements", JSONArray()) } }
        )
        for (change in cases) {
            val phone = Phone().apply(change)
            assertSame(TextResult.Blocked, phone.execute())
            assertTrue(phone.plans.isEmpty())
        }
        assertSame(TextResult.Blocked, textAnswer("OTP"))
        assertSame(TextResult.Blocked, textAnswer("123 456"))
        assertSame(TextResult.Uncertain, textAnswer("x\u0000"))
        assertSame(TextResult.Uncertain, textAnswer("글".repeat(1601)))
    }

    @Test fun openOnlyBindsExactLauncherAndRequiresLivePackage() {
        val opened = Phone("Open Notes").apply { route = "APP Notes" }
        assertSame(TextResult.Verified, opened.execute())
        assertEquals(listOf("example.notes/Main"), opened.actions)
        assertEquals(listOf("action"), opened.checks)
        val other = Phone("Open Notes").apply { route = "APP Notes"; pkg = "example.other" }
        assertSame(TextResult.Uncertain, other.execute())
        assertEquals(opened.actions, other.actions)
        for (name in listOf("Noots", "Owner", "Other")) {
            val missing = Phone("Open $name").apply { route = "APP $name" }
            assertSame(TextResult.Uncertain, missing.execute())
            assertTrue(missing.actions.isEmpty())
        }
    }
}

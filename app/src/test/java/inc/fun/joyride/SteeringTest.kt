package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.VoiceInterrupted
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class SteeringTest {
    private val steering = Steering()

    /** What he says is understood as soon as the agent waits for it. */
    private val settle = { if (steering.held) steering.release() }

    /** Elements as `role|name`. */
    private fun view(vararg elements: String) = JSONObject()
        .put("look", 1).put("app", "노트").put("package", "app.note").put("image", "x").put("repainted", false).put("texts", JSONArray())
        .put("elements", JSONArray(elements.map { it.split("|") }.map { (role, name) ->
            JSONObject().put("role", role).put("label", name).put("head", name).put("state", "").put("x", 1).put("y", 2) }))

    /** Tells what is said to the owner by its name. */
    private fun agent(screen: () -> JSONObject, act: (List<Int>) -> JSONObject, model: (JSONArray) -> String) =
        Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> act(order.list("steps").map { it.getInt("id") })
            else -> screen()
        } }, { messages, _ -> if (messages.system().startsWith("Decide what the owner wants")) "TASK" else model(messages) },
            phrase = { it.told.name }).steer(steering)

    private fun JSONArray.system() = getJSONObject(0).optString("content")
    private fun JSONArray.verifying() = system().startsWith("Independently check")
    private fun JSONArray.scoping() = system().startsWith("Read how the owner's new turns affect")
    private fun JSONArray.leftovers() = system().startsWith("A phone assistant was at work on a request when")
    private fun JSONArray.prompt() = getJSONObject(length() - 1).getJSONArray("content").getJSONObject(1).getString("text")

    @Test fun holdsNestAndOnlyRefreshBindsAgain() {
        val ticket = steering.ticket
        val calls = steering.calls
        assertTrue(ticket.valid())
        steering.hold()
        steering.hold()
        assertFalse(ticket.valid())
        assertTrue(calls.cancelled)
        assertFalse(steering.refresh())
        steering.release()
        assertTrue(steering.held)
        assertFalse(steering.refresh())
        steering.release()
        // Reading them renews nothing.
        assertSame(ticket, steering.ticket)
        assertSame(calls, steering.calls)
        assertTrue(steering.refresh())
        assertTrue(steering.ticket.valid())
        assertFalse(steering.calls.cancelled)
        assertFalse(ticket.valid())
        steering.stop()
        steering.release()
        assertTrue(steering.stopped)
        assertFalse(steering.refresh())
        assertFalse(steering.ticket.valid())
        assertTrue(steering.calls.cancelled)
    }

    @Test fun aSuccessReadBeforeHeSpokeIsCheckedAgainOnAFreshLook() {
        var presses = 0
        var checks = 0
        var looks = 0
        val agent = agent({ looks++; view("button|시작", "item|상태 $presses") }, { presses++; view("button|시작", "item|상태 $presses").put("did", 1) }) { m ->
            when {
                m.verifying() -> {
                    if (++checks == 1) steering.hold()
                    "VERIFIED"
                }
                presses == 0 -> "tap \"시작\""
                else -> "done"
            }
        }
        assertNull(agent.run(Asked("시작해 줘"), settle))
        assertEquals(1, presses)
        assertEquals(2, checks)
        // The first screen, and the one after he spoke.
        assertEquals(2, looks)
    }

    @Test fun aFailureFromBeforeHeSpokeIsNotReported() {
        var plans = 0
        val agent = agent({ view("button|시작") }, { error("Nothing to press") }) { m ->
            when {
                m.verifying() -> "VERIFIED"
                ++plans == 1 -> { steering.hold(); throw ServerFailure("offline") }
                else -> "done"
            }
        }
        assertNull(agent.run(Asked("시작해 줘"), settle))
        assertEquals(2, plans)
    }

    @Test fun aCorrectionWakesABlockedCheckInTheSameRun() {
        val verifying = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val understood = CountDownLatch(1)
        val pressed = mutableListOf<Int>()
        val checked = mutableListOf<String>()
        fun screen() = view("button|시작", "button|기록", "item|상태 ${pressed.size}")
        val agent = agent({ screen() }, { ids -> pressed += ids; screen().put("did", ids.size) }) { m ->
            when {
                m.verifying() -> {
                    val calls = steering.calls
                    checked += m.prompt()
                    if (checked.size == 1) {
                        verifying.countDown()
                        assertTrue(cancelled.await(5, TimeUnit.SECONDS))
                        assertTrue(calls.cancelled)
                        throw VoiceInterrupted()
                    }
                    "VERIFIED"
                }
                m.scoping() -> "KEEP"
                m.leftovers() -> "NONE"
                pressed.isEmpty() -> "tap \"시작\""
                pressed.size == 1 && "Request: 기록 열어 줘" in m.prompt() -> "tap \"기록\""
                else -> "done"
            }
        }
        val wish = Asked("시작해 줘")
        val running = FutureTask<String?> { agent.run(wish) { if (steering.held) assertTrue(understood.await(5, TimeUnit.SECONDS)) } }
        Thread(running).apply { isDaemon = true }.start()
        assertTrue(verifying.await(5, TimeUnit.SECONDS))
        steering.hold()
        cancelled.countDown()
        wish.change("아니 기록", "기록 열어 줘")
        steering.release()
        understood.countDown()
        assertNull(running.get(5, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2), pressed)
        assertTrue("Request: 기록 열어 줘" in checked.last())
    }

    @Test fun aCorrectionInterruptedWhileItIsPreparedIsStillTakenOnWhole() {
        val pressed = mutableListOf<Int>()
        var asked = 0
        var corrected = ""
        val wish = Asked("A 열어 줘")
        fun screen() = view("button|A", "button|B", "item|상태 ${pressed.size}")
        val agent = agent({ screen() }, { ids -> pressed += ids; screen().put("did", ids.size) }) { m ->
            when {
                m.verifying() -> "VERIFIED"
                m.scoping() -> "KEEP"
                m.leftovers() -> {
                    if (++asked == 1) steering.hold()
                    "A 표시"
                }
                pressed.isEmpty() -> "tap \"A\""
                pressed.size == 1 && wish.said.size == 1 -> {
                    steering.hold()
                    wish.change("아니 B", "B 열어 줘")
                    "done"
                }
                pressed.size == 1 -> { corrected = m.prompt(); "tap \"B\"" }
                else -> "done"
            }
        }
        assertNull(agent.run(wish, settle))
        assertEquals(2, asked)
        assertEquals(listOf(1, 2), pressed)
        assertTrue("Request: B 열어 줘\n(Made for his old request and not wanted any more: A 표시." in corrected)
        assertTrue("1. (when his request was still: A 열어 줘) tap \"A\" -> done" in corrected)
        assertFalse("2. (when his request was still" in corrected)
    }

    @Test fun aPartlyDeliveredBatchGoesOnWithoutPressingTwice() {
        val pressed = mutableListOf<Int>()
        var resumed = ""
        fun screen() = view("button|1", "button|2", "button|3", "item|입력 ${pressed.size}")
        val agent = agent({ screen() }, { ids ->
            if (pressed.isEmpty()) {
                steering.hold()
                pressed += ids.first()
                screen().put("did", 1).put("held", true)
            } else {
                pressed += ids
                screen().put("did", ids.size)
            }
        }) { m ->
            when {
                m.verifying() -> "VERIFIED"
                pressed.isEmpty() -> "tap \"1\" \"2\" \"3\""
                pressed.size == 1 -> { resumed = m.prompt(); "tap \"2\" \"3\"" }
                else -> "done"
            }
        }
        val wish = Asked("123 눌러 줘")
        assertNull(agent.run(wish, settle))
        assertEquals(listOf(1, 2, 3), pressed)
        assertTrue("1. tap \"1\" -> done" in resumed)
        // A sound right at the end does not keep a late change from being told.
        steering.hold()
        steering.release()
        wish.change("아니 다르게", "다르게 해 줘")
        assertEquals(Agent.Finish("ASK_AGAIN_HERE", restate = true), agent.finish(wish.revision, null))
    }

    @Test fun whatReachedNothingWhileHeSpokeCostsNothing() {
        var attempts = 0
        var pressed = false
        val agent = agent({ view("button|시작", "item|상태 $pressed") }, {
            // More often than any failure is put up with.
            if (++attempts <= 6) {
                steering.hold()
                JSONObject().put("did", 0).put("held", true)
            } else {
                pressed = true
                view("button|시작", "item|상태 $pressed").put("did", 1)
            }
        }) { m -> if (m.verifying()) "VERIFIED" else if (pressed) "done" else "tap \"시작\"" }
        assertNull(agent.run(Asked("시작해 줘"), settle))
        assertEquals(7, attempts)
    }

    @Test fun noiseBeforeAPreciseEditDoesNotEndTheRequest() {
        var attempts = 0
        var edited = false
        val agent = agent({ view("input|메모") }, {
            if (++attempts == 1) {
                steering.hold()
                JSONObject().put("did", 0).put("held", true)
            } else {
                edited = true
                view("input|메모").put("did", 1).put("checked", "done, the text was added")
            }
        }) { m -> if (m.verifying()) "VERIFIED" else if (edited) "done" else "append \"메모\" \"x\"" }
        assertNull(agent.run(Asked("메모에 x 붙여 줘"), settle))
        assertEquals(2, attempts)
    }

    @Test fun anEditThatWasCutOffUnreadIsNotMadeAgain() {
        var deliveries = 0
        val agent = agent({ view("input|메모") }, {
            deliveries++
            steering.hold()
            JSONObject().put("did", 1).put("held", true).put("unseen", "cut off")
        }) { "append \"메모\" \"x\"" }
        assertEquals("RESULT_UNCONFIRMED", agent.run(Asked("메모에 x 붙여 줘"), settle))
        assertEquals(1, deliveries)
    }

    /** Waits for [thread] to block without a time limit, which a polling sleep never does. */
    private fun awaitParked(thread: Thread) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.WAITING) {
            assertTrue("Not waiting for a signal", System.nanoTime() < until)
            Thread.yield()
        }
    }

    @Test fun aCheckOfACorrectedTapThatHeSpokeOverIsMadeAgainWithoutPressing() {
        val verifying = CountDownLatch(1)
        val spoken = CountDownLatch(1)
        var look = 0
        var taps = 0
        val checkedAt = mutableListOf<Int>()
        fun button(name: String) = flowElement("button", name).put("beside", "").put("doubt", "")
        fun screen(): JSONObject {
            val view = flowScreen(button("모양"), button("색상")).put("windows", JSONArray().put(7)).put("look", ++look)
            return if (taps == 0) view.put("image", "YmVmb3Jl")
                else view.put("image", "YWZ0ZXI=").put("texts", JSONArray().put("색상 선택"))
        }
        val agent = Agent({ order -> when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> { taps++; screen().put("did", 1) }
            else -> screen()
        } }, { messages, _ -> when {
            // The reading of the button's name from the picture.
            messages.length() == 1 -> "색상"
            messages.system().startsWith("Decide what the owner wants") -> "TASK"
            messages.system().startsWith("You operate") -> "tap \"색상\""
            messages.verifying() -> {
                checkedAt += look
                if (checkedAt.size == 1) {
                    verifying.countDown()
                    assertTrue(spoken.await(5, TimeUnit.SECONDS))
                    "VERIFIED"
                } else "MORE"
            }
            else -> error("Unexpected model request")
        } }, phrase = { it.told.name }).steer(steering)
        val running = FutureTask<String?> { agent.run(Asked("색쌍 버튼 눌러 줘", "색쌍 버튼 눌러 줘")) }
        val worker = Thread(running).apply { isDaemon = true; start() }
        assertTrue(verifying.await(5, TimeUnit.SECONDS))
        steering.hold()
        spoken.countDown()
        awaitParked(worker)
        steering.release()
        // The success read before he spoke counts for nothing.
        assertEquals("PRESS_UNCONFIRMED", running.get(5, TimeUnit.SECONDS))
        assertEquals(1, taps)
        assertEquals(2, checkedAt.size)
        assertTrue(checkedAt[1] > checkedAt[0])
    }

    @Test fun aCorrectionHeardAfterAHeldPartOfABatchKeepsWhatWasPressed() {
        val pressed = mutableListOf<Int>()
        var corrected = ""
        val wish = Asked("123 눌러 줘")
        fun screen() = view("button|1", "button|2", "button|3", "item|입력 ${pressed.size}")
        val agent = agent({ screen() }, { ids ->
            if (pressed.isEmpty()) {
                steering.hold()
                pressed += ids.take(2)
                screen().put("did", 2).put("held", true)
            } else {
                pressed += ids
                screen().put("did", ids.size)
            }
        }) { m ->
            when {
                m.verifying() -> "VERIFIED"
                m.scoping() -> "KEEP"
                m.leftovers() -> "NONE"
                pressed.isEmpty() -> "tap \"1\" \"2\" \"3\""
                pressed.size == 2 -> { corrected = m.prompt(); "tap \"3\"" }
                else -> "done"
            }
        }
        // The new wording arrives where the run next looks for it, after part of the batch was pressed.
        assertNull(agent.run(wish) {
            if (steering.held) {
                wish.change("아니 천천히", "123 천천히 눌러 줘")
                steering.release()
            }
        })
        assertEquals(listOf(1, 2, 3), pressed)
        assertTrue("(when his request was still: 123 눌러 줘) tap \"1\" ; tap \"2\" -> done" in corrected)
    }

    @Test fun aStopWakesAWaitingWorker() {
        var settles = 0
        val agent = agent({ view("button|시작") }, { error("Pressed after the stop") }) { error("Asked while he was speaking") }
        steering.hold()
        val running = FutureTask<String?> { agent.run(Asked("시작해 줘")) { settles++ } }
        val worker = Thread(running).apply { isDaemon = true; start() }
        awaitParked(worker)
        steering.stop()
        val failure = assertThrows(ExecutionException::class.java) { running.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is CancellationException)
        assertEquals(1, settles)
    }

    @Test fun aStopEndsTheRunBeforeAnyInput() {
        val agent = agent({ view("button|시작") }, { error("Pressed after the stop") }) {
            steering.stop()
            "tap \"시작\""
        }
        assertThrows(CancellationException::class.java) { agent.run(Asked("시작해 줘"), settle) }
    }
}

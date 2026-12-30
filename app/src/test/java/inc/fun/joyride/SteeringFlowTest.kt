package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall
import inc.`fun`.joyride.VoiceInterrupted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

private const val DEADLINE = 5_000L

/** A request steered while it waits for the model or presses: the real Agent and Steering, a made-up model and phone. */
class SteeringFlowTest {
    private val workers = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val cleanups = mutableListOf<() -> Unit>()

    @After fun releaseEverything() {
        cleanups.forEach { it() }
        workers.shutdownNow()
    }

    /** Three switches. A press that is delivered twice turns one off again. */
    private class Phone {
        val names = listOf("알파", "베타", "감마")
        val pressed: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        private var looks = 0

        fun on(name: String) = synchronized(pressed) { pressed.count { it == name } % 2 == 1 }

        @Synchronized fun screen(): JSONObject = JSONObject().put("look", ++looks).put("app", "시험").put("package", "app.test")
            .put("image", "x").put("repainted", false).put("texts", JSONArray())
            .put("elements", JSONArray(names.mapIndexed { i, name ->
                JSONObject().put("role", "switch").put("label", name).put("head", name).put("state", if (on(name)) "on" else "off")
                    .put("x", 500).put("y", 200 * (i + 1))
            }))
    }

    private inner class Work(val phone: Phone, words: String) {
        val wish = Asked(words)
        val steering = Steering()
        private val listening = Listening()
        private var held = 0
        private var calls = 0
        /** Called inside a model request with its call group; null goes on to the ordinary answer. */
        var planning: (VoiceCall) -> String? = { null }
        var checking: (VoiceCall) -> Unit = {}
        var delivered: (String) -> Unit = {}

        init {
            cleanups += {
                steering.stop()
                while (close()) Unit
            }
        }

        /** What the session does on the first sound of speech. */
        fun onset() {
            synchronized(this) { held++ }
            listening.hold()
            steering.hold()
        }

        fun over() {
            steering.release()
            assertTrue(close())
        }

        @Synchronized private fun close(): Boolean {
            if (held == 0) return false
            held--
            listening.release()
            return true
        }

        fun start(): Future<String?> = workers.submit(Callable<String?> {
            Agent(::hands, ::model, phrase = { "안내" }).steer(steering).run(wish, ::settle)
        })

        private fun settle() {
            runBlocking { withTimeout(DEADLINE) { listening.settled() } }
            if (steering.stopped) throw CancellationException("stopped")
        }

        private fun hands(order: JSONObject): JSONObject = when (order.getString("op")) {
            "apps" -> JSONObject().put("apps", JSONArray())
            "act" -> act(order.getJSONArray("steps"))
            else -> phone.screen()
        }

        /** Like the guarded Hands: each unit needs the ticket of this attempt to be still good. */
        private fun act(steps: JSONArray): JSONObject {
            val ticket = steering.ticket
            var did = 0
            while (did < steps.length() && ticket.valid()) {
                val name = phone.names[steps.getJSONObject(did).getInt("id") - 1]
                phone.pressed += name
                did++
                delivered(name)
            }
            val after = if (did > 0) phone.screen() else JSONObject()
            if (did < steps.length()) after.put("held", true)
            return after.put("did", did)
        }

        /** Wants on whatever switches the request in this very message names. */
        private fun model(messages: JSONArray, think: Boolean): String {
            if (++calls > 40) throw AssertionError("The request does not come to an end")
            val group = steering.calls
            // The native transport refuses a group that was cancelled.
            if (group.cancelled) throw VoiceInterrupted()
            val system = messages.getJSONObject(0).optString("content")
            val last = messages.getJSONObject(messages.length() - 1)
            val data = last.optString("content")
            fun wanted(): List<String> {
                val content = last.getJSONArray("content")
                val request = content.getJSONObject(content.length() - 1).getString("text")
                    .substringAfter("\nRequest: ").substringBefore("\nNext step:")
                return phone.names.filter { it in request }
            }
            return when {
                system.startsWith("Decide what") -> "TASK"
                system.startsWith("Independently check") -> {
                    checking(group)
                    if (phone.names.filter(phone::on) == wanted()) "VERIFIED" else "MORE"
                }
                system.startsWith("Read how the owner's") -> "KEEP"
                data.startsWith("Old request:") -> "NONE"
                "Before the earlier press:" in data -> "SAME"
                "\nPressed: " in data -> "MORE"
                else -> planning(group) ?: wanted().filterNot(phone::on).let { missing ->
                    if (missing.isEmpty()) "done" else "tap " + missing.joinToString(" ") { "\"$it\"" }
                }
            }
        }
    }

    private fun CountDownLatch.reached(what: String) = assertTrue(what, await(DEADLINE, TimeUnit.MILLISECONDS))

    private fun Future<String?>.outcome(): String? = get(DEADLINE, TimeUnit.MILLISECONDS)

    private fun untilCancelled(calls: VoiceCall) {
        val end = System.nanoTime() + DEADLINE * 1_000_000
        while (!calls.cancelled) {
            if (System.nanoTime() > end) throw AssertionError("The old call was not cancelled")
            Thread.sleep(2)
        }
    }

    @Test fun aStalledResultCheckGivesWayToTheRevisedRequestWithoutPressingAgain() {
        val work = Work(Phone(), "알파 켜 줘")
        val checking = CountDownLatch(1)
        val abandoned = CountDownLatch(1)
        var first = true
        work.checking = { calls ->
            if (first) {
                first = false
                checking.countDown()
                untilCancelled(calls)
                abandoned.countDown()
                throw VoiceInterrupted()
            }
        }
        val running = work.start()
        checking.reached("the first result check")
        work.onset()
        // Nothing has been understood yet: the sound of speech alone frees the stalled check.
        abandoned.reached("the old check is left while he is still speaking")
        assertEquals(listOf("알파"), work.phone.pressed.toList())
        work.wish.change("베타도 켜 줘", "알파와 베타 켜 줘")
        work.over()
        assertNull(running.outcome())
        assertEquals(listOf("알파", "베타"), work.phone.pressed.toList())
    }

    @Test fun noiseDuringAPlanDiscardsItsDecisionAndKeepsTheRequest() {
        // The old call either fails as cancelled, or its reply had already arrived and is returned late.
        for (late in listOf(false, true)) {
            val work = Work(Phone(), "알파 켜 줘")
            val planning = CountDownLatch(1)
            val answer = CountDownLatch(1)
            var first = true
            work.planning = { calls ->
                if (!first) null else {
                    first = false
                    planning.countDown()
                    untilCancelled(calls)
                    answer.reached("the noise is over")
                    if (!late) throw VoiceInterrupted()
                    "tap \"베타\""
                }
            }
            val running = work.start()
            planning.reached("the first plan")
            work.onset()
            work.over()
            answer.countDown()
            assertNull("late=$late", running.outcome())
            assertEquals("late=$late", listOf("알파"), work.phone.pressed.toList())
        }
    }

    @Test fun speechInTheMiddleOfABatchKeepsTheDeliveredPressAndRethinksTheRest() {
        for ((revised, expected) in listOf(null to listOf("알파", "베타"), "알파와 감마만 켜 줘" to listOf("알파", "감마"))) {
            val work = Work(Phone(), "알파와 베타 켜 줘")
            val heard = CountDownLatch(1)
            var first = true
            work.delivered = {
                if (first) {
                    first = false
                    work.onset()
                    heard.countDown()
                }
            }
            val running = work.start()
            heard.reached("speech after the first press")
            if (revised != null) work.wish.change("베타 말고 감마", revised)
            work.over()
            assertNull(running.outcome())
            assertEquals(expected, work.phone.pressed.toList())
        }
    }

    @Test fun stopOrReplacementWhileACallHangsLetsNothingOldThrough() {
        for (replaced in listOf(false, true)) {
            val phone = Phone()
            val old = Work(phone, "베타 켜 줘")
            val planning = CountDownLatch(1)
            val answer = CountDownLatch(1)
            var group: VoiceCall? = null
            var first = true
            old.planning = { calls ->
                if (!first) null else {
                    first = false
                    group = calls
                    planning.countDown()
                    // Deaf to cancellation until the test lets go.
                    answer.reached("the old reply is released")
                    "tap \"베타\""
                }
            }
            val running = old.start()
            planning.reached("the old plan")
            old.onset()
            old.steering.stop()
            assertTrue(group!!.cancelled)
            old.over()
            assertTrue(old.steering.stopped)
            assertFalse(old.steering.ticket.valid())
            // The request that takes its place does not wait for the old call.
            if (replaced) assertNull(Work(phone, "알파 켜 줘").start().outcome())
            answer.countDown()
            // It may end by throwing, but never with something to tell him.
            val said = try {
                running.outcome()
            } catch (e: ExecutionException) {
                assertTrue("${e.cause}", e.cause is CancellationException)
                null
            }
            assertNull(said)
            assertEquals(if (replaced) listOf("알파") else emptyList<String>(), phone.pressed.toList())
        }
    }
}

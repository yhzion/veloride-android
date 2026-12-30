package inc.`fun`.joyride.skydive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DispatchGateTest {
    private val pool = Executors.newCachedThreadPool()
    /** Stands for the main thread's queue: nothing in it runs until a test runs it. */
    private val queue = LinkedBlockingQueue<Runnable>()

    @After fun close() { pool.shutdownNow() }

    private fun handOff(ticket: DispatchGate.Ticket, effect: () -> Unit): Future<Boolean> =
        pool.submit(Callable { ticket.handOff({ queue.put(it) }, { effect() }) })

    private fun queued(): Runnable = checkNotNull(queue.poll(5, TimeUnit.SECONDS)) { "nothing was queued" }

    private fun CountDownLatch.arrive() = assertTrue(await(5, TimeUnit.SECONDS))

    @Test fun `a hold refuses an earlier ticket, also after its release`() {
        val gate = DispatchGate()
        val old = gate.ticket()
        assertTrue(old.valid())
        assertTrue(old.grant())

        gate.hold()
        val during = gate.ticket()
        assertFalse(old.valid())
        assertFalse(old.grant())
        assertFalse(during.valid())

        gate.release()
        assertFalse(old.valid())
        assertFalse(old.grant())
        assertFalse(during.grant())
        assertTrue(gate.ticket().grant())
    }

    @Test fun `nested holds need as many releases`() {
        val gate = DispatchGate()
        val old = gate.ticket()
        gate.hold()
        gate.hold()
        gate.release()
        assertFalse(gate.ticket().valid())
        gate.release()
        assertTrue(gate.ticket().valid())
        assertFalse(old.valid())

        // A release too many must not cancel out the next hold.
        gate.release()
        gate.hold()
        assertFalse(gate.ticket().valid())
    }

    @Test fun `stop is terminal`() {
        val gate = DispatchGate()
        val old = gate.ticket()
        gate.hold()
        gate.stop()
        gate.release()
        assertFalse(old.grant())
        assertFalse(gate.ticket().valid())
        assertFalse(gate.ticket().grant())
    }

    @Test fun `every unit needs a grant of its own`() {
        val gate = DispatchGate()
        val ticket = gate.ticket()
        var sent = 0
        for (unit in 1..3) {
            if (!ticket.grant()) break
            sent++
            if (unit == 1) {
                gate.hold()
                gate.release()
            }
        }
        assertEquals(1, sent)
    }

    @Test fun `a queued effect is refused by each change that comes before its turn`() {
        val changes = listOf<(DispatchGate) -> Unit>(
            { it.hold() },
            // The hold is over again before the stale callback gets its turn.
            { it.hold(); it.release() },
            { it.stop() },
        )
        for (change in changes) {
            val gate = DispatchGate()
            val sent = AtomicInteger()
            val result = handOff(gate.ticket()) { sent.incrementAndGet() }
            val callback = queued()
            change(gate)
            callback.run()
            assertFalse(result.get(5, TimeUnit.SECONDS))
            assertEquals(0, sent.get())
        }
    }

    @Test fun `a hold ends the wait for a stalled queue, and the effect never runs`() {
        val gate = DispatchGate()
        val sent = AtomicInteger()
        val result = handOff(gate.ticket()) { sent.incrementAndGet() }
        val callback = queued()
        gate.hold()
        assertFalse(result.get(5, TimeUnit.SECONDS))
        gate.release()
        callback.run()
        assertEquals(0, sent.get())
    }

    @Test fun `an effect that won its grant is retained, and later ones are refused`() {
        val changes = listOf<(DispatchGate) -> Unit>({ it.hold() }, { it.hold(); it.release() }, { it.stop() })
        for (change in changes) {
            val gate = DispatchGate()
            val ticket = gate.ticket()
            val sent = AtomicInteger()
            val granted = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val result = handOff(ticket) {
                granted.countDown()
                finish.arrive()
                sent.incrementAndGet()
            }
            val callback = queued()
            val running = pool.submit(callback)
            granted.arrive()
            // The change returns although the effect is still under way.
            change(gate)
            // The wait does not give up what may already be on the phone.
            assertThrows(TimeoutException::class.java) { result.get(50, TimeUnit.MILLISECONDS) }
            finish.countDown()
            running.get(5, TimeUnit.SECONDS)
            assertTrue(result.get(5, TimeUnit.SECONDS))
            callback.run()
            assertEquals(1, sent.get())
            assertFalse(ticket.grant())
        }
    }

    @Test fun `a throwing effect fails its caller, not the queue, and never runs twice`() {
        val boom = IllegalArgumentException("boom")
        val sent = AtomicInteger()
        val effect = Runnable {
            sent.incrementAndGet()
            throw boom
        }
        val ticket = DispatchGate().ticket()
        val calls = listOf<() -> Unit>(
            { ticket.handOff({ queue.put(it) }, effect) },
            { DispatchGate.runOn({ queue.put(it) }, effect) },
        )
        for ((index, call) in calls.withIndex()) {
            val result = pool.submit(Callable { call() })
            val callback = queued()
            // Would throw here if the failure leaked to the queue's thread.
            callback.run()
            callback.run()
            val failure = assertThrows(ExecutionException::class.java) { result.get(5, TimeUnit.SECONDS) }.cause
            assertTrue(failure is IllegalStateException)
            assertSame(boom, failure?.cause)
            assertEquals(index + 1, sent.get())
        }
    }

    @Test fun `a post that is not taken fails at once, and its effect never runs`() {
        val sent = AtomicInteger()
        val effect = Runnable { sent.incrementAndGet() }
        val rejecting = DispatchGate.posting { false }
        assertThrows(RejectedExecutionException::class.java) { DispatchGate().ticket().handOff(rejecting, effect) }
        assertThrows(RejectedExecutionException::class.java) { DispatchGate.runOn(rejecting, effect) }
        assertEquals(0, sent.get())
    }

    @Test fun `no grant is won after a hold on another thread has returned`() {
        repeat(200) {
            val gate = DispatchGate()
            val ticket = gate.ticket()
            val held = AtomicBoolean()
            val late = AtomicBoolean()
            val started = CountDownLatch(1)
            val granting = pool.submit(Runnable {
                while (true) {
                    val after = held.get()
                    if (!ticket.grant()) break
                    if (after) {
                        late.set(true)
                        break
                    }
                    started.countDown()
                }
            })
            started.arrive()
            gate.hold()
            held.set(true)
            granting.get(5, TimeUnit.SECONDS)
            assertFalse(late.get())
        }
    }
}

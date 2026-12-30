package inc.`fun`.joyride

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicLong

class VoiceCallTest {
    /** Stands for the native node: hands out handles and notes what is done with them. */
    private class Node {
        private val last = AtomicLong()
        val aborted: MutableList<Long> = Collections.synchronizedList(mutableListOf<Long>())
        val released: MutableList<Long> = Collections.synchronizedList(mutableListOf<Long>())

        /** A request as [ModelServer] makes it, without a trace. */
        fun request(calls: VoiceCall, send: (Long) -> ByteArray) = calls.guard {
            exchange("http://server.invalid", "", null, 1, null) { _, _, _, _ ->
                calls.request(last::incrementAndGet, { aborted.add(it) }, { released.add(it) }, send)
            }
        }
    }

    /** A request under way, which answers once [answer] is opened. */
    private class Running(node: Node, calls: VoiceCall) {
        private val entered = CountDownLatch(1)
        val answer = CountDownLatch(1)
        /** The bytes that came back, or what was thrown. */
        private val task = FutureTask<Any> {
            try {
                node.request(calls) {
                    entered.countDown()
                    assertTrue(answer.await(5, SECONDS))
                    byteArrayOf(0, 0, 0, 0)
                }
            } catch (e: Exception) {
                e
            }
        }

        init {
            Thread(task).start()
            assertTrue(entered.await(5, SECONDS))
        }

        val done get() = task.isDone
        fun result() = task.get(5, SECONDS)
    }

    @Test fun cancelReturnsWhileTheRequestRunsAndEndsItAlone() {
        val node = Node()
        val old = VoiceCall()
        val other = VoiceCall()
        val stopped = Running(node, old)
        val kept = Running(node, other)

        old.cancel()
        old.cancel()

        assertTrue(old.cancelled)
        assertFalse(other.cancelled)
        assertEquals(listOf(1L), node.aborted.toList())
        assertFalse(stopped.done)
        stopped.answer.countDown()
        assertTrue(stopped.result() is VoiceInterrupted)
        assertFalse(kept.done)
        kept.answer.countDown()
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), kept.result() as ByteArray)
        assertEquals(listOf(1L, 2L), node.released.toList())
    }

    @Test fun cancelledGroupSendsNothingMore() {
        val node = Node()
        val calls = VoiceCall()
        calls.cancel()

        assertThrows(VoiceInterrupted::class.java) { node.request(calls) { throw AssertionError("sent") } }
        assertThrows(VoiceInterrupted::class.java) {
            calls.request({ throw AssertionError("reserved") }, {}, {}) { byteArrayOf() }
        }
    }

    @Test fun cancelBetweenReservationAndSendingReleasesTheHandle() {
        val calls = VoiceCall()
        val released = mutableListOf<Long>()

        assertThrows(VoiceInterrupted::class.java) {
            calls.request({ calls.cancel(); 7L }, { throw AssertionError("not yet registered") }, { released += it }) {
                throw AssertionError("sent")
            }
        }
        assertEquals(listOf(7L), released)
    }

    @Test fun finishedRequestsAreForgotten() {
        val node = Node()
        val calls = VoiceCall()
        node.request(calls) { byteArrayOf(0, 0, 0, -56) }
        assertThrows(IllegalStateException::class.java) { node.request(calls) { error("no node") } }

        calls.cancel()

        assertTrue(node.aborted.isEmpty())
        assertEquals(listOf(1L, 2L), node.released.toList())
    }

    @Test fun aFailureOfACancelledRequestIsAnInterruption() {
        val node = Node()
        val calls = VoiceCall()

        assertThrows(VoiceInterrupted::class.java) {
            node.request(calls) {
                calls.cancel()
                throw ServerFailure("unreachable")
            }
        }
        assertEquals(listOf(1L), node.released.toList())
    }

    @Test fun aSwallowedInterruptionStillEndsTheWork() {
        val calls = VoiceCall()

        assertThrows(VoiceInterrupted::class.java) {
            calls.guarded {
                runCatching<String> {
                    calls.cancel()
                    throw ServerFailure("unreachable")
                }.getOrNull()
            }
        }
    }

    @Test fun whatNobodyCancelsIsLeftAsItIs() {
        var runs = 0
        val none: VoiceCall? = null
        assertNull(none.guarded { runs++; null })
        assertNull(VoiceCall().guarded { runs++; null })
        assertEquals(2, runs)

        val failure = ServerFailure("unreachable")
        assertSame(failure, assertThrows(ServerFailure::class.java) { VoiceCall().guard { throw failure } })
        val interrupted: Exception = VoiceInterrupted()
        assertFalse(interrupted is ServerFailure)
    }
}

package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.VoiceCall
import inc.`fun`.joyride.VoiceInterrupted
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RideSteeringTest {
    @Test fun anOnsetFreezesWhatIsUnderWayAtOnce() {
        val floor = VoiceFloor()
        val work = floor.take()
        val ticket = work.steering.gate.ticket()
        val agent = work.steering.calls
        val own = work.calls

        floor.hold()

        assertFalse(ticket.valid())
        assertTrue(agent.cancelled)
        assertTrue(own.cancelled)
        assertTrue(work.steering.held)
    }

    @Test fun newWorkWaitsForEveryOpenUtteranceToLetGoOnce() {
        val floor = VoiceFloor()
        val old = floor.take()
        val first = floor.hold()
        val second = floor.hold()
        val work = floor.take()

        assertTrue(old.steering.stopped)
        first()
        first()
        assertEquals(1, floor.open)
        assertTrue(work.steering.held)
        second()
        assertEquals(0, floor.open)
        assertFalse(work.steering.held)
        assertFalse(work.calls.cancelled)
        assertTrue(work.steering.gate.ticket().valid())
        assertTrue(old.steering.stopped)
    }

    @Test fun aReplyWaitsForTheUtteranceAndGetsAnotherTicketWhenOneGotInFirst() = runBlocking {
        val floor = VoiceFloor()
        val work = floor.take()
        var release = floor.hold()
        val tickets = mutableListOf<DispatchGate.Ticket>()
        var published = false
        val reply = launch(start = CoroutineStart.UNDISPATCHED) {
            published = floor.publish(work, { true }) { ticket ->
                tickets += ticket
                if (tickets.size > 1) JSONObject() else {
                    // Speech begins between the ticket and the dispatch.
                    release = floor.hold()
                    JSONObject().put("held", true).put("did", 0)
                }
            }
        }
        assertTrue(tickets.isEmpty())
        release()
        yield()
        assertEquals(1, tickets.size)
        assertFalse(published)

        release()
        reply.join()

        assertTrue(published)
        assertEquals(2, tickets.size)
        assertNotSame(tickets[0], tickets[1])
        assertFalse(tickets[0].valid())
        assertTrue(tickets[1].valid())
    }

    @Test fun aReplyForWordsSinceChangedIsNotSent() = runBlocking {
        val floor = VoiceFloor()
        val work = floor.take()
        val wish = Asked("first")
        val turn = wish.revision
        val release = floor.hold()
        var sent = 0
        var published = true
        val reply = launch(start = CoroutineStart.UNDISPATCHED) {
            published = floor.publish(work, { wish.revision === turn }) { sent++; JSONObject() }
        }

        wish.change("second")
        release()
        reply.join()

        assertFalse(published)
        assertEquals(0, sent)
    }

    @Test fun stoppedWorkSaysNothingWhenTheUtteranceLetsGo() = runBlocking {
        val floor = VoiceFloor()
        val work = floor.take()
        val release = floor.hold()
        var sent = 0
        val reply = launch(start = CoroutineStart.UNDISPATCHED) {
            floor.publish(work, { true }) { sent++; JSONObject() }
        }

        floor.stop()
        release()
        reply.join()

        assertTrue(reply.isCancelled)
        assertEquals(0, sent)
    }

    @Test fun newWorkAmidOverlappingSpeechIsHeldUntilTheVoiceIsClear() = runBlocking {
        val floor = VoiceFloor()
        val old = floor.take()
        val confirmed = floor.hold()
        val speaking = floor.hold()
        var stale = 0
        val last = launch(start = CoroutineStart.UNDISPATCHED) {
            floor.publish(old, { true }) { stale++; JSONObject() }
        }

        // What the first sentence asked for begins while the second is still being said.
        val work = floor.take()
        var sent = 0
        val reply = launch(start = CoroutineStart.UNDISPATCHED) {
            floor.publish(work, { true }) { sent++; JSONObject() }
        }
        confirmed()
        yield()

        assertTrue(work.steering.held)
        assertFalse(work.steering.refresh())
        assertEquals(0, sent)
        speaking()
        last.join()
        reply.join()

        assertTrue(last.isCancelled)
        assertEquals(0, stale)
        assertEquals(1, sent)
    }

    @Test fun aStaleReleaseLetsGoOfNothingNewer() {
        val floor = VoiceFloor()
        val old = floor.take()
        val first = floor.hold()
        first()
        val second = floor.hold()
        val work = floor.take()

        first()
        assertEquals(1, floor.open)
        assertTrue(work.steering.held)

        // Another session has a floor of its own.
        val next = VoiceFloor()
        next.hold()
        val newer = next.take()
        second()

        assertEquals(1, next.open)
        assertTrue(newer.steering.held)
        assertFalse(newer.steering.stopped)
        assertTrue(old.steering.stopped)
    }

    @Test fun wordingCutOffByAnUtteranceIsMadeAgainWithNewCalls() = runBlocking {
        for (swallowed in listOf(false, true)) {
            val floor = VoiceFloor()
            val work = floor.take()
            val groups = mutableListOf<VoiceCall>()
            var release = {}
            var said = ""
            val wording = launch(start = CoroutineStart.UNDISPATCHED) {
                said = floor.worded(work) { calls ->
                    groups += calls
                    if (groups.size > 1) "translated" else {
                        release = floor.hold()
                        // A translation may also hide the interruption and give back the English words.
                        if (!swallowed) throw VoiceInterrupted()
                        "English"
                    }
                }
            }
            assertEquals(1, groups.size)

            release()
            wording.join()

            assertEquals("translated", said)
            assertTrue(groups[0].cancelled)
            assertFalse(groups[1].cancelled)
        }
    }
}

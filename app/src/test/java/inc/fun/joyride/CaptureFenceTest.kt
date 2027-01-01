package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class CaptureFenceTest {
    private val fence = CaptureFence()

    @Test fun onlyPicturesFromAfterHomeOrAWindowReturnCanReachTheHandoff() {
        val caller = fence.newSource()
        val lateCaller = { if (fence.accepts(caller)) "caller" else null }
        assertTrue(fence.enterHandoffWindow(7, 0))
        assertNull(lateCaller())
        val home = fence.newSource()
        assertTrue(fence.accepts(home))
        assertFalse(fence.enterHandoffWindow(7, 0))
        assertTrue(fence.accepts(home))
        assertNull(lateCaller())

        // The same window can return after the owner visited the caller to approve a clarification.
        assertTrue(fence.enterHandoffWindow(7, 2))
        assertFalse(fence.accepts(home))
        val back = fence.newSource()
        assertTrue(fence.accepts(back))
        assertTrue(fence.enterHandoffWindow(8, 2))
        assertFalse(fence.accepts(back))
        val target = fence.newSource()
        assertNull(lateCaller())
        assertTrue(fence.accepts(target))
    }

    @Test fun changingHandoffWindowsCannotLiftANoticeOrReopenAClosedProjection() {
        fence.newSource()
        val notice = fence.drawn()
        assertTrue(fence.enterHandoffWindow(7, 1))
        val covered = fence.newSource()
        assertFalse(fence.accepts(covered))
        assertTrue(fence.cleared(notice))
        val fresh = fence.newSource()
        assertFalse(fence.accepts(covered))
        assertTrue(fence.accepts(fresh))
        fence.close()
        assertFalse(fence.enterHandoffWindow(8, 2))
        assertFalse(fence.accepts(fresh))
    }

    @Test fun aNoticeDismissedBeforeDrawingLeavesTheCurrentPictureUsable() {
        val source = fence.newSource()
        assertFalse(fence.cleared(null))
        assertTrue(fence.accepts(source))
    }

    @Test fun queuedNoticeFramesAreRejectedEvenWhenDeliveredAfterACleanFrame() {
        val original = fence.newSource()
        val notice = fence.drawn()
        val queued = List(4) { { fence.accepts(original) } }
        assertFalse(fence.accepts(original))
        assertTrue(fence.cleared(notice))
        assertFalse(fence.accepts(original))
        assertFalse(fence.accepts(null))
        val clean = fence.newSource()
        assertTrue(fence.accepts(clean))
        for (deliver in queued) assertFalse(deliver())
        assertTrue(fence.accepts(clean))
    }

    @Test fun rotatingWhileCoveredCannotExposeTheReplacementQueue() {
        val first = fence.newSource()
        val notice = fence.drawn()
        val rotated = fence.newSource()
        assertFalse(fence.accepts(first))
        assertFalse(fence.accepts(rotated))
        assertTrue(fence.cleared(notice))
        val clean = fence.newSource()
        assertFalse(fence.accepts(rotated))
        assertTrue(fence.accepts(clean))
    }

    @Test fun lateCommitCannotClearANewerNoticeOrInvalidateItsCleanPicture() {
        val source = fence.newSource()
        val first = fence.drawn()
        val second = fence.drawn()
        assertFalse(fence.cleared(first))
        assertFalse(fence.accepts(source))
        assertTrue(fence.cleared(second))
        val clean = fence.newSource()
        assertFalse(fence.cleared(first))
        assertFalse(fence.cleared(second))
        assertTrue(fence.accepts(clean))
    }

    @Test fun removingADrawnLayerNeedsNoFurtherDrawToReleaseTheFence() {
        val old = fence.newSource()
        assertTrue(fence.accepts(old))
        val notice = fence.drawn()
        assertTrue(fence.cleared(notice))
        assertTrue(fence.accepts(fence.newSource()))
        // A picture copy started before removal cannot return after the source changed.
        assertFalse(fence.accepts(old))
    }

    private val gate = VideoGate(fence)

    @Test fun aVideoSeesOnlyFramesTakenAfterTheQueueWasDrainedAtItsStart() {
        val source = fence.newSource()
        gate.took(source)
        assertTrue(gate.start(source) { gate.took(source) })
        assertFalse(gate.admits())
        gate.took(source)
        assertTrue(gate.admits())
    }

    @Test fun aDelayedRetryCannotShowAReplacedOrInvalidatedSource() {
        val source = fence.newSource()
        assertTrue(gate.start(source) {})
        gate.took(source)
        assertTrue(gate.admits())
        // Replaced, while the frame is still the latest one kept.
        val next = fence.newSource()
        assertFalse(gate.admits())
        gate.took(next)
        assertTrue(gate.admits())
        assertTrue(fence.cleared(fence.drawn()))
        assertFalse(gate.admits())
    }

    @Test fun coveredFramesStayRejectedAndAFreshSourceReachesTheSameVideo() {
        val source = fence.newSource()
        assertTrue(gate.start(source) {})
        gate.took(source)
        val notice = fence.drawn()
        assertFalse(gate.admits())
        gate.took(source)
        assertFalse(gate.admits())
        assertTrue(fence.cleared(notice))
        assertFalse(gate.admits())
        gate.took(fence.newSource())
        assertTrue(gate.admits())
    }

    @Test fun nothingIsAdmittedAfterClose() {
        val source = fence.newSource()
        assertTrue(gate.start(source) {})
        gate.took(source)
        assertTrue(gate.admits())
        fence.close()
        assertFalse(gate.admits())
        gate.took(fence.newSource())
        assertFalse(gate.admits())
    }

    @Test fun aResizeBeforeTheStartIsArmedKeepsTheVideoForFreshFrames() {
        val old = fence.newSource()
        gate.took(old)
        val resized = fence.newSource()
        assertTrue(gate.start(old) {})
        assertFalse(gate.admits())
        gate.took(resized)
        assertTrue(gate.admits())
    }

    @Test fun aFailedDrainRefusesTheStartOnlyWhileItsSourceIsCurrent() {
        val old = fence.newSource()
        gate.took(old)
        assertFalse(gate.start(old) { throw IllegalStateException() })
        val resized = fence.newSource()
        assertTrue(gate.start(old) { throw IllegalStateException() })
        assertFalse(gate.admits())
        gate.took(resized)
        assertTrue(gate.admits())
    }
}

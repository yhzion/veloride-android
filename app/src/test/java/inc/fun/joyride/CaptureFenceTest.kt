package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class CaptureFenceTest {
    private val fence = CaptureFence()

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
}

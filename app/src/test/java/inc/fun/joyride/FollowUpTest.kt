package inc.`fun`.joyride.skydive

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FollowUpTest {
    private val link = "https://example.org/path"
    private val request = "주소 칸에 $link 입력해 줘"
    private val field = JSONObject().put("role", "input").put("uri", true)

    @Test fun aCompletedRewriteCanDropTheQuoteInstructionWithoutLosingIt() {
        val prior = Asked(request, "$link 따옴표 없이 입력해 줘")
        prior.change("주소 칸에", request)
        prior.unconfirmed += "old edit"
        prior.end(null)

        val raw = "더블 쿼트도 넣어 줘"
        val next = followUp(raw, prior) { request }!!
        val turn = next.revision
        assertEquals(listOf(request), turn.said)
        assertEquals(raw, turn.rawSpeech)
        assertEquals(prior.revision.originals + raw, turn.originals)
        assertTrue(next.unconfirmed.isEmpty())
        assertEquals("\"$link\"", addressValue(field, link, turn.words, turn.originals))

        next.end(null)
        val again = followUp("다시 해 줘", next) { request }!!.revision
        assertEquals(listOf(request), again.said)
        assertEquals("다시 해 줘", again.rawSpeech)
        assertEquals("\"$link\"", addressValue(field, link, again.words, again.originals))
    }

    @Test fun sameInterpretationPublishesNewSpeechWithoutChangingTheEarlierRevision() {
        val first = "$link 따옴표 포함해서 입력해 줘"
        val prior = Asked(request, first).apply { end(null) }
        val active = followUp("주소 칸에", prior) { request }!!
        val old = active.revision
        val correction = "아니 따옴표 빼 줘"
        active.change(correction, request)
        val now = active.revision
        assertNotSame(old, now)
        assertEquals(old.words, now.words)
        assertEquals(listOf(request, correction), now.said)
        assertEquals(listOf(first, "주소 칸에"), old.originals)
        assertEquals(correction, now.rawSpeech)
        assertEquals(old.originals + correction, now.originals)
        assertEquals(link, addressValue(field, "\"$link\"", now.words, now.originals))
    }

    @Test fun recentOriginalsAreBoundedIndependentlyOfPressHistory() {
        val active = Asked(request)
        assertNull(active.revision.rawSpeech)
        assertEquals(listOf(request), active.revision.originals)
        val changes = List(32) { "${it + 1}번 칸에" }
        changes.forEach { active.change(it, request) }
        assertEquals(listOf(request) + changes, active.said)
        assertEquals(changes.takeLast(8), active.revision.originals)
    }
}

package inc.`fun`.joyride.skydive

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.util.Base64
import javax.imageio.ImageIO

class ClefTrialTest {
    private val wish = Asked("다음 사진 보여 줘")
    private var screen = 1
    private fun current() = wish.revision to screen
    private fun trial() = ClefTrial.repeated(wish.revision, screen, "다음", listOf("안내"), listOf("첫 사진"))
    private fun vote(name: String, confidence: Double, vararg scores: Pair<String, Double>) = JSONObject()
        .put("choice", name).put("confidence", confidence).put("type", "choice").put("probabilities", JSONObject(scores.toMap()))
    private fun result(vararg answers: Pair<String, JSONObject>) = JSONObject().put("model", "clef-2-bf16")
        .put("answers", JSONObject(answers.toMap())).toString()
    private val count = vote("ALL", .99, "ALL" to .99, "MORE" to .01)
    private val distinct = vote("DISTINCT", .95, "SAME" to .05, "DISTINCT" to .95)
    private fun joint() = result("stage" to distinct, "count" to count)

    @Test fun onlyOneCallAndTheGuideDoesNotCountAsTheRequestedPhoto() {
        var calls = 0
        val finding = trial().evaluate(::current) { path, body ->
            calls++
            assertEquals("/v1/systemone", path)
            assertFalse(body.has("images"))
            assertEquals(setOf("stage", "count"), body.getJSONObject("questions").keys().asSequence().toSet())
            assertEquals("첫 사진", body.getJSONObject("state").getJSONArray("now").getString(0))
            joint()
        }
        assertEquals("DISTINCT", finding?.choice)
        assertEquals(1, calls)
        val same = vote("SAME", .98, "SAME" to .98, "DISTINCT" to .02)
        assertEquals("ALL", trial().evaluate(::current) { _, _ -> result("stage" to same, "count" to count) }?.choice)
        val unclear = vote("MORE", .6, "ALL" to .4, "MORE" to .6)
        assertNull(trial().evaluate(::current) { _, _ -> result("stage" to same, "count" to unclear) })
    }

    @Test fun anOldDecisionNeverSurvivesAChangedLookOrAnEqualWordedCorrection() {
        val first = trial()
        assertNull(first.evaluate(::current) { _, _ -> screen++; joint() })
        assertNull(first.evaluate(::current) { _, _ -> error("sent a stale look") })
        val second = trial()
        assertNull(second.evaluate(::current) { _, _ -> wish.change("다시", wish.words); joint() })
    }

    @Test fun aConfidentButLateVoteIsDiscarded() {
        var now = 0L
        assertNull(trial().evaluate(::current, { now }) { _, _ -> now = 1_500_000_000L; joint() })
    }

    @Test fun unknownOptionsAndInconsistentDistributionsAreNotPredictions() {
        val check = trial()
        for (bad in listOf("{}", "not json", result("stage" to distinct), joint().replace("clef-2-bf16", "other"),
            joint().replace("DISTINCT", "tap 1,2"), result("stage" to JSONObject(distinct.toString()).put("confidence", "0.95"), "count" to count))) {
            assertNull(check.score(bad))
        }
        for (invalid in listOf(vote("SAME", .9, "SAME" to .1, "DISTINCT" to .9),
            vote("SAME", .95, "SAME" to .95, "DISTINCT" to .4), vote("SAME", 1.0, "SAME" to 1.0),
            vote("SAME", .95, "SAME" to .95, "DISTINCT" to .05, "extra" to 0.0),
            vote("SAME", .5, "SAME" to .5, "DISTINCT" to .5))) {
            assertNull(check.score(result("stage" to invalid, "count" to count)))
        }
        assertNull(check.evaluate(::current) { _, _ -> throw SocketTimeoutException() })
    }

    @Test fun syntheticImageHasNoImplicitDefaultButton() {
        val picture = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "jpeg", it) }.toByteArray()
        val image = ClefTrial.target(wish.revision, screen, picture, 2)
        val none = vote("NONE", .99, "1" to .005, "2" to .005, "NONE" to .99)
        assertNull(image.evaluate(::current) { _, body ->
            val media = body.getJSONArray("images").getString(0)
            assertTrue(media.startsWith("data:image/jpeg;base64,"))
            assertArrayEquals(picture, Base64.getDecoder().decode(media.substringAfter(',')))
            result("target" to none)
        })
        val second = vote("2", .99, "1" to .01, "2" to .99, "NONE" to 0.0)
        assertEquals("2", image.evaluate(::current) { _, _ -> result("target" to second) }?.choice)
        assertNull(image.score(result("target" to second.put("choice", "3"))))
    }
}

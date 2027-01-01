package inc.`fun`.joyride.tasks

import inc.`fun`.joyride.skydive.handoffScreenReady
import inc.`fun`.joyride.skydive.launchHandoff
import org.junit.Assert.*
import org.junit.Test

class VelodyPeerTest {
    private val own = "io.github.yhzion.veloride"
    private val client = "io.github.yhzion.velody"
    private val launch = "a1".repeat(16)

    @Test fun bothResultTargetAndLauncherMustBeTheSignedPeer() {
        val pin = "1d4afe750623a88561194ccb77d6611c93bbc1c9844335b23a70235c7d9f86ba"
        fun known(host: String, target: String?, launcher: String?, cert: String, shared: Boolean) =
            VelodyPeer.trusted(host, target, launcher, { bytes -> bytes.joinToString("") { "%02x".format(it) } == cert }, { shared })
        for (debug in listOf(false, true)) {
            val host = if (debug) "$own.debug" else own
            val peer = if (debug) "$client.debug" else client
            val cross = if (debug) client else "$client.debug"
            val wrong = "0" + pin.drop(1)
            assertTrue(known(host, peer, peer, if (debug) wrong else pin, debug))
            assertFalse(known(host, peer, peer, if (debug) pin else wrong, !debug))
            for (other in listOf(null, "example.forwarder", cross)) {
                assertFalse(known(host, peer, other, pin, true))
                assertFalse(known(host, other, peer, pin, true))
                assertFalse(known(host, other, other, pin, true))
            }
        }
        assertFalse(known("example.host", client, client, pin, true))
    }

    @Test fun onlyExactTypedVersionOneFieldsAreShown() {
        val goal = "  두 줄\n확인해 줘  "
        fun parse(version: Any? = 1, text: Any? = goal, id: Any? = launch, spoken: Any? = false) =
            VelodyPeer.question(client, version, text, id, spoken)
        for (spoken in listOf(true, false)) {
            val request = checkNotNull(parse(spoken = spoken))
            assertEquals(goal, request.handoff.goal)
            assertEquals(client, request.handoff.client)
            assertEquals(launch, request.handoff.launch)
            assertEquals(spoken, request.spoken)
        }
        assertNotNull(parse(text = "x".repeat(1600)))
        for (bad in listOf(null, 2, 1L, "1")) assertNull(parse(version = bad))
        for (bad in listOf(null, 0, "true")) assertNull(parse(spoken = bad))
        for (bad in listOf(null, "  \n", "x".repeat(1601), "a\t", "a\u202e", "a\ud800", 1)) assertNull(parse(text = bad))
        for (bad in listOf(null, launch.uppercase(), launch + "0", launch.drop(1), "g".repeat(32), 1)) assertNull(parse(id = bad))
    }

    @Test fun permissionCannotBeSuppliedEarlyTwiceAfterLeavingOrAfterExpiry() {
        var now = 0L
        val question = LocalConsent({ now }, { true }) { reason, _ -> fail(reason) }
        assertFalse(question.granted(true, true))
        now = 999
        assertFalse(question.allow())
        now = 90_000
        assertFalse(question.allow())
        for (leave in listOf(true, false)) {
            val approval = LocalConsent({ now }, { true }) { reason, _ -> assertEquals("expired", reason) }
            now += 1000
            assertTrue(approval.allow())
            assertFalse(approval.allow())
            if (leave) approval.cancel() else now += 90_000
            assertFalse(approval.granted(true, true))
            assertFalse(approval.transfer())
        }
    }

    @Test fun fullScreenShareQuestionSurvivesPauseAndStopWithoutRenewingConsent() {
        var now = 0L
        val approval = LocalConsent({ now }, { true }) { reason, _ -> fail(reason) }
        approval.resumed()
        now = 1_000
        assertTrue(approval.allow())
        approval.obscured() // pause
        now += 89_999
        approval.obscured() // stop
        assertTrue(approval.waiting)
        assertEquals(1L, approval.remaining)
        assertTrue(approval.granted(true, true))
        approval.resumed()
        assertTrue(approval.own { fail("stopped before transfer") })
        assertTrue(approval.transfer())
    }

    @Test fun failedOrInterruptedShareCannotAcceptALateGrant() {
        for (edge in listOf("denied", "no data", "no result", "expired", "screen off", "destroyed")) {
            var now = 0L
            var interactive = true
            var cancelled: String? = null
            val approval = LocalConsent({ now }, { handoffScreenReady(interactive, false, false) }) { reason, waiting ->
                assertTrue(edge, waiting)
                cancelled = reason
            }
            now = 1_000
            assertTrue(approval.allow())
            approval.obscured()
            when (edge) {
                "denied" -> assertFalse(approval.granted(false, true))
                "no data" -> assertFalse(approval.granted(true, false))
                "no result" -> approval.resumed()
                "expired" -> { now += 90_000; approval.obscured() }
                "screen off" -> { interactive = false; approval.obscured(); interactive = true }
                "destroyed" -> approval.cancel()
            }
            val expected = when (edge) {
                "expired" -> "expired"
                "screen off" -> "locked"
                "destroyed" -> null
                else -> "share"
            }
            assertEquals(edge, expected, cancelled)
            assertTrue(edge, approval.done)
            assertFalse(edge, approval.granted(true, true))
            assertFalse(edge, approval.transfer())
        }
    }

    @Test fun leavingOutsideTheSystemQuestionStillDeclinesOrStopsPreparation() {
        var now = 0L
        val question = LocalConsent({ now }, { true }) { reason, _ -> assertEquals("declined", reason) }
        question.obscured()
        now += 1_000
        assertFalse(question.allow())

        var stops = 0
        val approval = LocalConsent({ now }, { true }) { reason, _ -> assertEquals("share", reason) }
        now += 1_000
        assertTrue(approval.allow())
        assertTrue(approval.granted(true, true))
        approval.resumed()
        assertTrue(approval.own { stops++ })
        approval.obscured()
        approval.obscured()
        assertEquals(1, stops)
        assertFalse(approval.transfer())
    }

    @Test fun lockAtGrantOrTransferRevokesEvenAfterUnlock() {
        for (atTransfer in listOf(false, true)) {
            var now = 0L
            var locked = false
            var stops = 0
            val approval = LocalConsent({ now }, { handoffScreenReady(true, false, locked) }) { reason, waiting ->
                assertEquals("locked", reason)
                assertEquals(!atTransfer, waiting)
            }
            now = 1_000
            assertTrue(approval.allow())
            approval.obscured()
            if (atTransfer) {
                assertTrue(approval.granted(true, true))
                approval.resumed()
                assertTrue(approval.own { stops++ })
            }
            locked = true
            if (atTransfer) assertFalse(approval.transfer()) else assertFalse(approval.granted(true, true))
            locked = false
            assertTrue(approval.done)
            assertFalse(approval.granted(true, true))
            assertFalse(approval.transfer())
            assertEquals(if (atTransfer) 1 else 0, stops)
        }
    }

    @Test fun handoffLaunchRequiresCurrentServiceAndInteractiveUnlockedScreen() {
        var launches = 0
        fun attempt(current: Boolean = true, interactive: Boolean = true, keyguard: Boolean = false, device: Boolean = false) =
            launchHandoff(handoffScreenReady(interactive, keyguard, device), current) { launches++ }
        assertFalse(attempt(interactive = false)) // No keyguard, but the screen went off before the posted return.
        assertFalse(attempt(keyguard = true))
        assertFalse(attempt(device = true))
        assertFalse(attempt(current = false))
        assertEquals(0, launches)
        assertTrue(attempt())
        assertEquals(1, launches)
    }

    @Test fun onlySuccessfulTransferOutlivesTheActivity() {
        for (end in listOf("before open", "sharing failed", "late", "ready")) {
            var now = 0L
            var stops = 0
            val approval = LocalConsent({ now }, { true }) { reason, _ -> assertEquals("expired", reason) }
            now = 1000
            assertTrue(approval.allow())
            assertTrue(approval.granted(true, true))
            assertFalse(approval.granted(true, true))
            assertFalse(approval.transfer())
            if (end == "before open") approval.cancel()
            assertEquals(end != "before open", approval.own { stops++ })
            if (end == "sharing failed") approval.cancel()
            if (end == "late") now += 90_000
            assertEquals(end == "ready", approval.transfer())
            approval.cancel()
            approval.cancel()
            assertEquals(end, if (end == "ready") 0 else 1, stops)
            assertFalse(approval.transfer())
        }
    }
}

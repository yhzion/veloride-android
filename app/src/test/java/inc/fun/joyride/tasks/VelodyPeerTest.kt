package inc.`fun`.joyride.tasks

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
        val question = LocalConsent { now }
        assertFalse(question.granted())
        now = 999
        assertFalse(question.allow())
        now = 90_000
        assertFalse(question.allow())
        for (leave in listOf(true, false)) {
            val approval = LocalConsent { now }
            now += 1000
            assertTrue(approval.allow())
            assertFalse(approval.allow())
            if (leave) approval.cancel() else now += 90_000
            assertFalse(approval.granted())
            assertFalse(approval.transfer())
        }
    }

    @Test fun onlySuccessfulTransferOutlivesTheActivity() {
        for (end in listOf("before open", "sharing failed", "late", "ready")) {
            var now = 0L
            var stops = 0
            val approval = LocalConsent { now }
            now = 1000
            assertTrue(approval.allow())
            assertTrue(approval.granted())
            assertFalse(approval.granted())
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

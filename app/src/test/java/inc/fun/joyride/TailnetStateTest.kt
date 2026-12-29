package inc.`fun`.joyride

import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TailnetStateTest {
    private fun read(state: String, authUrl: String = "", health: List<String> = emptyList(), joined: Boolean = false) =
        tailnetState(JSONObject().put("state", state).put("authUrl", authUrl).put("name", "veloride-velvet.example.ts.net.")
            .put("ips", JSONArray(listOf("100.64.0.7", "fd7a::7"))).put("health", JSONArray(health)), joined)

    @Test fun onlyTailscaleLoginPagesAreOffered() {
        val page = "https://login.tailscale.com/a/1a2b3c"
        assertEquals(TailnetState.NeedsLogin(page), read("NeedsLogin", page))
        for (other in listOf("http://login.tailscale.com/a/1", "https://login.tailscale.com.example.org/a/1",
            "https://eviltailscale.com/a/1", "https://login.tailscale.com@example.org/a/1", "https://login.tailscale.com:8443/a/1",
            "intent://login.tailscale.com/a/1", "not a page"))
            assertTrue(other, read("NeedsLogin", other) is TailnetState.Failed)
    }

    @Test fun loginAddressNeverReachesALog() {
        assertFalse("1a2b3c" in read("NeedsLogin", "https://login.tailscale.com/a/1a2b3c").toString())
    }

    @Test fun missingLoginPageMeansStartingOnlyBeforeTheFirstConnection() {
        assertEquals(TailnetState.Starting, read("NeedsLogin"))
        assertEquals(TailnetState.LoggedOut, read("NeedsLogin", joined = true))
    }

    @Test fun connectedPhoneShowsItsNameAndFirstAddress() {
        assertEquals(TailnetState.Running("veloride-velvet", "100.64.0.7"), read("Running"))
    }

    @Test fun lockedOutPhoneIsNotShownAsConnected() {
        val locked = "this node is locked out; it will not have connectivity until it is signed."
        assertTrue(read("Running", health = listOf("other", locked)) is TailnetState.Blocked)
        assertTrue(read("NeedsMachineAuth") is TailnetState.Blocked)
    }

    @Test fun disabledTailnetNeverResumes() {
        assertFalse(resumes(false, null))
        val job = Job()
        assertFalse(resumes(false, job))
        job.complete()
        assertFalse(resumes(false, job))
    }

    @Test fun enabledTailnetStartsOnceAndRetriesOnlyAfterTheJobEnds() {
        assertTrue(resumes(true, null))
        val job = Job()
        assertFalse(resumes(true, job))
        job.complete()
        assertTrue(resumes(true, job))
    }

    @Test fun hostnamesAreValidDnsLabels() {
        assertEquals("veloride-velvet", hostname("VELVET"))
        assertEquals("veloride-sm-f971n", hostname("SM-F971N"))
        assertEquals("veloride", hostname("벨벳"))
        assertTrue(hostname("x".repeat(100)).length <= 63)
    }
}

package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.Clef
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DecisionServerTest {
    private val chat = JSONObject().put("origin", "http://chat:10100").put("model", "local/eyes").put("key", "C")
    private val bridge = checkNotNull(DecisionServer.create(chat, "bridge:9000", "D"))
    private val all = """{"model":"clef-2-bf16","answers":{"count":{"type":"choice","choice":"ALL","confidence":1,"probabilities":{"ALL":1,"MORE":0}}}}"""
    private val more = all.replace("\"choice\":\"ALL\"", "\"choice\":\"MORE\"").replace("\"ALL\":1,\"MORE\":0", "\"ALL\":0,\"MORE\":1")

    @Test fun emptyKeysOrASharedDestinationNeverUseTheChatCredential() {
        for (host in listOf("", "bridge", "https://bridge", "CHAT:10100", "http://chat.:10100", "https://chat:10100",
            "https://user@bridge:9000", "bridge:9000/anything", "bridge:0", "bridge:65536"))
            assertNull(host, DecisionServer.create(chat, host, "D"))
        for (token in listOf("", "C", "D\r\n")) assertNull(DecisionServer.create(chat, "bridge:9000", token))
        assertNull(DecisionServer.configured(chat))
        val settings = bridge.settings()
        chat.put("decision", settings)
        val saved = checkNotNull(DecisionServer.configured(chat))
        assertEquals(all, saved.send(Clef.request("한 번", "더")) { url, token, _, timeout ->
            assertEquals("http://bridge:9000/v1/systemone", url)
            assertEquals("D", token)
            assertEquals(1500, timeout)
            all
        })
        settings.remove("enabled")
        assertNull(DecisionServer.configured(chat))
    }

    @Test fun anotherChatServerOrModelKeepsTheBridgeButNeverSharesIt() {
        val stored = JSONObject(chat.toString()).put("decision", bridge.settings())
        fun chosen(settings: JSONObject) = DecisionServer.configured(settings.put("model", "local/other"))
        fun assertBridge(server: DecisionServer?) = assertEquals(all, checkNotNull(server).send(Clef.request("한 번", "더")) { url, token, _, _ ->
            assertEquals("http://bridge:9000/v1/systemone", url)
            assertEquals("D", token)
            all
        })
        assertBridge(chosen(connectedSettings(stored, "http://chat:10100", "C2")))
        val moved = connectedSettings(stored, "http://other:10100", "")
        assertNull("no model is chosen there yet", DecisionServer.configured(moved))
        assertBridge(chosen(moved))
        for ((why, origin, key) in listOf(Triple("the chat server is the bridge", "http://bridge:9000", "C"),
            Triple("the chat key is the bridge token", "http://chat:10100", "D"))) {
            val shared = connectedSettings(stored, origin, key)
            assertNull(why, chosen(shared))
            assertTrue(why, shared.has("decision"))
        }
        assertFalse(connectedSettings(chat, "http://other:10100", "").has("decision"))
    }

    @Test fun anUnreachableBridgeIsNotAnAuthenticationFailure() {
        val offline = ServerFailure("Connect to Tailscale first.")
        val error = assertThrows(ServerFailure::class.java) {
            bridge.test { _, key, _, _ ->
                assertTrue(key.isEmpty())
                throw offline
            }
        }
        assertSame(offline, error)
    }

    @Test fun aServerThatIgnoresAuthenticationOrAlwaysAnswersAllIsNotEnabled() {
        for (bad in listOf("missing", "invalid", "redirect", "always", "malformed", "none")) {
            val keys = mutableListOf<String>()
            val ok = bridge.test { _, key, body, _ ->
                keys += key
                when {
                    key.isEmpty() && bad == "missing" || key == "invalid" && bad == "invalid" -> all
                    bad == "redirect" -> throw ServerFailure("redirect", 302)
                    key != "D" -> throw ServerFailure("denied", if (key.isEmpty()) 401 else 403)
                    bad == "malformed" -> "{}"
                    bad == "always" || "once" in body.getJSONObject("state").getString("request") -> all
                    else -> more
                }
            }
            assertEquals(bad, bad == "none", ok)
            if (ok) assertEquals(listOf("", "invalid", "D", "D"), keys)
            if (bad in listOf("missing", "invalid", "redirect")) assertFalse("D" in keys)
        }
    }
}

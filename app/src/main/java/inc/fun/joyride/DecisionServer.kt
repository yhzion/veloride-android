package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.Clef
import org.json.JSONObject
import java.net.URI

/** A bridge credential, never the model server key or the provider key. */
internal class DecisionServer private constructor(val origin: String, private val token: String) {
    fun settings(): JSONObject = JSONObject().put("origin", origin).put("token", token).put("enabled", true)

    fun send(body: JSONObject, post: (String, String, JSONObject, Int) -> String): String =
        post(origin + Clef.PATH, token, body, Clef.TIMEOUT_MS)

    fun test(post: (String, String, JSONObject, Int) -> String): Boolean {
        val one = Clef.request("Press Increase once", "Increase")
        for (invalid in listOf("", "invalid")) {
            try {
                post(origin + Clef.PATH, invalid, one, Clef.TIMEOUT_MS)
                return false
            } catch (e: ServerFailure) {
                if (e.status == 0) throw e
                if (e.status != 401 && e.status != 403) return false
            }
        }
        return Clef.score(send(one, post))?.choice == "ALL" &&
            Clef.score(send(Clef.request("Press Increase five times", "Increase"), post))?.choice == "MORE"
    }

    companion object {
        fun configured(chat: JSONObject): DecisionServer? {
            val saved = chat.optJSONObject("decision") ?: return null
            if (saved.opt("enabled") != true) return null
            return create(chat, saved.opt("origin") as? String ?: return null, saved.opt("token") as? String ?: return null)
        }

        fun create(chat: JSONObject, address: String, token: String): DecisionServer? {
            if (chat.optString("model").isBlank() || token.isBlank() || token == chat.optString("key") ||
                token.any { it !in '!'..'~' }) return null
            val text = address.trim()
            val url = if ("://" in text) text else "http://$text"
            val origin = serverOrigin(url) ?: return null
            val uri = URI(url)
            if (uri.port !in 1..65535) return null
            val model = URI(serverOrigin(chat.optString("origin")) ?: return null)
            val port = if (model.port == -1) 443 else model.port
            if (model.host == null || model.host.trimEnd('.').equals(uri.host.trimEnd('.'), true) && port == uri.port) return null
            return DecisionServer(origin, token)
        }
    }
}

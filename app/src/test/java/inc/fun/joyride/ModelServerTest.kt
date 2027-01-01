package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.requestRoute
import inc.`fun`.joyride.skydive.written
import org.junit.Assert.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class ModelServerTest {
    @Test fun addressesAreCompletedAsPeopleTypeThem() {
        for ((typed, origin) in mapOf(
            "my-computer" to "http://my-computer:10100",
            " 100.64.0.1:8080/ " to "http://100.64.0.1:8080",
            "http://my-computer:10100/v1" to "http://my-computer:10100",
            "https://my-computer.example.ts.net" to "https://my-computer.example.ts.net",
            "[fd7a:115c:a1e0::1]:10100" to "http://[fd7a:115c:a1e0::1]:10100",
        )) assertEquals(origin, serverOrigin(typed))
    }

    @Test fun anythingElseIsNoServer() {
        for (typed in listOf("", "ftp://my-computer", "http://user:pass@my-computer", "my-computer/other", "my-computer?x=1", "two words", "http://"))
            assertNull(typed, serverOrigin(typed))
    }

    @Test fun localSamplingAppliesToBothFirstAnswersAndIndependentVerification() {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "첫차가 언제야?"))
        for (prefix in listOf("", "local/")) for (think in listOf(false, true)) for (supportsDirect in listOf(false, true)) {
            val direct = supportsDirect && !think
            val nano = modelRequest(prefix + "dmvm-nano", supportsDirect, messages, think)
            assertEquals(prefix + "dmvm-nano", nano.getString("model"))
            assertFalse(nano.has("min_p"))
            if (direct) {
                assertEquals(0.0, nano.getDouble("temperature"), 0.0)
                assertFalse(nano.has("top_p") || nano.has("top_k"))
                assertFalse(nano.has("reasoning_effort"))
            } else {
                assertEquals(1.0, nano.getDouble("temperature"), 0.0)
                assertEquals(.95, nano.getDouble("top_p"), 0.0)
                assertEquals(64, nano.getInt("top_k"))
                assertEquals(if (think) "medium" else "low", nano.getString("reasoning_effort"))
            }
            // This one breaks the form of a short answer after the hint, also where the phone has saved that the hint may be used.
            val flash = modelRequest(prefix + "dmvm-flash", supportsDirect, messages, think)
            assertEquals(prefix + "dmvm-flash", flash.getString("model"))
            assertEquals(1, flash.getJSONArray("messages").length())
            assertEquals(0.0, flash.getDouble("temperature"), 0.0)
            assertFalse(flash.has("top_p") || flash.has("top_k") || flash.has("min_p"))
            assertEquals(if (think) "medium" else "low", flash.getString("reasoning_effort"))
        }
        for (model in listOf("other/dmvm-flash", "other/dmvm-nano", "cloud/test")) for (think in listOf(false, true)) for (supportsDirect in listOf(false, true)) {
            val other = modelRequest(model, supportsDirect, messages, think)
            assertEquals(0.0, other.getDouble("temperature"), 0.0)
            assertFalse(other.has("top_p") || other.has("top_k") || other.has("min_p"))
            if (supportsDirect && !think) assertFalse(other.has("reasoning_effort"))
            else assertEquals(if (think) "medium" else "low", other.getString("reasoning_effort"))
        }
    }

    @Test fun onlyFlashReasonsMoreAboutWhetherToOnlyOpenAnApp() {
        var asked: JSONArray? = null
        requestRoute("지도 열어서 집으로 안내해 줘") { asked = it; "TASK" }
        val question = asked!!
        for (model in listOf("dmvm-flash", "local/dmvm-flash")) for (supportsDirect in listOf(false, true))
            assertEquals("medium", modelRequest(model, supportsDirect, question, false).getString("reasoning_effort"))
        for (model in listOf("local/dmvm-nano", "other/dmvm-flash", "cloud/test")) {
            assertEquals("low", modelRequest(model, false, question, false).getString("reasoning_effort"))
            assertFalse(modelRequest(model, true, question, false).has("reasoning_effort"))
        }
    }

    @Test fun directRequestsKeepFullCapAndAddPrefill() {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "첫차가 언제야?"))
        for (model in listOf("local/dmvm-nano", "cloud/test")) {
            val direct = modelRequest(model, true, messages, false)
            assertEquals(3000, direct.getInt("max_tokens"))
            assertEquals(2, direct.getJSONArray("messages").length())
            val prefill = direct.getJSONArray("messages").getJSONObject(1)
            assertEquals("Answer now.", prefill.getString("reasoning_content"))
            assertEquals("Answer now.", prefill.getString("reasoning"))

            for ((supportsDirect, think) in listOf(true to true, false to false, false to true)) {
                val nonDirect = modelRequest(model, supportsDirect, messages, think)
                assertEquals(3000, nonDirect.getInt("max_tokens"))
                assertEquals(1, nonDirect.getJSONArray("messages").length())
            }
        }
    }

    @Test fun onlyModelsThatSeeAreOfferedOwnOnesFirst() {
        fun model(id: String, vararg inputs: String) =
            """{"id":"$id","capabilities":{"input_modalities":[${inputs.joinToString { "\"$it\"" }}]}}"""
        val answer = """{"data":[${model("a/cloud", "text", "image")},${model("local/text", "text")},{"id":"b/unknown"},${model("local/eyes", "image")},${model("coralbricks/clef-2", "image")}]}"""
        assertEquals(listOf("local/eyes", "a/cloud"), screenModels(answer))
    }

    @Test fun filterMatchesModelNamesCaseInsensitivelyInOrder() {
        val models = listOf("local/dmvm-flash", "opencode-go/kimi-k3", "coralbricks/deepseek-v4.1-flash-value", "opencode-go/deepseek-v4.1-flash")
        assertEquals(models, filterModels(models, ""))
        assertEquals(models, filterModels(models, "  "))
        assertEquals(listOf("local/dmvm-flash"), filterModels(models, "DMVM"))
        assertEquals(listOf("coralbricks/deepseek-v4.1-flash-value", "opencode-go/deepseek-v4.1-flash"), filterModels(models, "deepseek"))
        assertEquals(listOf("opencode-go/kimi-k3", "opencode-go/deepseek-v4.1-flash"), filterModels(models, "opencode-go/"))
        assertEquals(emptyList<String>(), filterModels(models, "no-such-model"))
    }

    @Test fun unfinishedModelRepliesThrowDedicatedSubclass() {
        for (answer in listOf(
            """{"choices":[{"finish_reason":"length","message":{"content":"NEW"}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{"content":""}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{"content":"   "}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{}}]}""",
        )) {
            val failure = try {
                modelReply(answer)
                throw AssertionError("Expected UnfinishedReply for $answer")
            } catch (e: UnfinishedReply) {
                e
            }
            assertEquals("The model didn’t finish its answer.", written("en", failure.sentence!!))
            assertEquals(200, failure.status)
        }
    }

    @Test fun finishedAndUnreadableModelRepliesKeepExistingBehavior() {
        assertEquals("NEW", modelReply("""{"choices":[{"finish_reason":"stop","message":{"content":" NEW "}}]}"""))
        val failure = try {
            modelReply("{}")
            throw AssertionError("Expected ServerFailure")
        } catch (e: ServerFailure) {
            e
        }
        assertFalse(failure is UnfinishedReply)
        assertEquals("The model server gave an answer that can’t be read.", written("en", failure.sentence!!))
        assertEquals(0, failure.status)
    }
}

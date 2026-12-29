package inc.`fun`.joyride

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
        for (prefix in listOf("", "local/")) for (think in listOf(false, true)) for (supportsDirect in listOf(false, true)) {
            val direct = supportsDirect && !think
            val flash = modelRequest(prefix + "dmvm-flash", supportsDirect, JSONArray(), think)
            val nano = modelRequest(prefix + "dmvm-nano", supportsDirect, JSONArray(), think)
            if (direct) {
                assertEquals(0.0, flash.getDouble("temperature"), 0.0)
                assertFalse(flash.has("top_p") || flash.has("top_k"))
                assertFalse(flash.has("reasoning_effort"))
            } else {
                assertEquals(1.0, flash.getDouble("temperature"), 0.0)
                assertEquals(.95, flash.getDouble("top_p"), 0.0)
                assertEquals(64, flash.getInt("top_k"))
                assertEquals(if (think) "medium" else "low", flash.getString("reasoning_effort"))
            }
            assertEquals(1.0, nano.getDouble("temperature"), 0.0)
            assertEquals(1.0, nano.getDouble("top_p"), 0.0)
            assertEquals(.005, nano.getDouble("min_p"), 0.0)
            assertEquals(if (think) "high" else "low", nano.getString("reasoning_effort"))
            assertFalse(flash.has("min_p") || nano.has("top_k"))
        }
        for (model in listOf("other/dmvm-nano", "cloud/test")) for (think in listOf(false, true)) for (supportsDirect in listOf(false, true)) {
            val other = modelRequest(model, supportsDirect, JSONArray(), think)
            assertEquals(0.0, other.getDouble("temperature"), 0.0)
            assertFalse(other.has("top_p") || other.has("top_k") || other.has("min_p"))
            if (supportsDirect && !think) assertFalse(other.has("reasoning_effort"))
            else assertEquals(if (think) "medium" else "low", other.getString("reasoning_effort"))
        }
    }

    @Test fun dmvmFlashUsesTemperatureZeroOnlyForDirectRequests() {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "첫차가 언제야?"))

        val flashDirect = modelRequest("local/dmvm-flash", true, messages, false)
        assertEquals(0.0, flashDirect.getDouble("temperature"), 0.0)
        assertFalse(flashDirect.has("top_p"))
        assertFalse(flashDirect.has("top_k"))
        assertFalse(flashDirect.has("min_p"))
        assertFalse(flashDirect.has("reasoning_effort"))
        assertEquals(3000, flashDirect.getInt("max_tokens"))
        assertEquals("Answer now.", flashDirect.getJSONArray("messages").getJSONObject(1).getString("reasoning_content"))
        assertEquals("Answer now.", flashDirect.getJSONArray("messages").getJSONObject(1).getString("reasoning"))

        val flashRetry = modelRequest("local/dmvm-flash", true, messages, true)
        assertEquals(1.0, flashRetry.getDouble("temperature"), 0.0)
        assertEquals(.95, flashRetry.getDouble("top_p"), 0.0)
        assertEquals(64, flashRetry.getInt("top_k"))
        assertFalse(flashRetry.has("min_p"))
        assertEquals("medium", flashRetry.getString("reasoning_effort"))
        assertEquals(3000, flashRetry.getInt("max_tokens"))
        assertEquals(1, flashRetry.getJSONArray("messages").length())

        val flashNonDirect = modelRequest("local/dmvm-flash", false, messages, false)
        assertEquals(1.0, flashNonDirect.getDouble("temperature"), 0.0)
        assertEquals(.95, flashNonDirect.getDouble("top_p"), 0.0)
        assertEquals(64, flashNonDirect.getInt("top_k"))
        assertFalse(flashNonDirect.has("min_p"))
        assertEquals("low", flashNonDirect.getString("reasoning_effort"))
        assertEquals(3000, flashNonDirect.getInt("max_tokens"))
        assertEquals(1, flashNonDirect.getJSONArray("messages").length())

        for (nanoModel in listOf("local/dmvm-nano", "dmvm-nano")) {
            val nanoDirect = modelRequest(nanoModel, true, messages, false)
            assertEquals(1.0, nanoDirect.getDouble("temperature"), 0.0)
            assertEquals(1.0, nanoDirect.getDouble("top_p"), 0.0)
            assertEquals(.005, nanoDirect.getDouble("min_p"), 0.0)
            assertFalse(nanoDirect.has("top_k"))
            assertEquals("low", nanoDirect.getString("reasoning_effort"))
            assertEquals(3000, nanoDirect.getInt("max_tokens"))
            assertEquals("Answer now.", nanoDirect.getJSONArray("messages").getJSONObject(1).getString("reasoning_content"))

            val nanoRetry = modelRequest(nanoModel, true, messages, true)
            assertEquals(1.0, nanoRetry.getDouble("temperature"), 0.0)
            assertEquals(1.0, nanoRetry.getDouble("top_p"), 0.0)
            assertEquals(.005, nanoRetry.getDouble("min_p"), 0.0)
            assertFalse(nanoRetry.has("top_k"))
            assertEquals("high", nanoRetry.getString("reasoning_effort"))
            assertEquals(3000, nanoRetry.getInt("max_tokens"))
            assertEquals(1, nanoRetry.getJSONArray("messages").length())

            val nanoNonDirect = modelRequest(nanoModel, false, messages, false)
            assertEquals(1.0, nanoNonDirect.getDouble("temperature"), 0.0)
            assertEquals(1.0, nanoNonDirect.getDouble("top_p"), 0.0)
            assertEquals(.005, nanoNonDirect.getDouble("min_p"), 0.0)
            assertFalse(nanoNonDirect.has("top_k"))
            assertEquals("low", nanoNonDirect.getString("reasoning_effort"))
            assertEquals(3000, nanoNonDirect.getInt("max_tokens"))
            assertEquals(1, nanoNonDirect.getJSONArray("messages").length())
        }
    }

    @Test fun onlyModelsThatSeeAreOfferedOwnOnesFirst() {
        fun model(id: String, vararg inputs: String) =
            """{"id":"$id","capabilities":{"input_modalities":[${inputs.joinToString { "\"$it\"" }}]}}"""
        val answer = """{"data":[${model("a/cloud", "text", "image")},${model("local/text", "text")},{"id":"b/unknown"},${model("local/eyes", "image")},${model("coralbricks/clef-2", "image")}]}"""
        assertEquals(listOf("local/eyes", "a/cloud"), screenModels(answer))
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
            assertEquals("The model didn’t finish its answer.", failure.message)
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
        assertEquals("The model server gave an answer that can’t be read.", failure.message)
        assertEquals(0, failure.status)
    }
}

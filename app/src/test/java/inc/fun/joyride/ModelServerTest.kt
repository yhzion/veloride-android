package inc.`fun`.joyride

import org.junit.Assert.*
import org.json.JSONArray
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
        for (prefix in listOf("", "local/")) for (think in listOf(false, true)) for (direct in listOf(false, true)) {
            val flash = modelRequest(prefix + "dmvm-flash", direct, JSONArray(), think)
            val nano = modelRequest(prefix + "dmvm-nano", direct, JSONArray(), think)
            assertEquals(1.0, flash.getDouble("temperature"), 0.0)
            assertEquals(.95, flash.getDouble("top_p"), 0.0)
            assertEquals(64, flash.getInt("top_k"))
            assertEquals(1.0, nano.getDouble("temperature"), 0.0)
            assertEquals(1.0, nano.getDouble("top_p"), 0.0)
            assertEquals(.005, nano.getDouble("min_p"), 0.0)
            assertEquals(if (think) "high" else "low", nano.getString("reasoning_effort"))
            assertFalse(flash.has("min_p") || nano.has("top_k"))
        }
        val other = modelRequest("other/dmvm-nano", true, JSONArray(), true)
        assertEquals(0.0, other.getDouble("temperature"), 0.0)
        assertEquals("medium", other.getString("reasoning_effort"))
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

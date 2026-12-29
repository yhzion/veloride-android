package inc.`fun`.joyride

import org.junit.Assert.*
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

    @Test fun onlyModelsThatSeeAreOfferedOwnOnesFirst() {
        fun model(id: String, vararg inputs: String) =
            """{"id":"$id","capabilities":{"input_modalities":[${inputs.joinToString { "\"$it\"" }}]}}"""
        val answer = """{"data":[${model("a/cloud", "text", "image")},${model("local/text", "text")},{"id":"b/unknown"},${model("local/eyes", "image")},${model("coralbricks/clef-2", "image")}]}"""
        assertEquals(listOf("local/eyes", "a/cloud"), screenModels(answer))
    }
}

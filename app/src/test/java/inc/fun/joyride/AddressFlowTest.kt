package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class AddressFlowTest {
    private val url = "https://Example.org:8443/A%2Fb?q=a+b&v=%22x%22#Here"
    private val quoted = "\"$url\""

    private fun checkType(wish: Asked, proposed: String, expected: String, uri: Boolean = true, correction: String? = null) {
        val typed = mutableListOf<String>()
        var pending = correction
        val result = runFlow(wish, {
            val field = flowElement("input", "주소").put("uri", uri)
            typed.lastOrNull()?.let { field.put("label", "주소 · $it") }
            flowScreen(flowElement("input", "제목"), field)
        }, { step ->
            assertEquals("type", step.getString("do"))
            assertEquals(2, step.getInt("id"))
            assertFalse(step.optBoolean("submit"))
            typed += step.getString("text")
        }, { "($expected)" in it }) {
            val change = pending
            when {
                change != null -> {
                    pending = null
                    wish.change(change, "주소 칸에 $url 입력해 줘")
                    "type \"주소\" 이전 값"
                }
                typed.isEmpty() -> "type \"주소\" $proposed"
                else -> "done"
            }
        }
        assertEquals(listOf(expected), typed)
        assertNull(result)
    }

    @Test fun navigationStripsOnlyTheUriFieldsOuterQuotesWithoutSubmitting() {
        checkType(Asked("$url 열어 줘"), "“$url”", url)
        checkType(Asked("$url 열어 줘"), "“$url”", "“$url”", uri = false)
    }

    @Test fun explicitRawSpeechSurvivesARewriteThatLostTheQuoteInstruction() {
        checkType(Asked("$url 열어 줘", "$url 따옴표 포함해서 열어 줘"), url, quoted)
        checkType(Asked("$url 입력해 줘", "$url 따옴표 빼고 입력해 줘"), quoted, url)
    }

    @Test fun completedSpeechStillAppliesAfterANeutralFollowUp() {
        val turns = listOf("$url 따옴표 없이 입력해 줘", "아니 따옴표 포함해 줘", "주소 칸에")
        checkType(Asked("주소 칸에 $url 입력해 줘", turns.last(), turns), url, quoted)
    }

    @Test fun latestCorrectionWhilePlanningOverridesEarlierSpeechInEitherDirection() {
        val prior = listOf("$url 입력해 줘", "따옴표 포함해 줘")
        checkType(Asked("$url 입력해 줘", prior.last(), prior), quoted, url, correction = "아니 따옴표 빼 줘")
        checkType(Asked("$url 입력해 줘", "따옴표 빼고 $url 입력해 줘"), url, quoted, correction = "아니 따옴표 넣어 줘")
    }
}

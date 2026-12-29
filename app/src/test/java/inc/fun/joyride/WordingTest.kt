package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.ServerFailure
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.Wording
import inc.`fun`.joyride.requestLanguage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WordingTest {
    /** A detector that is sure: Korean for words in Hangul, English otherwise. It keeps what it was shown. */
    private val shown = mutableListOf<String>()
    private fun detector(sure: Float = .99f): (String) -> Pair<String, Float>? = { text ->
        shown += text
        (if (text.any { it in '가'..'힣' }) "ko" else "en") to sure
    }

    private fun language(words: String, phone: String) = requestLanguage(words, phone, detector())

    @Test fun aClearSentenceIsAnsweredInItsOwnLanguage() {
        assertEquals("ko-KR", language("알람 꺼 줘", "ko-KR"))
        assertEquals("en", language("Turn off the alarm.", "ko-KR"))
        assertEquals("ko", language("알람 꺼 줘", "en-US"))
        assertEquals("en-GB", language("Turn off the alarm.", "en-GB"))
    }

    @Test fun englishNamesLeaveAKoreanSentenceKorean() {
        assertEquals("ko-KR", language("Google Play Store 열어 줘", "ko-KR"))
        assertEquals("ko", language("wifi 설정 열어 줘", "en-US"))
        assertEquals(listOf("열어 줘", "설정 열어 줘"), shown)
        assertEquals("ko-KR", language("Netflix 틀어", "ko-KR"))
    }

    @Test fun aForeignNameLeavesAPlainSentenceInItsLanguage() {
        assertEquals("en-US", language("Open 카카오톡", "en-US"))
        assertEquals("en", language("send a message to 김 영희", "ko-KR"))
    }

    @Test fun aRequestThatIsOnlyANameKeepsThePhonesLanguage() {
        for (name in listOf("YouTube Music", "Google Play Store", "spotify", "Netflix."))
            assertEquals(name, "ko-KR", language(name, "ko-KR"))
        assertEquals("en-US", language("카카오톡", "en-US"))
        assertTrue(shown.isEmpty())
    }

    @Test fun anUnclearOrFailedDetectionKeepsThePhonesLanguage() {
        assertEquals("ko-KR", requestLanguage("turn it off", "ko-KR", detector(.5f)))
        assertEquals("ko-KR", requestLanguage("turn it off", "ko-KR") { null })
        assertEquals("ko-KR", language("", "ko-KR"))
    }

    private val translations = mutableListOf<Pair<String, String>>()
    private fun wording(phone: String, words: String = "", translated: String? = "번역") =
        Wording(phone, { words }, detector(), ::written) { english, language -> translated.also { translations += language to english } }

    @Test fun koreanAndEnglishAreTheAppsOwn() {
        val item = Sentence(Told.PRESS_ITEM, "설정")
        assertEquals("이 화면은 제가 대신 누를 수 없어요. ‘설정’ 항목을 직접 눌러 주세요.", wording("ko-KR").say(item))
        assertEquals("I can’t press on this screen for you. Please press ‘설정’ yourself.", wording("en-US").say(item))
        assertEquals("The server answered with an error (HTTP 500).", wording("ja-JP", "please open the alarm").say(Sentence(Told.SERVER_ERROR, 500)))
        assertTrue(translations.isEmpty())
    }

    @Test fun guidanceTakesThePhonesLanguageWithoutDetectorOrModel() {
        val connecting = Sentence(Told.CONNECTING)
        assertEquals("연결 중...", wording("ko-KR", "please open the alarm").atOnce(connecting))
        assertEquals("Connecting...", wording("ja-JP").atOnce(connecting))
        assertTrue(shown.isEmpty() && translations.isEmpty())
    }

    @Test fun aThirdLanguageIsTranslatedFromEnglishByTheModel() {
        assertEquals("번역", wording("ja-JP").say(Sentence(Told.APP_UNCONFIRMED, "Maps")))
        assertEquals(listOf("ja-JP" to "I couldn’t confirm that the ‘Maps’ app opened."), translations)
    }

    @Test fun englishStandsInWhenNoServerTranslates() {
        assertEquals("Which app should I open? Please tell me its name.", wording("ja-JP", translated = null).say(Sentence(Told.WHICH_APP)))
        assertEquals(1, translations.size)
        // Told that the server does not answer, nobody is asked, also inside another sentence.
        assertEquals("Connect to Tailscale first.", wording("ja-JP").say(ServerFailure(Sentence(Told.SERVER_OFFLINE))))
        assertEquals("The server took too long to answer. Tell me again what to do from here.",
            wording("ja-JP").say(Sentence(Told.ASK_AGAIN_HERE, Sentence(Told.SERVER_TIMEOUT))))
        // Nor when it refuses the key or fails: it would have to translate that itself.
        assertEquals("The server didn’t accept the API key.", wording("ja-JP").say(ServerFailure(Sentence(Told.SERVER_KEY), 401)))
        assertEquals("The server answered with an error (HTTP 500).", wording("ja-JP").say(ServerFailure(Sentence(Told.SERVER_ERROR, 500), 500)))
        assertEquals(1, translations.size)
    }

    @Test fun everySentenceIsInBothLanguagesWithTheSamePlaceholders() {
        val english = shipped("values")
        val korean = shipped("values-ko")
        val names = Told.entries.map { resourceName(it.id) }.toSet()
        assertEquals(Told.entries.size, names.size)
        assertEquals(names, english.keys)
        assertEquals(names, korean.keys)
        // Nothing else is translated: menus and settings stay English on a Korean phone.
        assertEquals(listOf("told.xml"), File("src/main/res/values-ko").list()!!.toList())
        val placeholder = Regex("%\\d+\\$[sd]")
        for (name in names) assertEquals(name, placeholder.findAll(english.getValue(name)).map { it.value }.sorted().toList(),
            placeholder.findAll(korean.getValue(name)).map { it.value }.sorted().toList())
    }

    @Test fun aRequestThatNeedsNoWordsAsksForNone() {
        val view = JSONObject().put("look", 1).put("app", "시계").put("package", "app.clock").put("image", "x")
            .put("elements", JSONArray()).put("texts", JSONArray())
        assertNull(Agent({ order -> if (order.getString("op") == "apps") JSONObject().put("apps", JSONArray()) else view },
            { m, _ -> if (m.getJSONObject(0).getString("content").startsWith("Decide what the owner wants")) "TASK"
                else if (m.getJSONObject(0).getString("content").startsWith("Independently check")) "VERIFIED" else "done" },
            phrase = { throw AssertionError("nothing was to be said") }).run("알람 꺼 줘"))
    }
}

package inc.`fun`.joyride

import android.content.res.Resources
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** The language of what Joy tells, with Android's own detector and the app's own resources. */
class LanguageTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val context = driver.targetContext

    /** A request and the language it is answered in on a Korean and on an English phone. */
    private class Case(val words: String, val onKorean: String, val onEnglish: String)

    private fun korean(words: String) = Case(words, "ko", "ko")
    private fun english(words: String) = Case(words, "en", "en")
    private fun japanese(words: String) = Case(words, "ja", "ja")
    private fun german(words: String) = Case(words, "de", "de")
    /** A name alone, or too little to tell: the phone's language. */
    private fun phones(words: String) = Case(words, "ko", "en")

    private val cases = listOf(
        korean("알람 꺼 줘"), korean("오늘 날씨 알려 줘"), korean("엄마한테 전화해 줘"), korean("설정 열어 줘"), korean("노래 틀어 줘"),
        korean("Google Play Store 열어 줘"), korean("YouTube Music에서 노래 틀어 줘"), korean("wifi 설정 열어 줘"), korean("KakaoTalk으로 메시지 보내 줘"),
        phones("Netflix 틀어"),
        english("Turn off the alarm."), english("Open the settings and turn on dark mode."), english("What is the weather today?"), english("Call my mother please."),
        japanese("アラームを止めてください"), japanese("今日の天気を教えてください"), japanese("設定を開いてください"),
        german("Mach bitte den Wecker aus."), german("Wie wird das Wetter morgen?"), german("Öffne bitte die Einstellungen."),
        phones("YouTube Music"), phones("Google Play Store"), phones("Spotify"), phones("Netflix"), phones("카카오톡"))

    @Test fun androidsDetectorLeavesEachRequestInItsLanguage() {
        val table = StringBuilder("\nrequest | detector on the whole request | shown to the detector | on ko-KR | on en-US\n")
        val faults = mutableListOf<String>()
        fun told(found: Pair<String, Float>?) = found?.let { "${it.first} ${"%.2f".format(java.util.Locale.ROOT, it.second)}" } ?: "nothing"
        for (case in cases) {
            var shown = "-"
            val answered = listOf("ko-KR" to case.onKorean, "en-US" to case.onEnglish).map { (phone, expected) ->
                val language = requestLanguage(case.words, phone) { text -> context.detectLanguage(text).also { shown = "$text: ${told(it)}" } }
                if (language.substringBefore('-') != expected) faults += "${case.words} on $phone: $language, not $expected"
                language
            }
            table.append("${case.words} | ${told(context.detectLanguage(case.words))} | $shown | ${answered[0]} | ${answered[1]}\n")
        }
        driver.sendStatus(0, Bundle().apply { putString("stream", table.toString()) })
        assertEquals(emptyList<String>(), faults)
    }

    @Test fun theSentencesAreTheAppsOwnInEitherLanguageAndTheMenusStayEnglish() {
        val item = Sentence(Told.PRESS_ITEM, "설정")
        assertEquals("이 화면은 제가 대신 누를 수 없어요. ‘설정’ 항목을 직접 눌러 주세요.", context.written("ko", item))
        assertEquals("I can’t press on this screen for you. Please press ‘설정’ yourself.", context.written("en", item))
        val korean = Resources.getSystem().configuration.locales[0].language == "ko"
        assertEquals(if (korean) "연결 중..." else "Connecting...", context.atOnce(Told.CONNECTING))
        assertEquals(if (korean) "Veloride가 실행 중이에요" else "Veloride is active", context.atOnce(Told.SESSION_ACTIVE))
        assertEquals("Start Veloride", context.getString(R.string.start_voice))
    }
}

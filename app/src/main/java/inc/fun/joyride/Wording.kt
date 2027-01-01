package inc.`fun`.joyride

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import inc.`fun`.joyride.skydive.Replay
import org.json.JSONArray
import org.json.JSONObject
import java.lang.Character.UnicodeScript
import java.util.Locale

/**
 * A sentence Veloride itself tells its owner; res/values/told.xml has it in English and res/values-ko/told.xml in Korean.
 * [unanswered]: it tells that the server does not serve, so no model there is asked to put it into another language.
 */
internal enum class Told(val id: Int, val unanswered: Boolean = false) {
    SERVER_OFFLINE(R.string.told_server_offline, unanswered = true),
    SERVER_OUTSIDE(R.string.told_server_outside, unanswered = true),
    SERVER_TIMEOUT(R.string.told_server_timeout, unanswered = true),
    SERVER_UNREACHABLE(R.string.told_server_unreachable, unanswered = true),
    SERVER_KEY(R.string.told_server_key, unanswered = true), SERVER_ERROR(R.string.told_server_error, unanswered = true),
    UNFINISHED_ANSWER(R.string.told_unfinished_answer),
    UNREADABLE_ANSWER(R.string.told_unreadable_answer), UNREADABLE_SPEECH(R.string.told_unreadable_speech),
    TAILNET_DOWN(R.string.told_tailnet_down, unanswered = true), WENT_WRONG(R.string.told_went_wrong), ECHO(R.string.told_echo),
    MISHEARD(R.string.told_misheard), CHANGE_DROPPED(R.string.told_change_dropped), ASK_AGAIN_HERE(R.string.told_ask_again_here),
    COUNT_UNSURE(R.string.told_count_unsure), WHICH_APP(R.string.told_which_app), NO_APP_LIST(R.string.told_no_app_list),
    APP_UNDECIDED(R.string.told_app_undecided), APP_UNCONFIRMED(R.string.told_app_unconfirmed),
    NOWHERE_TO_CHECK(R.string.told_nowhere_to_check), WAIT_TIMED_OUT(R.string.told_wait_timed_out),
    EDIT_UNSURE(R.string.told_edit_unsure), TARGET_UNSURE(R.string.told_target_unsure),
    NOTHING_CHANGED(R.string.told_nothing_changed), RESULT_UNCONFIRMED(R.string.told_result_unconfirmed),
    WHICH_BUTTON(R.string.told_which_button), PRESS_UNCONFIRMED(R.string.told_press_unconfirmed),
    PRESS_THE_REST(R.string.told_press_the_rest), NO_WAY(R.string.told_no_way), NOT_FOUND_IN(R.string.told_not_found_in),
    PRESS_ITEM(R.string.told_press_item), PRESS_YOURSELF(R.string.told_press_yourself),
    SHARING_ENDED(R.string.told_sharing_ended), PHONE_LOCKED(R.string.told_phone_locked),
    SYSTEM_PROMPT(R.string.told_system_prompt), OWN_SCREEN(R.string.told_own_screen),
    UNREADABLE_SCREEN(R.string.told_unreadable_screen), UNREADABLE_WINDOW(R.string.told_unreadable_window),
    CHECKING_REPLY(R.string.checking_reply),
    ENDED_LOCKED(R.string.ended_locked), ENDED_TAKEN(R.string.ended_taken), ENDED_MICROPHONE(R.string.ended_microphone),
    SHARE_ENDED(R.string.share_ended), PILL_TIMEOUT(R.string.pill_timeout),
    CONNECTING(R.string.told_connecting), SHARE_FAILED(R.string.share_failed),
    SESSION_ACTIVE(R.string.session_active), LISTENING_STOP(R.string.listening_stop), LISTENING_CHANNEL(R.string.listening_channel),
}

/** [told] with what goes into it: names, numbers or another sentence. */
internal class Sentence(val told: Told, vararg val args: Any) {
    val unanswered: Boolean get() = told.unanswered || args.any { it is Sentence && it.unanswered }
}

/** Written without spaces between words: one of them may be a whole sentence. */
private val unspaced = setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA)
private val spaces = Regex("\\s+")
/** How sure the detector has to be before the phone's language is left. */
private const val SURE = .8f

/**
 * The language to tell the owner something in, as a tag: the [phone]'s, unless [detect] is sure that [words] are in
 * another one. A name alone says nothing of a language, and neither do foreign names inside a sentence.
 */
internal fun requestLanguage(words: String, phone: String, detect: (String) -> Pair<String, Float>?): String {
    val (other, latin) = words.split(spaces).filter { it.any(Char::isLetter) }
        .partition { word -> word.any { it.isLetter() && UnicodeScript.of(it.code) != UnicodeScript.LATIN } }
    // Names are written with a capital.
    val plain = latin.count { it.first(Char::isLetter).isLowerCase() }
    val sentence = when {
        // More plain words than words in another script: the sentence is theirs, and the others are names in it.
        plain > other.size -> latin.takeIf { it.size > 1 }
        other.size > 1 -> other
        else -> other.takeIf { it.singleOrNull()?.count { c -> UnicodeScript.of(c.code) in unspaced }?.let { n -> n >= 5 } == true }
    } ?: return phone
    val (found, sure) = detect(sentence.joinToString(" ")) ?: return phone
    return if (sure < SURE || Locale.forLanguageTag(found).language == Locale.forLanguageTag(phone).language) phone else found
}

private const val TRANSLATE = """A phone assistant has this to tell its owner. Put the sentence into the language named, short and polite. Keep names, numbers and anything in quotes exactly as written. Reply with the translation only."""

internal fun translation(english: String, language: String): JSONArray = JSONArray()
    .put(JSONObject().put("role", "system").put("content", TRANSLATE))
    .put(JSONObject().put("role", "user")
        .put("content", "Language: ${Locale.forLanguageTag(language).getDisplayName(Locale.ENGLISH)}\nSentence: $english"))

/** What is said about one request. Blocks: it may ask the detector and the model, so it is not for the main thread. */
internal class Wording(
    private val phone: String,
    private val words: () -> String,
    private val detect: (String) -> Pair<String, Float>?,
    /** The sentence as the app has it in a language. */
    private val written: (String, Sentence) -> String,
    /** English put into another language, or null when that cannot be had. */
    private val translate: (String, String) -> String?
) {
    fun say(sentence: Sentence): String {
        val language = requestLanguage(words(), phone, detect)
        val code = Locale.forLanguageTag(language).language
        if (code == "ko") return written("ko", sentence)
        val english = written("en", sentence)
        return if (code == "en" || sentence.unanswered) english else translate(english, language) ?: english
    }

    /** Without finding anything out: in the phone's language, as far as the app has it. */
    fun atOnce(sentence: Sentence) = written(if (Locale.forLanguageTag(phone).language == "ko") "ko" else "en", sentence)

    /** A failure as he is told of it. */
    fun say(failure: ServerFailure) = failure.sentence?.let(::say) ?: failure.message.orEmpty()
}

internal fun Context.written(language: String, sentence: Sentence): String {
    val there = createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) })
    val args = sentence.args.map { if (it is Sentence) written(language, it) else it }
    return there.getString(sentence.told.id, *args.toTypedArray())
}

/** Android's on-device detector: the likeliest language of [text] and how sure it is. Blocks. */
internal fun Context.detectLanguage(text: String): Pair<String, Float>? = runCatching {
    val found = getSystemService(TextClassificationManager::class.java).textClassifier
        .detectLanguage(TextLanguage.Request.Builder(text).build())
    val likeliest = if (found.localeHypothesisCount > 0) found.getLocale(0) else null
    likeliest?.takeUnless { it.language.isEmpty() || it.language == "und" }?.let { it.toLanguageTag() to found.getConfidenceScore(it) }
}.getOrNull()

/**
 * For what is said about [words]; with none, in the phone's first language. A translation goes into [trace], the request it
 * is said to, and is cancelled with [calls].
 */
internal fun Context.wording(trace: Replay.Trace?, calls: VoiceCall? = null, words: () -> String) =
    Wording(Resources.getSystem().configuration.locales[0].toLanguageTag(), words,
        ::detectLanguage, ::written) { english, language -> ModelServer(this, trace, calls).translate(english, language) }

/** Guidance that no request tells a language of: in the phone's first one, with no detector or model. */
internal fun Context.atOnce(told: Told) = wording(null) { "" }.atOnce(Sentence(told))

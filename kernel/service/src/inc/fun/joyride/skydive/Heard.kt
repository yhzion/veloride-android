package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** What a sentence means for the request that is being carried out. */
internal enum class Heard { NEW, MORE, STOP, NONE }

private const val SORT = """Sentences heard by the microphone of a phone whose assistant carries out what its owner says. Sort each into one word.
NEW: a wish or a question an assistant can take up: open, find, go somewhere, change, start, stop, calculate or tell something.
MORE: only while it is working: corrects, narrows or continues what it is working on, or tells how to get on with it, such as closing what is in the way.
STOP: only while it is working: it shall stop that.
NONE: anything else: an announcement or advertisement from a loudspeaker, a remark to somebody else, thanks, a goodbye, a single sound.
A wish is said to somebody who shall do it; an announcement tells what is happening or what the driver or viewer shall do."""

/** Made up, like the screens in the examples for the next step: at work on, heard, meaning. */
private val SORTED = listOf(
    Triple(null, "노래 꺼 줘.", Heard.NEW),
    Triple("노래 찾아 줘", "다음은 날씨입니다.", Heard.NONE),
    Triple("운동화 찾아 줘", "검은색으로.", Heard.MORE),
    Triple("운동화 찾아 줘", "감사합니다.", Heard.NONE),
    Triple(null, "이번 역은 시청입니다.", Heard.NONE),
    Triple("운동화 찾아 줘", "됐어, 그만.", Heard.STOP),
    Triple("운동화 찾아 줘", "내일 날씨 어때?", Heard.NEW),
    Triple(null, "사진 보여 줘.", Heard.NEW),
    Triple("운동화 찾아 줘", "그거 말고 위에 거.", Heard.MORE),
    Triple(null, "여보세요, 어디야?", Heard.NONE),
    Triple("운동화 찾아 줘", "팝업 먼저 닫아 줘.", Heard.MORE),
    Triple(null, "학교로 가자.", Heard.NEW),
)

/**
 * The microphone also hears the phone's own loudspeaker and other people, and the recognizer makes up words for mere
 * sounds: whether [text] was said to Joy, who may be at work on [request], is for the model to tell.
 */
internal fun sort(text: String, request: String?, ask: (JSONArray) -> String): Heard {
    fun turn(request: String?, text: String) = "Working on: ${request ?: "nothing"}\nHeard: $text"
    val all = JSONArray().put(JSONObject().put("role", "system").put("content", SORT))
    for ((job, said, meaning) in SORTED) all.put(JSONObject().put("role", "user").put("content", turn(job, said)))
        .put(JSONObject().put("role", "assistant").put("content", meaning.name))
    all.put(JSONObject().put("role", "user").put("content", turn(request, text)))
    val word = ask(all).trim().takeWhile(Char::isLetter).uppercase()
    val meaning = Heard.entries.firstOrNull { it.name == word } ?: Heard.NONE
    return if (request != null) meaning else when (meaning) {
        Heard.MORE -> Heard.NEW
        Heard.STOP -> Heard.NONE
        else -> meaning
    }
}

/** A request and what its owner has added to it since. */
internal class Asked(val first: String) {
    private val added = CopyOnWriteArrayList<String>()
    val words: String get() = first + added.joinToString("") { "\nWhile you were at it he added: $it" }

    fun add(text: String) { added += text }
}

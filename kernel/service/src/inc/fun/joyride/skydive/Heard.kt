package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** What a sentence means for the request that is being carried out. */
internal enum class Heard { NEW, MORE, STOP, NONE }

private const val SORT = """Sentences heard by the microphone of a phone whose assistant carries out what its owner says. The assistant is called Joy (조이). Sort each into one word.
NEW: a wish or a question an assistant can take up: open, find, go somewhere, change, start, stop, calculate or tell something. Also while it is working: something else shall be done, or something else shall stop, such as the sound, a call or a video.
MORE: only while it is working: corrects, narrows or continues what it is working on, or tells how to get on with it, such as closing what is in the way.
STOP: only while it is working: it shall stop that.
NONE: anything else: an announcement or advertisement from a loudspeaker, a remark to somebody else, words to an assistant with another name, thanks, a goodbye, a single sound.
A wish is said to somebody who shall do it; an announcement tells what is happening or what the driver or viewer shall do. Where several sentences were heard at once and one of them counts, sort by that one."""

/** Made up, like the screens in the examples for the next step: at work on, heard, meaning. */
private val SORTED = listOf(
    Triple(null, "노래 꺼 줘.", Heard.NEW),
    Triple("노래 찾아 줘", "다음은 날씨입니다.", Heard.NONE),
    Triple("운동화 찾아 줘", "검은색으로.", Heard.MORE),
    Triple("운동화 찾아 줘", "감사합니다.", Heard.NONE),
    Triple(null, "이번 역은 시청입니다.", Heard.NONE),
    Triple("운동화 찾아 줘", "됐어, 그만.", Heard.STOP),
    Triple("운동화 찾아 줘", "내일 날씨 어때?", Heard.NEW),
    Triple(null, "루나야, 알람 켜 줘.", Heard.NONE),
    Triple("운동화 찾아 줘", "헤이 루나 불 켜 줘.", Heard.NONE),
    Triple("운동화 찾아 줘", "루나야 메모 적어 줘.", Heard.NONE),
    Triple(null, "계산기.", Heard.NEW),
    Triple(null, "사진 보여 줘.", Heard.NEW),
    Triple("운동화 찾아 줘", "그거 말고 위에 거.", Heard.MORE),
    Triple("운동화 찾아 줘", "양말도 한 켤레 더.", Heard.MORE),
    Triple("운동화 찾아 줘", "라디오 좀 꺼.", Heard.NEW),
    Triple("운동화 찾아 줘", "이 노래 멈춰.", Heard.NEW),
    Triple(null, "여보세요, 어디야?", Heard.NONE),
    Triple("운동화 찾아 줘", "팝업 먼저 닫아 줘.", Heard.MORE),
    Triple("운동화 찾아 줘", "됐어.", Heard.STOP),
    Triple("운동화 찾아 줘", "이번 역은 시청입니다. 이제 그만해.", Heard.STOP),
    Triple(null, "학교로 가자.", Heard.NEW),
)

private const val OPENED = """A phone assistant has just brought an app to the front for its owner and done nothing in it yet. Was that all he asked for? One word.
ALL: he only wanted an app opened, started or shown. Its name may look wrong, because the request was heard by a microphone.
MORE: something is still to be done, found, played, switched, changed or told, in this app or elsewhere, or the app is to be closed, ended or removed."""

/** Made up: request, app in front, whether that was all. */
private val WERE_ALL = listOf(
    Triple("라디오 켜 줘", "라디오", true),
    Triple("라디오에서 뉴스 틀어 줘", "라디오", false),
    Triple("나디오 실행해 줘", "라디오", true),
    Triple("노트 열고 새 메모 써 줘", "노트", false),
    Triple("소리 줄여 줘", "설정", false),
    Triple("노트 앱 좀 띄워 줘", "노트", true),
    Triple("비행기 모드 켜 줘", "설정", false),
    Triple("녹음 시작해 줘", "녹음기", false),
    Triple("녹은기 켜", "녹음기", true),
    Triple("두 번째 메모 열어 줘", "노트", false),
    Triple("새 메모 있어?", "노트", false),
    Triple("Open Notes", "노트", true),
    Triple("나디오 꺼 줘", "라디오", false),
    Triple("노트 여러 종", "노트", true),
    Triple("노트 닫아", "노트", false),
)

/** What the model answers to [case] by [rules] and [examples] of cases with their answers. */
internal fun answer(rules: String, examples: List<Pair<String, String>>, case: String, ask: (JSONArray) -> String): String {
    val all = JSONArray().put(JSONObject().put("role", "system").put("content", rules))
    for ((example, answer) in examples) all.put(JSONObject().put("role", "user").put("content", example))
        .put(JSONObject().put("role", "assistant").put("content", answer))
    return ask(all.put(JSONObject().put("role", "user").put("content", case))).trim()
}

/** The same where the answer is one word. */
private fun word(rules: String, examples: List<Pair<String, String>>, case: String, ask: (JSONArray) -> String) =
    answer(rules, examples, case, ask).takeWhile(Char::isLetter).uppercase()

/**
 * The microphone also hears the phone's own loudspeaker and other people, and the recognizer makes up words for mere
 * sounds: whether [text] was said to Joy, who may be at work on [request], is for the model to tell.
 */
internal fun sort(text: String, request: String?, ask: (JSONArray) -> String): Heard {
    fun case(request: String?, text: String) = "Working on: ${request ?: "nothing"}\nHeard: $text"
    val word = word(SORT, SORTED.map { (job, said, meaning) -> case(job, said) to meaning.name }, case(request, text), ask)
    val meaning = Heard.entries.firstOrNull { it.name == word } ?: Heard.NONE
    return if (request != null) meaning else when (meaning) {
        Heard.MORE -> Heard.NEW
        Heard.STOP -> Heard.NONE
        else -> meaning
    }
}

/**
 * Whether [request] is fulfilled now that [app] is in front. Asked for on its own, because a name that was misheard is
 * looked for inside the app otherwise.
 */
internal fun onlyOpened(request: String, app: String, ask: (JSONArray) -> String): Boolean {
    fun case(request: String, app: String) = "Request: $request\nApp in front: $app"
    return word(OPENED, WERE_ALL.map { (wish, front, all) -> case(wish, front) to if (all) "ALL" else "MORE" }, case(request, app), ask) == "ALL"
}

private const val PRESSED = """A phone assistant has pressed a button for its owner, and it worked each time. Was that all he asked for? One word.
ALL: the request is fulfilled by that many presses. One more, a little more, or the next one: that is one press.
MORE: he asked for more presses than that, for a certain value or for the end of something, or the button was only a step on the way to what he asked for."""

private class Presses(val request: String, val button: String, val times: Int, val all: Boolean = false) {
    override fun toString() = "Request: $request\nButton: $button\nPressed: $times time" + if (times == 1) "" else "s"
}

/** Made up as well. */
private val WERE_ENOUGH = listOf(
    Presses("다음 역 알려 줘", "다음", 1, true),
    Presses("두 줄 내려 줘", "아래", 1, false),
    Presses("두 줄 내려 줘", "아래", 2, true),
    Presses("편지 보여 줘", "건너뛰기", 1, false),
    Presses("글자 조금 더 크게", "크게", 1, true),
    Presses("맨 앞으로 가 줘", "앞으로", 3, false),
    Presses("500 눌러 줘", "0", 1, false),
    Presses("채널 30번으로 돌려 줘", "채널 올리기", 4, false),
    Presses("다섯 칸 옮겨 줘", "오른쪽", 3, false),
    Presses("다섯 칸 옮겨 줘", "오른쪽", 5, true),
    Presses("한 번 더", "되감기", 1, true),
    Presses("그림자 없애 줘", "닫기", 2, false),
)

/** Whether pressing [button] that often was all of [request]. Asked before it is pressed once more. */
internal fun pressedEnough(request: String, button: String, times: Int, ask: (JSONArray) -> String) =
    word(PRESSED, WERE_ENOUGH.map { "$it" to if (it.all) "ALL" else "MORE" }, "${Presses(request, button, times)}", ask) == "ALL"

private const val JOINED = """The owner of a phone asked its assistant for something, and that is over. Now he says a sentence that refers to it. Write the request that he means now, complete in itself, in his language and as short as he would say it.
Keep his own words, names and numbers. Ask only for what is to be done now, not again for what was done. Only the request, nothing else."""

private class Following(val request: String, val reply: String?, val said: String, val whole: String = "") {
    override fun toString() = "He asked: $request\nAnswer: ${reply ?: "(done)"}\nNow he says: $said"
}

/** Made up as well. */
private val WERE_JOINED = listOf(
    Following("운동화 찾아 줘", null, "흰색으로", "흰색 운동화 찾아 줘"),
    Following("아침 약 먹으라고 적어 줘", null, "저녁 것도", "저녁 약 먹으라고 적어 줘"),
    Following("글자 크게 해 줘", null, "조금만 더", "글자 조금 더 크게 해 줘"),
    Following("은영이 사진 보여 줘", "이은영과 박은영이 있어요. 누구를 볼까요?", "박은영", "박은영 사진 보여 줘"),
    Following("학교로 가자", null, "아니 도서관", "도서관으로 가자"),
    Following("영수증 찾아 줘", "못 찾았어요.", "메일에서 찾아 봐", "메일에서 영수증 찾아 줘"),
    Following("라디오 켜 줘", "서버가 응답하지 않아요.", "다시 해 봐", "라디오 켜 줘"),
)

/** What [text] asks for after [before] has ended: a request of its own, so that nothing finished is done twice. */
internal fun joined(text: String, before: Asked, ask: (JSONArray) -> String) =
    answer(JOINED, WERE_JOINED.map { "$it" to it.whole }, "${Following(before.words, before.reply, text)}", ask).ifEmpty { text }

/** A request and what its owner has added to it since. */
internal class Asked(val first: String) {
    private val added = CopyOnWriteArrayList<String>()
    val words: String get() = first + added.joinToString("") { "\nWhile you were at it he added: $it" }
    /** Nothing can be added any more: what he says about it now is another request. */
    var ended = false
        private set
    var reply: String? = null
        private set

    fun add(text: String) { added += text }

    /** It is over, with [message] for him, or none when it was simply done. */
    fun end(message: String?) {
        reply = message
        ended = true
    }
}

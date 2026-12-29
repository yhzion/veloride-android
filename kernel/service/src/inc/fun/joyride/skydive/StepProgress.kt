package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject

/** Vetoes only, scoped to one revision. Agent must independently verify the whole wish on a fresh look. */
internal class StepProgress(val wish: String) {
    private val dismissal = hide.findAll(wish).lastOrNull()
    private val keepOpen = negated.containsMatchIn(wish)
    val requestsDismissal = dismissal != null && !keepOpen
    private val rest = dismissal?.let { wish.removeRange(it.range) }
    private val alone = requestsDismissal && rest != null && polite.matches(rest.trim())
    private val alsoBack = requestsDismissal && rest != null && goBack.containsMatchIn(rest)
    private val laterFocus = focus.containsMatchIn(dismissal?.let { wish.substring(it.range.last + 1) } ?: wish)
    val needsHidden = requestsDismissal && !laterFocus
    private data class Move(val from: String, val to: String, val key: String)
    private var last: Move? = null
    private var returned: Move? = null
    private val adjusted = mutableSetOf<Pair<String, Int>>()

    /** A visible IME is evidence by itself; only its absence needs a complete, settled look. */
    private fun keyboard(view: JSONObject): KeyboardState {
        if (view.opt("look") !is Int || unavailable.any(view::has)) return KeyboardState.UNKNOWN
        val state = KeyboardState.entries.firstOrNull { it.name == view.opt("keyboard") } ?: KeyboardState.UNKNOWN
        if (state == KeyboardState.HIDDEN && (view.opt("incomplete") != false || view.optBoolean("restless")))
            return KeyboardState.UNKNOWN
        return state
    }

    fun dismissed(view: JSONObject) = requestsDismissal && keyboard(view) == KeyboardState.HIDDEN

    /** Only constrain an existing proposal. Hands must still recheck the live IME at dispatch. */
    fun constrainBack(view: JSONObject, step: Step): String? {
        if (step.order.optString("do") != "back") return null
        val state = keyboard(view)
        if (keepOpen && state != KeyboardState.HIDDEN) return "Back could dismiss the keyboard against the request."
        val flagged = step.order.optBoolean("dismissKeyboard")
        if (!requestsDismissal && !flagged) return null
        if (state == KeyboardState.SHOWN) step.order.put("dismissKeyboard", true)
        else if (flagged || state != KeyboardState.HIDDEN || !alsoBack)
            return "Back could leave the screen. Check the keyboard again."
        return null
    }

    /** Call on the final proposed batch, before delivery. A null result grants no authority. */
    fun refusal(view: JSONObject, steps: List<Step>): String? {
        if (steps.size > 1 && steps.any { it.order.optString("do") == "back" }) return "Check the screen before Back."
        val scene = scene(view)
        for (step in steps) {
            constrainBack(view, step)?.let { return it }
            val action = step.order.optString("do")
            val id = step.order.optInt("id")
            val input = view.optJSONArray("elements")?.optJSONObject(id - 1)?.optString("role") == "input"
            val focuses = action in edits || action in touches && (input || step.order.has("x"))
            if (alone && action != "wait" && keyboard(view) != KeyboardState.SHOWN)
                return "Avoid reopening the keyboard. Check the remaining request."
            if (scene == null) continue
            if (step.button != null && (scene to id) in adjusted) return "This adjustment already changed the value. Check the remaining request."
            val loop = returned
            if (loop != null && loop.from == scene && loop.key == key(step) && !(focuses && laterFocus))
                return "This action led back to the same state. Check the result or use another route."
        }
        return null
    }

    /** Only attribute a transition to a single confirmed delivery with two distinct observations. */
    fun record(before: JSONObject, did: List<Step>, after: JSONObject) {
        val prior = last
        last = null
        returned = null
        val step = did.singleOrNull() ?: return
        if (after.opt("did") != 1 || before.opt("look") == after.opt("look") || after.has("ready")) return
        val old = scene(before) ?: return
        val now = scene(after) ?: return
        if (old == now) return
        if (Adjustment.observed(step, before, after, allowAsk = true) != null) {
            if (singleChange(before, after)) adjusted += now to step.order.getInt("id")
            return
        }
        val key = key(step) ?: return
        if (before.opt("keyboard") == after.opt("keyboard") &&
            (before.opt("scrollable") != false || after.opt("scrollable") != false)) return
        if (prior != null && prior.from == now && prior.to == old &&
            !(prior.key == key && quantity.containsMatchIn(small.replace(wish, "")))) returned = prior
        last = Move(old, now, key)
    }

    // Compare actual controls, values and window context. Never retain a frame or a delivery token.
    private fun scene(view: JSONObject): String? {
        if (keyboard(view) == KeyboardState.UNKNOWN || view.opt("incomplete") != false || view.optBoolean("restless") ||
            view.opt("truncated") != false || context.any { view.isNull(it) }) return null
        return JSONArray(context.map { view.get(it) }).toString()
    }

    private fun key(step: Step): String? = when (step.order.optString("do")) {
        "back" -> "back"
        "tap" -> if (step.button == null && !step.order.has("x")) null else
            "tap ${step.order.optInt("id")} ${step.order.optInt("x")} ${step.order.optInt("y")}"
        else -> null
    }

    // Adjustment.observed has established one comparable slider and a real, in-range delta.
    private fun singleChange(before: JSONObject, after: JSONObject): Boolean {
        val parts = split.split(wish)
        if (parts.size < 2) return false
        fun slider(view: JSONObject) = view.list("elements").single { it.getString("role") == "slider" }
        fun value(view: JSONObject) = slider(view).getString("state").substringAfterLast(' ').toDouble()
        val direction = if (value(after) > value(before)) up else down
        val part = parts.singleOrNull(direction::containsMatchIn) ?: return false
        val subject = slider(before).optString("head")
        if (subject.isNotBlank() && subject in wish && subject !in part) return false
        return small.containsMatchIn(wish) && !quantity.containsMatchIn(small.replace(part, ""))
    }

    private companion object {
        val context = listOf("package", "app", "window", "windows", "keyboard", "scrollable", "notificationPanel", "elements", "texts")
        val unavailable = listOf("unseen", "error", "self", "refused", "doubt")
        val edits = setOf("type", "append", "delete")
        val touches = setOf("tap", "hold", "double")
        const val IME = "(?:키보드|자판)(?:를|을|은|는|이|가|만|도)?\\s*(?:좀\\s*)?"
        const val STUCK = "(?:안\\s*(?:내려가|닫히|닫혀|숨겨지|숨겨져|접히|접혀|꺼지|꺼져|치워지|치워져|없어지|없어져|사라지|사라져)[가-힣]*[,\\s]*(?:좀\\s*)?)?"
        const val HIDE_STEM = "(?:내리|내려(?!가|와)|닫(?!히|혀|혔)|숨기|숨겨(?!지|져|졌)|접(?!히|혀|혔)|끄|꺼(?!내|지|져|졌)|치우|치워(?!지|져|졌)|없애)"
        val hide = Regex("${IME}${STUCK}(?:내려(?!가|와)|내리고|내렸다가|내린|닫아|닫고|닫은|숨겨(?!지|져|졌)|숨기고|숨긴|접어|접고|접은|꺼(?!내|지|져|졌)|끄고|치워(?!지|져|졌)|치우고|없애|없애고|안\\s*보이게(?:\\s*(?:좀\\s*)?(?:해|하고|한))?)|" +
            "\\b(?:hide|dismiss|close) (?:the |my )?keyboard\\b", RegexOption.IGNORE_CASE)
        val negated = Regex("${IME}(?:안\\s*${HIDE_STEM}|(?:${HIDE_STEM}(?:아|어)?|안\\s*보이게\\s*[하해])(?:\\s*주)?지\\s*(?:마|말|않))|" +
            "(?:don't|do not|never) (?:hide|dismiss|close) (?:the |my )?keyboard", RegexOption.IGNORE_CASE)
        val polite = Regex("(?:줘|주세요|줘요|봐|please)?[.!?]*", RegexOption.IGNORE_CASE)
        val goBack = Regex("뒤로|뒤\\s*화면|이전|돌아가|(?<![가-힣])나가|빠져나|\\b(?:back|previous|return)\\b", RegexOption.IGNORE_CASE)
        val focus = Regex("입력(?!창|란|하지|한|된)|타이핑|써|적어|포커스|초점|커서|(?:창|란|필드|칸).{0,10}(?:눌|누르|탭|터치|선택)(?!지|하지)|" +
            "(?:(?:키보드|자판).{0,8}|^\\s*다시\\s*)(?:열|올려|띄워|켜|꺼내)(?!지)|\\b(?:type|enter|refocus|focus|show the keyboard)\\b", RegexOption.IGNORE_CASE)
        val split = Regex("고\\s+|,|그리고|\\b(?:and|then)\\b", RegexOption.IGNORE_CASE)
        val up = Regex("올리|올려|높이|높여|키우|키워|크게|increase|raise|\\bup\\b", RegexOption.IGNORE_CASE)
        val down = Regex("낮추|낮춰|내리|내려|줄이|줄여|작게|decrease|lower|down", RegexOption.IGNORE_CASE)
        val small = Regex("조금|살짝|약간|(?<![가-힣0-9])(?:한|1)\\s*(?:번|칸|단계)|a little|slightly|once|one step", RegexOption.IGNORE_CASE)
        val quantity = Regex("\\d|퍼센트|최대|최소|까지|계속|여러|번|칸|단계|twice|times|steps|until", RegexOption.IGNORE_CASE)
    }
}

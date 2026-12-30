package inc.`fun`.joyride.skydive

import org.json.JSONException
import org.json.JSONTokener

internal fun taskText(text: String): Boolean = text.length in 1..1600 && text.isNotBlank() &&
    text.none { (it.isISOControl() && it != '\n') || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } &&
    Charsets.UTF_8.newEncoder().canEncode(text)

/** Flat v1 messages only. Android's JSONObject alone accepts duplicate keys and non-JSON input. */
internal class TaskRequest private constructor(val op: String, val key: String, val id: String, val rev: Int, val text: String) {
    companion object {
        private val identifier = Regex("[0-9a-f]{32}")
        private val secret = Regex("[A-Za-z0-9_-]{43}")
        private val string = Regex(""""(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*+"""")
        private val number = Regex("0|[1-9][0-9]{0,8}")

        fun parse(frame: String): TaskRequest? {
            if (frame.length > 16384) return null
            var pos = 0
            fun skip() { while (pos < frame.length && frame[pos] in " \n\t\r") pos++ }
            fun take(c: Char): Boolean {
                skip()
                if (frame.getOrNull(pos) != c) return false
                pos++
                return true
            }
            fun token(pattern: Regex): String? {
                skip()
                val found = pattern.matchAt(frame, pos) ?: return null
                pos = found.range.last + 1
                return found.value
            }
            fun quoted(): String? {
                val raw = token(string) ?: return null
                return try { JSONTokener(raw).nextValue() as? String } catch (_: JSONException) { null }
            }
            if (!take('{')) return null
            val fields = mutableMapOf<String, Any>()
            do {
                val name = quoted() ?: return null
                if (name in fields || fields.size == 6 || !take(':')) return null
                fields[name] = quoted() ?: token(number)?.toInt() ?: return null
            } while (take(','))
            if (!take('}')) return null
            skip()
            if (pos != frame.length || fields.remove("v") != 1) return null
            val op = fields.remove("op") as? String ?: return null
            val key = fields.remove("key") as? String ?: return null
            if (!secret.matches(key)) return null
            val id = if (op == "claim") "" else (fields.remove("id") as? String)?.takeIf(identifier::matches) ?: return null
            val rev = if (op == "guide") fields.remove("rev") as? Int ?: return null else 0
            val text = when (op) {
                "start", "guide" -> (fields.remove("text") as? String)?.takeIf(::taskText) ?: return null
                "claim", "status", "cancel" -> ""
                else -> return null
            }
            if (fields.isNotEmpty()) return null
            return TaskRequest(op, key, id, rev, text)
        }
    }
}

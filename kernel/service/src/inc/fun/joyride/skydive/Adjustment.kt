package inc.`fun`.joyride.skydive

import org.json.JSONObject

/** A single observed adjustment, usable only for the very next proposal. */
internal class Adjustment private constructor(private val id: Int, private val look: Int, val label: String) {
    fun repeats(step: Step?, view: JSONObject) = view.getInt("look") == look && step?.button != null &&
        step.order.optInt("id") == id && !step.order.has("again")

    companion object {
        private val range = Regex(" *range ([-+0-9.E]+)\\.\\.([-+0-9.E]+), value ([-+0-9.E]+)")
        private val excluded = listOf("ready", "refused", "unseen", "error", "self", "toast", "doubt")

        private fun value(state: String, low: String, high: String): Double? {
            val reading = state.toDoubleOrNull() ?: return null
            val min = low.toDoubleOrNull() ?: return null
            val max = high.toDoubleOrNull() ?: return null
            return reading.takeIf { min.isFinite() && max.isFinite() && it in min..max }
        }

        private fun comparable(a: JSONObject, b: JSONObject): Boolean {
            if (a.opt("look") !is Int || b.opt("look") !is Int || a.getInt("look") == b.getInt("look") ||
                a.opt("truncated") != false || b.opt("truncated") != false ||
                a.optBoolean("restless") || b.optBoolean("restless") || excluded.any { a.has(it) || b.has(it) }) return false
            return a.opt("notificationPanel") == false && b.opt("notificationPanel") == false &&
                a.opt("window") is Number && a.opt("window") == b.opt("window") &&
                a.optJSONArray("windows") != null && a.getJSONArray("windows").toString() == b.optJSONArray("windows")?.toString() &&
                a.getString("package") == b.getString("package") && a.getString("app") == b.getString("app") &&
                a.getJSONArray("texts").toString() == b.getJSONArray("texts").toString()
        }

        fun unchanged(seen: JSONObject, fresh: JSONObject) = !fresh.has("error") && !fresh.optBoolean("repainted") &&
            comparable(seen, fresh) && seen.getJSONArray("elements").toString() == fresh.getJSONArray("elements").toString()

        fun observed(step: Step, before: JSONObject, after: JSONObject, allowAsk: Boolean = false): Adjustment? {
            if (step.button == null || !step.order.has("id") || step.order.has("again") || after.optInt("did") != 1 ||
                !comparable(before, after)) return null
            val id = step.order.getInt("id")
            val old = before.list("elements")
            val now = after.list("elements")
            val button = old[id - 1]
            val label = button.getString("head")
            if (old.size != now.size || button.getString("role") != "button" || button.optString("state").isNotEmpty() ||
                label.isBlank() || label.length > 50 || button.getString("label") != label ||
                old.count { it.getString("head").take(50) == label } != 1) return null
            val whose = Hands.whose(label)
            val doubt = button.optString("doubt")
            if (whose != Hands.JOY && !(allowAsk && whose == Hands.ASK)) return null
            if (doubt.isNotEmpty() && !(allowAsk && whose == Hands.ASK && doubt == label)) return null
            val slider = old.indices.singleOrNull { old[it].getString("role") == "slider" } ?: return null
            for (i in old.indices) {
                val a = old[i]
                val b = now[i]
                if (a.length() != b.length() || a.keys().asSequence().any { key ->
                        (key != "state" || i != slider) && a.get(key) != b.opt(key)
                    }) return null
            }
            val (_, low, high, from) = range.matchEntire(old[slider].getString("state"))?.groupValues ?: return null
            val (_, min, max, to) = range.matchEntire(now[slider].getString("state"))?.groupValues ?: return null
            if (low != min || high != max) return null
            val was = value(from, low, high) ?: return null
            val became = value(to, low, high) ?: return null
            return if (was == became) null else Adjustment(id, after.getInt("look"), label)
        }
    }
}

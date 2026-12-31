package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.R
import inc.`fun`.joyride.Sentence
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The sentences as res/values[-ko]/told.xml ships them, by resource name. */
internal fun shipped(folder: String): Map<String, String> {
    val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/told.xml")).getElementsByTagName("string")
    return List(strings.length) { strings.item(it) as Element }.associate { it.getAttribute("name") to it.textContent }
}

private val resources = R.string::class.java.fields.associate { it.getInt(null) to it.name }
internal fun resourceName(id: Int) = resources.getValue(id)

private val read = mutableMapOf<String, Map<String, String>>()

/** [sentence] as Android would give it to the app for [language]. */
internal fun written(language: String, sentence: Sentence): String {
    val words = read.getOrPut(language) { shipped(if (language == "ko") "values-ko" else "values") }
    val args = sentence.args.map { if (it is Sentence) written(language, it) else it }
    return words.getValue(resourceName(sentence.told.id)).format(*args.toTypedArray())
}

/** The agent of a phone set to Korean, which is what most tests are about. */
internal fun Agent(hands: (JSONObject) -> JSONObject, ask: (JSONArray, Boolean) -> String, record: Record? = null,
    before: List<Pair<String, List<String>>> = emptyList(), decide: ((JSONObject) -> String)? = null,
    checking: (Asked.Revision, Boolean) -> Unit = { _, _ -> }, timing: (String) -> Unit = {}) =
    Agent(hands, ask, { written("ko", it) }, record, before, decide, checking, timing = timing)

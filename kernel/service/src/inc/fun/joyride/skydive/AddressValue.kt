package inc.`fun`.joyride.skydive

import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException

internal fun addressValue(
    field: JSONObject,
    value: String,
    intent: String,
    originals: List<String>
): String {
    if (field.opt("role") != "input" || field.opt("uri") != true) return value
    val address = if (value.startsWith('“')) {
        value.removeSurrounding("“", "”")
    } else {
        value.removeSurrounding("\"")
    }
    if (!validAddress(address)) return value

    // A merged intent can introduce punctuation that the speaker never supplied.
    val turns = originals.filter { it.isNotBlank() }.ifEmpty { listOf(intent) }
    var navigate: Boolean? = null
    for ((index, turn) in turns.asReversed().withIndex()) {
        val words = addressWords(turn)
        when (quoteDirection(words)) {
            AddressQuotes.INCLUDE -> return if (value == address) "\"$address\"" else value
            AddressQuotes.OMIT -> return address
            AddressQuotes.PRESERVE -> return value
            null -> Unit
        }
        if (navigate == null) navigate = navigation(words)
        if (index == 0 && navigate == true && addressDestination.containsMatchIn(words)) {
            return address
        }
        // Quotes only delimit the address in a turn that itself asks to visit it.
        if (quotedLiteral.containsMatchIn(words) && navigation(words) != true) return value
    }
    val shouldNavigate = navigate ?: navigation(addressWords(intent))
    return if (shouldNavigate == true) address else value
}

private fun validAddress(address: String): Boolean {
    if ('“' in address || '”' in address) return false
    val uri = try {
        URI(address)
    } catch (_: URISyntaxException) {
        return false
    }
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
        uri.host != null && !uri.rawAuthority.endsWith(':') && uri.port in -1..65535
}

// Mask the entire token, including paths, queries and fragments, before reading commands.
private val addressToken = Regex(
    """(?:(?:https?://|\b[a-z0-9-]+\.[a-z0-9-]+)[^\s"“”]*|[/?#][^\s"“”]+)"""
)
private val quotedLiteral = Regex("""["“]\s*<url>\s*["”]""")
private fun addressWords(turn: String) = addressToken.replace(turn.lowercase(), "<url>")

private val literalTask = Regex(
    """검색|그대로|문자열|텍스트|입력만|정확히|(?:접속|이동|방문)하지|들어가지|열지|""" +
        """\b(?:search|look up|exact(?:ly)?|literal(?:ly)?|verbatim|as (?:is|text)|just type|""" +
        """(?:don't|do not|never) (?:open|go|visit|navigate))\b"""
)
private val typeTask = Regex("""입력|타이핑|붙여넣|적어|\b(?:type|write|paste|enter)\b""")
private val navigateTask = Regex(
    """접속|방문|이동|들어가|열어|열기|띄워|(?:^|\s)가\s*(?:줘|주세요|봐|자|$)|""" +
        """\b(?:open|visit|navigate|(?:go|browse)\s+(?:to|there)|load)\b"""
)
private val addressDestination = Regex(
    """<url>|(?:주소|사이트|링크|페이지)(?:로|에(?!서))|거기|""" +
        """\b(?:there(?!['’])|that\s+(?:address|site|link|page|url))\b"""
)

private fun navigation(words: String): Boolean? {
    if (words.indexOf("<url>") != words.lastIndexOf("<url>")) return false
    if (literalTask.containsMatchIn(words)) return false
    val move = navigateTask.findAll(words).lastOrNull()
    val type = typeTask.findAll(words).lastOrNull()
    if (type != null && (move == null || move.range.first < type.range.first)) return false
    return if (move != null) true else null
}

private enum class AddressQuotes { INCLUDE, OMIT, PRESERVE }

private val quoteName = Regex(
    """(?<![a-z0-9_])(?:(?:큰\s*|쌍)?따옴표|더블\s*쿼트|인용\s*부호|쿼테이션\s*마크|""" +
        """(?:double\s+)?(?:quotes?|quotation marks?)|unquoted|quoted)(?![a-z0-9_])"""
)
// Only a verb attached to the quote name can change its meaning. A later verb
// about the scheme (e.g. "https 빼고") has a different object.
private val afterQuote = Regex(
    """^\s*(?:으로|[은는이가을를도로만])?\s*(?:(?:양쪽에|앞뒤에|꼭|절대|모두)\s*)?(안\s*)?""" +
        """(?:(빼|뺀|떼|없이|없는|없애|제외|제거|삭제|생략|말고)|""" +
        """(?:포함|추가|넣|붙이?|감싸|묶|씌우|씌워|치|쳐|사용|쓰|써|유지|둘러싸|열고|닫고|까지|안에))""" +
        """(?:하|시켜|시키)?(지[는도]?\s*(?:마|말|않))?"""
)
private val beforeQuote = Regex(
    """\b(?:(do not|don't|don’t|never|not)\s+)?""" +
        """(?:(without|no|omit|remove|drop|strip|exclude)|""" +
        """(?:with|in|include|including|keep|use|add|wrap (?:it )?in|put (?:it )?in))\s+(?:the |any )?$"""
)

private fun quoteDirection(words: String): AddressQuotes? {
    val names = quoteName.findAll(words).toList()
    val name = names.lastOrNull() ?: return null
    val left = words.substring(0, name.range.first)
    if (left.trimEnd().endsWith("작은") || left.endsWith("single ")) return AddressQuotes.PRESERVE
    val right = words.substring(name.range.last + 1)
    val after = afterQuote.find(right)
    val before = beforeQuote.find(left)
    val omit = when {
        after != null -> (after.groups[2] != null) xor
            (after.groups[1] != null || after.groups[3] != null)
        before != null -> (before.groups[2] != null) xor (before.groups[1] != null)
        name.value == "unquoted" || left.endsWith("not ") -> true
        name.value == "quoted" || right.startsWith("로") || right.startsWith("으로") -> false
        names.size == 2 && words.substring(names.first().range.last + 1, name.range.first)
            .trim() == "<url>" -> false
        else -> return AddressQuotes.PRESERVE
    }
    return if (omit) AddressQuotes.OMIT else AddressQuotes.INCLUDE
}

package inc.`fun`.joyride.skydive

private const val HANGUL_BASE = 0xAC00

internal fun spokenVariant(heard: String, label: String): Boolean {
    val h = stripSpaces(heard) ?: return false
    val l = stripSpaces(label) ?: return false
    if (h.length != l.length) return false
    var prevHJong = 0
    var prevLJong = 0
    for (i in l.indices) {
        val hCode = h[i].code - HANGUL_BASE
        val lCode = l[i].code - HANGUL_BASE
        val hCho = hCode / 588
        val lCho = lCode / 588
        if ((hCode % 588) / 28 != (lCode % 588) / 28) return false
        if (if (i == 0) hCho != lCho else !matchesBoundary(prevLJong, lCho, prevHJong, hCho)) return false
        prevHJong = hCode % 28
        prevLJong = lCode % 28
    }
    return prevHJong == prevLJong
}

private fun stripSpaces(text: String): String? {
    if (text.length > 20) return null
    val sb = StringBuilder(text.length)
    for (ch in text) {
        if (ch in '가'..'힣') sb.append(ch) else if (ch != ' ') return null
    }
    return if (sb.length >= 2) sb.toString() else null
}

private fun matchesBoundary(lJong: Int, lCho: Int, hJong: Int, hCho: Int): Boolean {
    if (hJong == lJong && hCho == lCho) return true
    val obs = obstruentCoda(lJong)
    val postObsTense = obs >= 0 && (lCho == 0 || lCho == 3 || lCho == 7 || lCho == 9 || lCho == 12) &&
        hCho == lCho + 1 && (hJong == lJong || hJong == obs)
    val postRTense = lJong == 8 && (lCho == 3 || lCho == 9 || lCho == 12) &&
        hJong == 8 && hCho == lCho + 1
    if (postObsTense || postRTense) return true
    val nasal = if (obs == 1) 21 else if (obs == 7) 4 else if (obs == 17) 16 else -1
    val obsBeforeNasal = nasal >= 0 && (lCho == 2 || lCho == 6) && hJong == nasal && hCho == lCho
    val rNasal = lCho == 5 && hCho == 2 &&
        ((nasal >= 0 && hJong == nasal) || ((lJong == 16 || lJong == 21) && hJong == lJong))
    val liquid = ((lJong == 4 && lCho == 5) || (lJong == 8 && lCho == 2)) && hJong == 8 && hCho == 5
    return obsBeforeNasal || rNasal || liquid
}

private fun obstruentCoda(jong: Int): Int = when (jong) {
    1, 2, 3, 9, 24 -> 1       // ㄱ, ㄲ, ㄳ, ㄺ, ㅋ -> ㄱ
    7, 19, 20, 22, 23, 25 -> 7 // ㄷ, ㅅ, ㅆ, ㅈ, ㅊ, ㅌ -> ㄷ
    11, 14, 17, 18, 26 -> 17  // ㄼ, ㄿ, ㅂ, ㅄ, ㅍ -> ㅂ
    else -> -1
}

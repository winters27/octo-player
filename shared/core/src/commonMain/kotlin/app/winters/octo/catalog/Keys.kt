package app.winters.octo.catalog

import java.text.Normalizer

private val marks = "\\p{Mn}+".toRegex()
private val articles = listOf("the ", "a ", "an ")

// For matching what someone types: lowercase, accents gone.
fun searchKey(text: String): String = asciiLowerTrimmed(text)
    ?: marks.replace(Normalizer.normalize(text.trim(), Normalizer.Form.NFD), "").lowercase()

// A song's identity apart from its id: album artist, album, disc, track,
// title and length in seconds. Used to find a liked or played song again
// after the phone gives its file a new id.
fun relinkKey(albumArtist: String, album: String, disc: Int?, track: Int?, title: String, durationMs: Long): String =
    searchKey(listOf(albumArtist, album, disc ?: "", track ?: "", title, durationMs / 1000).joinToString("|"))

// For ordering lists: like searchKey, with a leading article dropped so
// "The Beatles" sorts under B.
fun sortKey(text: String): String {
    val key = searchKey(text)
    val article = articles.firstOrNull { key.startsWith(it) && key.length > it.length }
    return if (article != null) key.removePrefix(article) else key
}

// Like sortKey, with numbers ordered by value: "Vol. 2" before "Vol. 10".
// Kept apart from sortKey, which the phone stores in its catalogue.
fun naturalSortKey(text: String): String {
    val key = sortKey(text)
    var hasDigit = false
    for (i in 0 until key.length) {
        val c = key[i]
        if (c in '0'..'9') {
            hasDigit = true
            break
        }
    }
    if (!hasDigit) return key
    val out = StringBuilder(key.length + NUMBER_WIDTH)
    var i = 0
    while (i < key.length) {
        val c = key[i]
        if (c !in '0'..'9') {
            out.append(c)
            i++
        } else {
            val endRun = runEnd(key, i)
            var nonZero = i
            while (nonZero < endRun && key[nonZero] == '0') nonZero++
            val sigLen = endRun - nonZero
            for (z in sigLen until NUMBER_WIDTH) out.append('0')
            out.append(key, nonZero, endRun)
            i = endRun
        }
    }
    return out.toString()
}

private fun runEnd(text: String, start: Int): Int {
    var i = start + 1
    while (i < text.length && text[i] in '0'..'9') i++
    return i
}

private fun asciiLowerTrimmed(text: String): String? {
    var start = 0
    var end = text.length
    while (start < end && text[start] <= ' ') start++
    while (end > start && text[end - 1] <= ' ') end--
    var hasUpper = false
    for (i in start until end) {
        val code = text[i].code
        if (code >= 128) return null
        if (code in 65..90) hasUpper = true
    }
    if (!hasUpper) return if (start == 0 && end == text.length) text else text.substring(start, end)
    val chars = CharArray(end - start)
    for (i in start until end) {
        val c = text[i]
        chars[i - start] = if (c in 'A'..'Z') (c.code + 32).toChar() else c
    }
    return String(chars)
}

// Wide enough for any number in a title or a year.
private const val NUMBER_WIDTH = 12

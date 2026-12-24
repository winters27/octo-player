package app.winters.octo.catalog

// What a typed search asks of a song, for searchTracks and SearchLoader
// alike. One word is looked for in the title and the artist. Several words
// are each looked for in the title, the artist or the album, so "song
// artist" and "album artist" find the song. Punctuation at the ends of a
// word is ignored. The table is `t`.
class SearchMatch(val sql: String, val args: List<String>)

fun searchMatch(key: String): SearchMatch {
    val words = key.split(Regex("\\s+")).map { word -> word.trim { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
    if (words.size < 2) {
        return SearchMatch("(t.searchKey LIKE '%' || ? || '%' OR lower(t.artist) LIKE '%' || ? || '%')", listOf(key, key))
    }
    val one = "(t.searchKey LIKE '%' || ? || '%' OR lower(t.artist) LIKE '%' || ? || '%' OR lower(t.album) LIKE '%' || ? || '%')"
    return SearchMatch("(" + words.joinToString(" AND ") { one } + ")", words.flatMap { listOf(it, it, it) })
}

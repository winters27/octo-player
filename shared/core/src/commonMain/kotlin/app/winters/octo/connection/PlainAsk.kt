// What every sign-in form does with a search for its server (see
// ServerSearch): the question before plain http is used where the person has
// to agree first, and the words when nothing was found.
package app.winters.octo.connection

import app.winters.octo.subsonic.AddressSearch
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.namedAddress
import okhttp3.HttpUrl

data class PlainAsk(val url: HttpUrl, val detail: String) {
    val refused: String get() = SignInWords.plainRefused(namedAddress(url))
}

fun plainAsk(url: HttpUrl, search: AddressSearch, mode: AuthMode): PlainAsk = plainAsk(url, search.home, mode)

fun plainAsk(url: HttpUrl, home: Boolean, mode: AuthMode): PlainAsk = PlainAsk(url, SignInWords.plainDetail(namedAddress(url), home, mode))

// A failed sign-in's words, or what the search before it tried when neither
// reached anything.
fun wordsAfterSearch(words: String, missed: String?): String = missed?.takeIf { words == SignInWords.UNREACHABLE } ?: words

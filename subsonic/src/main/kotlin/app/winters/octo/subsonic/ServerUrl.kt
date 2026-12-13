package app.winters.octo.subsonic

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Turns whatever someone typed into the server's base address.
// "192.168.50.21:5274", "https://music.example.com/" and ".../rest" all work.
fun normalizeServerUrl(input: String): HttpUrl? {
    var text = input.trim()
    if (text.isEmpty()) return null
    if (!text.contains("://")) text = "http://$text"
    val url = text.toHttpUrlOrNull() ?: return null
    val segments = url.pathSegments.filter { it.isNotEmpty() }.toMutableList()
    // A pasted API path or web player path is not part of the base.
    if (segments.lastOrNull() in setOf("rest", "app")) segments.removeAt(segments.lastIndex)
    return url.newBuilder()
        // A name and password pasted into the address are never kept with it.
        .username("")
        .password("")
        .encodedPath("/")
        .apply { segments.forEach { addPathSegment(it) } }
        .query(null)
        .fragment(null)
        .build()
}

// Names that never leave a home network or a private one like Tailscale.
private val homeSuffixes = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".ts.net")

// True when the address stays inside a home network or a private one, going
// only by the address itself (no lookups). A name of one word ("nas") is one
// the home's own router knows.
fun isPrivateHost(url: HttpUrl): Boolean {
    val host = url.host.lowercase()
    if (host.contains(':')) {
        return host == "::1" || host.startsWith("fc") || host.startsWith("fd") ||
            host.startsWith("fe80")
    }
    if ('.' !in host || homeSuffixes.any(host::endsWith)) return true
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    val (a, b) = parts
    return a == 10 || a == 127 || (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)
}

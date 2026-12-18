package app.winters.octo.catalog

// Where a picture comes from, stored as one string in the catalog.
sealed interface ArtworkRef {
    // Artwork inside a file on the phone. The key groups one album's
    // tracks so they share a single cached picture.
    data class Device(val key: String, val uri: String) : ArtworkRef

    // A cover on a server, by the server's own id for it. The address to
    // fetch it is signed only when it is drawn, so none is ever stored.
    // `online` is for a song, album or artist the server found online
    // rather than one in the library, so its cover is cached apart.
    // `drawn` means Octo paints the cover itself, a station's or a mix's.
    // Its id tells, so a stored cover needs nothing new to say so.
    // `fallbackId` is a second cover for the same thing, drawn when the
    // server answers the first with its stand-in picture: a library song
    // drawn with its album's cover keeps its own cover here.
    data class Server(
        val sourceId: String,
        val coverId: String,
        val online: Boolean = false,
        val fallbackId: String? = null,
    ) : ArtworkRef {
        val drawn: Boolean get() = !online && isDrawnCoverId(coverId)
    }

    fun encode(): String = when (this) {
        is Device -> "device:$key|$uri"
        is Server -> "${if (online) "online" else "server"}:$sourceId|$coverId" +
            fallbackId?.takeIf { it.isNotEmpty() && it != coverId }?.let { "|$it" }.orEmpty()
    }

    companion object {
        internal fun hasEncodedPrefix(text: String): Boolean =
            text.startsWith("server:") || text.startsWith("online:") || text.startsWith("device:")

        fun decode(text: String?): ArtworkRef? {
            if (text == null) return null
            val colon = text.indexOf(':')
            if (colon < 0) return null
            val kind = text.substring(0, colon)
            val rest = text.substring(colon + 1)
            return when (kind) {
                "device" -> {
                    val pipe = rest.indexOf('|')
                    if (pipe <= 0 || pipe >= rest.lastIndex) return null
                    Device(rest.substring(0, pipe), rest.substring(pipe + 1))
                }
                "server", "online" -> {
                    val pipe = rest.indexOf('|')
                    if (pipe <= 0 || pipe >= rest.lastIndex) return null
                    val sourceId = rest.substring(0, pipe)
                    var covers = rest.substring(pipe + 1)
                    repeat(8) {
                        when {
                            covers.startsWith("server:") || covers.startsWith("online:") -> {
                                val innerRest = covers.substringAfter(':')
                                val innerPipe = innerRest.indexOf('|')
                                if (innerPipe < 0 || innerPipe >= innerRest.lastIndex) return null
                                covers = innerRest.substring(innerPipe + 1)
                            }
                            covers.startsWith("device:") -> return null
                            else -> return@repeat
                        }
                    }
                    if (hasEncodedPrefix(covers)) return null
                    val coverId = covers.substringBefore('|')
                    if (coverId.isEmpty()) return null
                    val rawFallback = covers.substringAfter('|', "")
                    val fallback = rawFallback.takeIf { it.isNotEmpty() && it != coverId && !hasEncodedPrefix(it) }
                    Server(
                        sourceId = sourceId,
                        coverId = coverId,
                        online = kind == "online",
                        fallbackId = fallback,
                    )
                }
                else -> null
            }
        }
    }
}

fun bareCoverId(text: String?): String? {
    if (text.isNullOrEmpty()) return null
    val decoded = ArtworkRef.decode(text)
    if (decoded != null) {
        return (decoded as? ArtworkRef.Server)?.coverId?.takeIf(String::isNotEmpty)
    }
    if (ArtworkRef.hasEncodedPrefix(text)) return null
    return text
}

// The cover of something the server found online, as stored. The playlist
// queries in UserDao write the same form in SQL.
fun onlineArtwork(sourceId: String, coverId: String?): String? {
    if (sourceId.isEmpty()) return null
    val bare = bareCoverId(coverId) ?: return null
    return ArtworkRef.Server(sourceId, bare, online = true).encode()
}

package app.winters.octo.subsonic

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.InterruptedIOException

// Octo's two-part radio (octoRadioFollowUp): a radio start answers its first
// songs at once with a follow-up token, and the follow-up answers the rest.
// Every name the server reads or writes for it lives here, so a change to the
// contract is a change to this file.

const val RADIO_FOLLOW_UP_EXTENSION = "octoRadioFollowUp"
const val RADIO_FOLLOW_UP_VERSION = 1
internal const val RADIO_PROGRESSIVE_PARAM = "octoProgressive"
internal const val RADIO_FOLLOW_UP_PARAM = "octoFollowUp"
internal const val RADIO_FOLLOW_UP_READ_SECONDS = 40L
internal const val RADIO_FOLLOW_UP_CLAIMS = 2

@Serializable
internal data class RadioFirstPart(
    val song: List<Song> = emptyList(),
    @SerialName(RADIO_FOLLOW_UP_PARAM) val followUp: String? = null,
)

class RadioStart(val songs: List<Song>, val followUp: String?)

suspend fun SubsonicClient.radioInParts(
    id: String,
    count: Int,
    discoveryPercent: Int?,
    progressive: Boolean,
    first: suspend (songs: List<Song>, partial: Boolean) -> Unit,
): List<Song> {
    val start = if (progressive) {
        radioStart(id, count, discoveryPercent)
    } else {
        RadioStart(similarSongs(id, count, discoveryPercent), null)
    }
    val token = start.followUp
    if (token == null) {
        first(start.songs, false)
        return emptyList()
    }
    return coroutineScope {
        val rest = async(start = CoroutineStart.UNDISPATCHED) { radioRest(token, id, count, discoveryPercent, start.songs) }
        first(start.songs, true)
        rest.await()
    }
}

private suspend fun SubsonicClient.radioRest(token: String, id: String, count: Int, discoveryPercent: Int?, sent: List<Song>): List<Song> {
    val whole = claimRadioRest(token) ?: try {
        similarSongs(id, count, discoveryPercent)
    } catch (e: SubsonicException) {
        emptyList()
    }
    return whole.after(sent, id)
}

private suspend fun SubsonicClient.claimRadioRest(token: String): List<Song>? {
    repeat(RADIO_FOLLOW_UP_CLAIMS) { claim ->
        try {
            return radioFollowUp(token).ifEmpty { null }
        } catch (e: SubsonicException.Unreachable) {
            if (claim == RADIO_FOLLOW_UP_CLAIMS - 1 || e.cause is InterruptedIOException) return null
        } catch (e: SubsonicException) {
            return null
        }
    }
    return null
}

internal fun List<Song>.after(sent: List<Song>, seedId: String): List<Song> {
    val ids = sent.mapTo(HashSet()) { it.id } + seedId
    val names = sent.mapNotNullTo(HashSet(), ::sameSongKey)
    return filter { song -> song.id !in ids && sameSongKey(song)?.let { it !in names } != false }.distinctBy { it.id }
}

private fun sameSongKey(song: Song): String? {
    val title = song.title.trim().lowercase()
    if (title.isEmpty()) return null
    return song.artist.orEmpty().trim().lowercase() + "\u0000" + title
}

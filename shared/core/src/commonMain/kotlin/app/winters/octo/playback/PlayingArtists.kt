package app.winters.octo.playback

import app.winters.octo.catalog.linkedArtists
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val CREDIT_LISTS_KEPT = 500

// One per signed-in session, called on the player's dispatcher. Only an outside
// play asks for credits. Rows and menus read what that play learned by server id.
class PlayingArtists(private val fetch: suspend (String) -> Song) {
    private val _learned = MutableStateFlow<Map<String, List<ArtistRef>>>(emptyMap())
    val learned: StateFlow<Map<String, List<ArtistRef>>> = _learned

    private class Play(val id: String)
    private var current: Play? = null

    // End the play on a track change or stop. Pausing and seeking keep it.
    fun endPlay() {
        current = null
    }

    // A different recording of the same song can have different guests.
    fun forget(id: String) {
        if (current?.id == id) endPlay()
        if (id in _learned.value) _learned.value = _learned.value - id
    }

    fun forgetAll() {
        endPlay()
        _learned.value = emptyMap()
    }

    suspend fun learn(id: String, listed: List<ArtistRef>): List<ArtistRef>? {
        if (id.isBlank() || current?.id == id) return null
        val play = Play(id)
        current = play
        if (listed.size > 1 || id in _learned.value) return null
        val song = try {
            fetch(id)
        } catch (_: SubsonicException) {
            return null
        }
        currentCoroutineContext().ensureActive()
        if (current !== play || song.id != id || !song.isExternal) return null
        val artists = song.linkedArtists()
        if (artists.size < 2 || artists.none { it.id.isNotBlank() }) return null
        val next = LinkedHashMap(_learned.value)
        next[id] = artists
        if (next.size > CREDIT_LISTS_KEPT) next.remove(next.keys.first())
        _learned.value = next
        return artists
    }
}

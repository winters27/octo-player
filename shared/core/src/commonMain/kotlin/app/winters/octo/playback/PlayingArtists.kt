package app.winters.octo.playback

import app.winters.octo.catalog.artistLine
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
    data class Credits(val artists: List<ArtistRef>, val afterChange: Boolean = false) {
        fun links(listed: List<ArtistRef>): List<ArtistRef> =
            if (artists.isEmpty() || (!afterChange && listed.size > 1)) listed else artists

        fun line(fallback: String, listed: List<ArtistRef> = emptyList()): String =
            if (afterChange && artists.size == 1) artists.first().name else links(listed).artistLine(fallback)
    }

    private val _learned = MutableStateFlow<Map<String, Credits>>(emptyMap())
    val learned: StateFlow<Map<String, Credits>> = _learned

    private class Play(val id: String)
    private var current: Play? = null

    // End the play on a track change or stop. Pausing and seeking keep it.
    fun endPlay() {
        current = null
    }

    // The queue may still list the old recording's guests. Ask again on its
    // next play, even for a full list. A failed read leaves the retry pending.
    fun forget(ids: Set<String>?) {
        val playing = current?.id
        val next = LinkedHashMap(_learned.value)
        val pending = Credits(emptyList(), afterChange = true)
        for (id in ids ?: _learned.value.keys) next.keep(id, pending)
        if (playing != null && (ids == null || playing in ids)) {
            endPlay()
            next.keep(playing, pending)
        }
        _learned.value = next
    }

    private fun LinkedHashMap<String, Credits>.keep(id: String, credits: Credits) {
        remove(id)
        put(id, credits)
        if (size > CREDIT_LISTS_KEPT) remove(keys.first())
    }

    suspend fun learn(id: String, listed: List<ArtistRef>): List<ArtistRef>? {
        if (id.isBlank() || current?.id == id) return null
        val play = Play(id)
        current = play
        val known = _learned.value[id]
        val changed = known?.afterChange == true
        if (known != null && known.artists.size > 1) return null
        if (!changed && listed.size > 1) return null
        val song = try {
            fetch(id)
        } catch (_: SubsonicException) {
            return null
        }
        currentCoroutineContext().ensureActive()
        if (current !== play || song.id != id || !song.isExternal) return null
        val artists = song.linkedArtists()
        if (!changed && artists.size < 2) return null
        if (artists.none { it.id.isNotBlank() && it.name.isNotBlank() }) return null
        val next = LinkedHashMap(_learned.value)
        next.keep(id, Credits(artists, changed))
        _learned.value = next
        return artists
    }
}

package app.winters.octo.ui.menu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.winters.octo.catalog.isFind
import app.winters.octo.data.SessionState
import app.winters.octo.ui.nav.OnlineSongLinks
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.nav.ArtistRoute
import app.winters.octo.ui.nav.OnlineArtistRoute

internal data class SongArtistChoice(val name: String, val route: NavKey?)

internal fun artistChoices(credits: List<ArtistRef>, source: String, local: Set<String>) = credits.map { artist ->
    val id = "$source:${artist.id}"
    val route = when {
        artist.id.isBlank() -> null
        id in local -> ArtistRoute(id)
        else -> OnlineArtistRoute(artist.id)
    }
    SongArtistChoice(artist.name, route)
}

@Composable
internal fun songArtistAction(
    trackId: String?,
    online: OnlineSongLinks?,
    currentArtist: String? = null,
    vm: SongMenuViewModel = hiltViewModel(),
    onOpen: (NavKey) -> Unit,
): (() -> Unit)? {
    if (trackId == null) return null
    val state by vm.artistSession.collectAsStateWithLifecycle()
    val session = (state as? SessionState.SignedIn)?.session
    val artists = if (isFind(trackId)) {
        if (online == null || online.trackId != trackId || online.sourceId != session?.sourceId) return null
        remember(online) { artistChoices(online.artists, online.sourceId, emptySet()) }
    } else key(trackId, session) {
        remember { vm.libraryArtists(trackId, session?.sourceId) }.collectAsStateWithLifecycle(emptyList()).value
    }
    val only = artists.singleOrNull()?.route
    if (artists.size < 2 && (only == null || only == currentArtist?.let(::ArtistRoute))) return null
    val sheet = LocalChoiceSheet.current
    fun open(route: NavKey?) {
        if (route != null && session === (vm.artistSession.value as? SessionState.SignedIn)?.session) onOpen(route)
    }
    return {
        if (only != null) {
            open(only)
        } else {
            sheet.show(ChoiceRequest("Go to artist", artists.map { Choice(it.name, enabled = it.route != null) }, selected = -1) {
                open(artists[it].route)
            })
        }
    }
}

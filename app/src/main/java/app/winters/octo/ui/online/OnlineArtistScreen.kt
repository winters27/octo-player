package app.winters.octo.ui.online

import app.winters.octo.ui.common.factsLine
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import app.winters.octo.ambient.PageArtwork
import app.winters.octo.discovery.Discovery
import app.winters.octo.discovery.OnlineAlbum
import app.winters.octo.discovery.OnlineArtistPage
import app.winters.octo.discovery.ShelfSpot
import app.winters.octo.discovery.followAlbums
import app.winters.octo.discovery.rememberJoined
import app.winters.octo.ui.artist.ArtistGrid
import app.winters.octo.ui.artist.ArtistHeader
import app.winters.octo.ui.artist.shelvesSeen
import app.winters.octo.ui.common.AlbumCard
import app.winters.octo.ui.common.BackButton
import app.winters.octo.ui.common.LoadState
import app.winters.octo.ui.common.LoadStateContent
import app.winters.octo.ui.common.NotInLibraryText
import app.winters.octo.ui.common.albums
import app.winters.octo.ui.nav.OnlineAlbumRoute
import app.winters.octo.ui.nav.OnlineArtistRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = OnlineArtistViewModel.Factory::class)
class OnlineArtistViewModel @AssistedInject constructor(
    @Assisted private val id: String,
    private val discovery: Discovery,
) : ViewModel() {
    private val _page = MutableStateFlow<LoadState<OnlineArtistPage>>(LoadState.Loading)
    val page: StateFlow<LoadState<OnlineArtistPage>> = _page.asStateFlow()

    private val onScreen = MutableStateFlow(false)
    private var reading: Job? = null

    init {
        reload()
    }

    fun reload() {
        _page.value = LoadState.Loading
        reading?.cancel()
        reading = viewModelScope.launch {
            val first = loadOnline { discovery.artist(id) }
            _page.value = first
            val page = (first as? LoadState.Ready)?.data ?: return@launch
            followAlbums(
                page,
                moreComing = { it.moreComing },
                pageOpen = onScreen,
                ask = { discovery.artistFrom(page.server, id) },
                show = { _page.value = LoadState.Ready(it) },
            )
        }
    }

    fun onScreen(now: Boolean) {
        onScreen.value = now
    }

    @AssistedFactory
    interface Factory {
        fun create(id: String): OnlineArtistViewModel
    }
}

// An artist on the server that is not in the library, with their albums.
@Composable
fun OnlineArtistScreen(
    id: String,
    onOpen: (NavKey) -> Unit,
    onBack: () -> Unit,
    vm: OnlineArtistViewModel = hiltViewModel<OnlineArtistViewModel, OnlineArtistViewModel.Factory> { it.create(id) },
) {
    val page by vm.page.collectAsStateWithLifecycle()
    LifecycleStartEffect(vm) {
        vm.onScreen(true)
        onStopOrDispose { vm.onScreen(false) }
    }

    Box(Modifier.fillMaxSize()) {
        LoadStateContent(page, onRetry = vm::reload) { found ->
            PageArtwork(OnlineArtistRoute(id), found.artist.artwork)
            val grid = rememberLazyGridState()
            val shown = rememberOnlineAlbums(found.albums, grid)
            ArtistGrid(grid) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                    // The picture stays clean; the line under the name says it.
                    ArtistHeader(found.artist.artwork, found.artist.name, factsLine(listOf(albums(shown.size), NotInLibraryText)))
                }
                items(shown, key = { it.id }) { album ->
                    AlbumCard(album, onClick = { onOpen(OnlineAlbumRoute(album.id)) }, width = null)
                }
            }
        }
        BackButton(onBack)
    }
}

@Composable
internal fun rememberOnlineAlbums(albums: List<OnlineAlbum>, grid: LazyGridState): List<OnlineAlbum> {
    val shelves = remember(albums) { listOf(Unit to albums) }
    val shown = rememberJoined(
        shelves,
        grown = true,
        id = { it.id },
        name = { it.title },
        seen = { now ->
            val places = now.flatMap { it.second }.withIndex().associate { (at, album) -> album.id to at }
            grid.shelvesSeen(spotOf = { key -> places[key]?.let { ShelfSpot(Unit, it..it) } }, comesAfter = { false })
        },
    )
    return shown.firstOrNull()?.second.orEmpty()
}

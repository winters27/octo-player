package app.winters.octo.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.design.Glaze
import app.winters.octo.design.OctoIcons
import app.winters.octo.discovery.AlbumAdds
import app.winters.octo.discovery.DownloadPhase
import app.winters.octo.discovery.Downloads
import app.winters.octo.discovery.OnlineAlbum
import app.winters.octo.discovery.albumAddPhase
import app.winters.octo.discovery.OutsideMode
import app.winters.octo.discovery.albumMissing
import app.winters.octo.family.FamilyHub
import app.winters.octo.server.albumAddShown
import app.winters.octo.player.PlayerSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

// What TalkBack calls the album card's button for an album none of which is
// in the library.
const val AlbumAddText = "Add the album to your library"

// The button's glass disc, the area a finger can press (hanging over the
// cover from its corner), how far in the disc sits from the cover's edges,
// the ring inside it (the song button's), and the plus at rest, the size
// the ring draws its own plus, so the ring appears around it with no jump.
private val AlbumAddDisc = 30.dp
private val AlbumAddTarget = 48.dp
private val AlbumAddInset = 6.dp
private val AlbumAddRing = 24.dp
private val AlbumAddGlyph = 12.dp

// Dark enough under the white glyph to read on a white cover; the glass
// edge shows it on a dark one.
private val AlbumAddFilm = Color.Black.copy(alpha = 0.58f)

@HiltViewModel
class AlbumAddViewModel @Inject constructor(
    private val adds: AlbumAdds,
    private val downloads: Downloads,
    private val serverDownloads: app.winters.octo.data.ServerDownloads,
    player: PlayerSettings,
    val family: FamilyHub,
    private val outside: OutsideMode,
) : ViewModel() {
    val phases: StateFlow<Map<String, DownloadPhase>> = downloads.phases
    val asking: StateFlow<Set<String>> = adds.asking
    val finds: StateFlow<Map<String, Set<String>>?> = adds.finds
    val expected: StateFlow<Map<String, Set<String>>> = adds.expected
    val lastAsks: StateFlow<Map<String, Set<String>>?> = adds.lastAsks
    val canFollow: StateFlow<Boolean> = serverDownloads.supported

    // Has the downloads list follow a song closely while its card shows;
    // the answer lets it go.
    fun showing(id: String): () -> Unit = downloads.showing(id)

    // Octo's own Reduce motion, beside the phone's.
    val reduceMotion: StateFlow<Boolean> = player.prefs
        .map { it.reduceMotion }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun add(album: OnlineAlbum) = outside.startOutsideAlbum(album.id, album.title)

    // Opens the server downloads sheet at the album's first song asked for.
    fun follow(albumId: String) {
        adds.finds.value?.get(albumId)?.firstOrNull()?.let(serverDownloads::followTrack)
    }
}

// Whether the album's button shows: until the album is in the library, then
// for the check's moment when it arrives while shown (`held` once that is
// over). An album already in when first drawn shows none.
fun albumButtonShows(done: Boolean, doneAtFirst: Boolean, held: Boolean): Boolean = !done || (!doneAtFirst && !held)

// The add button in the bottom right of an album card's cover, for an album
// on the server not wholly in the library: a glass disc holding a plus that
// asks for the whole album (or the songs the library lacks), which becomes
// the download ring, then the check, then fades. A tap on it never opens
// the card, in any state; a failed one asks again; one on its way follows
// it in the server downloads sheet. An account whose adds do not download
// (a family save, or a server that saves no song found online) gets none.
@Composable
fun BoxScope.AlbumAddButton(album: OnlineAlbum, vm: AlbumAddViewModel = hiltViewModel()) {
    val outsideActions by vm.family.outside.collectAsStateWithLifecycle()
    if (!albumAddShown(outsideActions.add)) return
    val phases by vm.phases.collectAsStateWithLifecycle()
    val asking by vm.asking.collectAsStateWithLifecycle()
    val finds by vm.finds.collectAsStateWithLifecycle()
    val expected by vm.expected.collectAsStateWithLifecycle()
    val lastAsks by vm.lastAsks.collectAsStateWithLifecycle()
    val canFollow by vm.canFollow.collectAsStateWithLifecycle()
    val appCalm by vm.reduceMotion.collectAsStateWithLifecycle()
    val calm = appCalm || rememberSystemReduceMotion()
    // Unknown until the rows asked for have been read once: nothing drawn,
    // and nothing decided about the check, so a card never replays it.
    val known = finds ?: return
    val asks = lastAsks ?: return
    val ids = known[album.id].orEmpty()
    // The downloads list follows the album's songs closely while it shows.
    LifecycleStartEffect(ids) {
        val releases = ids.map(vm::showing)
        onStopOrDispose { releases.forEach { it() } }
    }
    val missing = albumMissing(expected[album.id], asks[album.id], album.songCount, album.ownedCount)
    val phase = albumAddPhase(missing, ids.map { phases[it] ?: DownloadPhase.None }, album.id in asking)
    val done = phase == DownloadPhase.Done
    val doneAtFirst = remember(album.id) { done }
    var held by remember(album.id) { mutableStateOf(false) }
    LaunchedEffect(album.id, done) {
        if (!done) {
            held = false
        } else if (!doneAtFirst && !held) {
            delay(CHECK_MOMENT_MS)
            held = true
        }
    }
    val shows = albumButtonShows(done, doneAtFirst, held)
    val alpha by animateFloatAsState(if (shows) 1f else 0f, if (calm) snap() else tween(SWAP_FADE_MS), label = "album add")
    if (!shows && alpha == 0f) return
    val failed = phase as? DownloadPhase.Failed
    val follows = canFollow && ids.isNotEmpty() && phase != DownloadPhase.None && !done && failed == null
    val partly = (album.ownedCount ?: 0) > 0
    val acts = shows && (phase == DownloadPhase.None || failed != null || follows)
    AlbumAddFace(
        phase = phase,
        calm = calm,
        label = if (partly) addMissingLabel(missing) else AlbumAddText,
        acts = acts,
        actionLabel = if (failed != null) "Try again" else if (follows) "Follow it" else null,
        modifier = Modifier.align(Alignment.BottomEnd).alpha(alpha),
        albumKey = album.id,
        onTap = { if (follows) vm.follow(album.id) else vm.add(album) },
    )
}

// The button as drawn, apart from where its state comes from. Its press is
// always taken, so a tap on it never reaches the card under it; without an
// action (`acts` false) the tap does nothing and TalkBack hears it as
// unavailable.
@Composable
internal fun AlbumAddFace(
    phase: DownloadPhase,
    calm: Boolean,
    label: String,
    acts: Boolean,
    actionLabel: String?,
    modifier: Modifier = Modifier,
    albumKey: String = "",
    glyph: (@Composable () -> Unit)? = null,
    onTap: () -> Unit,
) {
    Box(
        modifier
            .size(AlbumAddTarget)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = actionLabel,
                onClick = { if (acts) onTap() },
            )
            .semantics {
                contentDescription = label
                stateDescription = downloadStateText(phase)
                if (!acts) disabled()
            },
        contentAlignment = Alignment.BottomEnd,
    ) {
        Glaze(
            Modifier.padding(end = AlbumAddInset, bottom = AlbumAddInset).size(AlbumAddDisc),
            shape = CircleShape,
            film = AlbumAddFilm,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (glyph != null) {
                    glyph()
                } else {
                    key(albumKey) {
                        when (phase) {
                            DownloadPhase.None -> Icon(
                                painterResource(OctoIcons.AddToLibrary),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(AlbumAddGlyph),
                            )
                            is DownloadPhase.Failed -> DownloadAlert(Modifier.size(AlbumAddRing), ink = Color.White)
                            else -> DownloadRing(phase, calm, Modifier.size(AlbumAddRing), ink = Color.White)
                        }
                    }
                }
            }
        }
    }
}

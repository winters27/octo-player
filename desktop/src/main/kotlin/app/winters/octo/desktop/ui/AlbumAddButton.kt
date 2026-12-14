package app.winters.octo.desktop.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.winters.octo.design.FocusRing
import app.winters.octo.design.FrameSize
import app.winters.octo.design.Glyph
import app.winters.octo.design.IconSize
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoTooltip
import app.winters.octo.design.Space
import app.winters.octo.design.hoverLift
import app.winters.octo.design.motionScale
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.search.FetchPhase
import app.winters.octo.desktop.search.albumAddPhase
import app.winters.octo.desktop.search.albumButtonShows
import app.winters.octo.desktop.search.albumKey
import app.winters.octo.desktop.search.albumMissing
import app.winters.octo.desktop.search.phaseText
import app.winters.octo.subsonic.Album
import app.winters.octo.desktop.addOutsideAlbum
import app.winters.octo.server.albumAddShown
import kotlinx.coroutines.delay

// The glass disc, which is also what a pointer presses (a pointer is
// precise, and the desktop's smallest target is 24 dp), how far in it sits
// from the cover's corner, the ring inside it (the song button's), and the
// plus at rest, the size the ring draws its own plus.
private val AlbumAddDisc = 30.dp
private val AlbumAddInset = Space.S
private val AlbumAddRing = 24.dp
private val AlbumAddGlyph = 12.dp
private val AlbumAddFilm = Color.Black.copy(alpha = 0.58f)

// How long the check's moment lasts before the button fades, as on the phones.
const val CHECK_MOMENT_MS = 1_500L

private fun addMissingLabel(count: Int) = if (count == 1) "Add the missing song" else "Add the $count missing songs"

// The add button in the bottom right of an album card's cover, for an album
// found online not wholly in the library: a dark glass disc holding a plus
// that asks for the songs the library lacks, which becomes the ring, then
// the check, then fades. A press on the disc never opens the card, in any
// state; a press beside it does. A family member whose adds are saves gets
// none.
@Composable
fun AlbumAddButton(app: AppState, album: Album) {
    if (!albumAddShown(app.outside.add)) return
    val fetches = app.fetches ?: return
    val phases by fetches.phases.collectAsState()
    val albums by fetches.albums.collectAsState()
    val asking by fetches.askingAlbums.collectAsState()
    val failures by fetches.albumFailures.collectAsState()
    val listed by fetches.listedAlbums.collectAsState()
    val still = motionScale().still
    // This run's ask, else what the server still lists for the album after
    // a relaunch (resume).
    val asked = albums[album.id] ?: listed[albumKey(album.name, album.artist)]
    val ids = asked.orEmpty()
    val missing = albumMissing(asked, album.songCount, album.ownedCount)
    val phase = failures[album.id]?.let { FetchPhase.Failed(it) }
        ?: albumAddPhase(missing, ids.map { phases[it] ?: FetchPhase.None }, album.id in asking)
    val done = phase == FetchPhase.Done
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
    val alpha by animateFloatAsState(if (shows) 1f else 0f, if (still) snap() else tween(300), label = "album add")
    if (!shows && alpha == 0f) return
    val canAsk = phase == FetchPhase.None || phase is FetchPhase.Failed
    val canFollow = !canAsk && !done && app.downloads?.supported == true && ids.isNotEmpty()
    val acts = shows && (canAsk || canFollow)
    val partly = (album.ownedCount ?: 0) > 0
    val label = if (partly) addMissingLabel(missing) else "Add the album to your library"
    val hint = when {
        phase is FetchPhase.Failed -> "Couldn't add it: ${phase.reason}. Press to try again."
        phase == FetchPhase.None -> label
        canFollow -> "${phaseText(phase)}. Press to follow it."
        else -> phaseText(phase)
    }
    Box(
        Modifier
            .padding(end = AlbumAddInset, bottom = AlbumAddInset)
            .alpha(alpha),
    ) {
        OctoTooltip(hint) {
            // Always enabled, so the press is always taken and never reaches
            // the card; without an action it does nothing and the screen
            // reader hears it as unavailable.
            Box(
                Modifier
                    .size(AlbumAddDisc)
                    .hoverLift(CircleShape, clickable = acts)
                    .clickable(interactionSource = null, indication = FocusRing(CircleShape), role = Role.Button) {
                        if (!acts) return@clickable
                        if (canAsk) app.addOutsideAlbum(album.id) else ids.firstOrNull()?.let(app::followDownload)
                    }
                    .semantics {
                        contentDescription = label
                        stateDescription = phaseText(phase)
                        if (!acts) disabled()
                    }
                    .background(AlbumAddFilm, CircleShape)
                    .border(FrameSize.Hairline, Color.White.copy(alpha = 0.22f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.runtime.key(album.id) {
                    when (phase) {
                        FetchPhase.None -> CrispPlus(AlbumAddGlyph, Color.White)
                        is FetchPhase.Failed -> Glyph(OctoIcons.Info, size = IconSize.Toolbar, tint = Color.White)
                        else -> FetchRing(phase, AlbumAddRing, Color.White)
                    }
                }
            }
        }
    }
}

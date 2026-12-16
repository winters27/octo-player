package app.winters.octo.ui.common

import app.winters.octo.ui.family.SAVE
import app.winters.octo.family.FamilyHub
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.design.GlowIcon
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.discovery.DownloadPhase
import app.winters.octo.discovery.Downloads
import app.winters.octo.discovery.OutsideMode
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.refusalNote
import app.winters.octo.player.PlayerSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloads: Downloads,
    private val feedback: Feedback,
    player: PlayerSettings,
    private val serverDownloads: app.winters.octo.data.ServerDownloads,
    val family: FamilyHub,
    private val outside: OutsideMode,
) : ViewModel() {
    val phases: StateFlow<Map<String, DownloadPhase>> = downloads.phases

    // Whether the server keeps a log of its downloads, so a song on its way
    // can be followed in the server downloads sheet.
    val canFollow: StateFlow<Boolean> = serverDownloads.supported

    fun follow(trackId: String) = serverDownloads.followTrack(trackId)

    // Octo's own Reduce motion, beside the phone's.
    val reduceMotion: StateFlow<Boolean> = player.prefs
        .map { it.reduceMotion }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun request(track: TrackEntity) {
        viewModelScope.launch { outside.addOutside(track) }
    }

    // Why a song found online has no add for this account, in the server's
    // words.
    fun explainNoAdd() = feedback.show(refusalNote(outside.mode.value, family.outside.value.add))

    fun showing(trackId: String): () -> Unit = downloads.showing(trackId)

    // Why a download failed, asked for with a long press.
    fun explain(reason: String) = feedback.show("Could not download: $reason")

    // Where a song already on its way stands, for a second tap on its add.
    fun tell(phase: DownloadPhase) = feedback.show(downloadStateText(phase))
}

// What TalkBack says the button is called, before what it is doing.
const val AddToLibraryText = "Add to your library"

// What TalkBack says the add button is doing.
fun downloadStateText(phase: DownloadPhase): String = when (phase) {
    DownloadPhase.None -> "Not in your library"
    DownloadPhase.Waiting -> "Waiting its turn"
    DownloadPhase.Searching -> "Searching for a source"
    is DownloadPhase.Downloading -> phase.progress?.let { "Downloading, ${(it * 100).roundToInt()} percent" } ?: "Downloading"
    DownloadPhase.Checking -> "Checking it's the right song"
    DownloadPhase.Adding -> "Adding to your library"
    DownloadPhase.Done -> "In your library"
    is DownloadPhase.Failed -> "Could not download"
}

// The heart that saves a song found online for a family member whose songs
// are saved rather than added: it plays from the internet, and shows in
// Family under Saved, where a copy can be asked for.
@Composable
private fun SaveHeart(track: TrackEntity, family: FamilyHub, modifier: Modifier, size: Dp, iconSize: Dp) {
    val saved = family.isSaved(track.id)
    Box(
        modifier
            .size(size)
            .combinedClickable(interactionSource = null, indication = null, role = Role.Button) { family.toggleSaved(track.id, track.title) }
            .semantics {
                contentDescription = SAVE
                stateDescription = if (saved) "Saved" else "Not saved"
            },
        contentAlignment = Alignment.Center,
    ) {
        GlowIcon(
            painterResource(if (saved) OctoIcons.Liked else OctoIcons.Like),
            tint = if (saved) OctoColors.Highlight else OctoColors.TextPrimary.copy(alpha = 0.6f),
            lit = saved,
            modifier = Modifier.size(iconSize),
        )
    }
}

// Where the add would be for an account whose add does nothing on this
// server: the song's quiet "found online" globe, which says why on a tap.
@Composable
private fun FoundOnlineMark(modifier: Modifier, size: Dp, iconSize: Dp, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .combinedClickable(interactionSource = null, indication = null, role = Role.Button) { onClick() }
            .semantics { contentDescription = NotInLibraryText },
        contentAlignment = Alignment.Center,
    ) {
        GlowIcon(
            painterResource(OctoIcons.Globe),
            tint = OctoColors.TextPrimary.copy(alpha = 0.6f),
            lit = false,
            modifier = Modifier.size(iconSize),
        )
    }
}

// Where a heart would be for a song not in the library: a plus that has the
// server download the song into the library. The download arrow means
// something else (saving a library song to the phone), so it is not used
// here. A ring around the plus shows the song on its way and turns into a
// check once it is in the library. A failed one shows an alert: a tap tries
// again, a long press says why.
@Composable
fun AddToLibraryButton(
    track: TrackEntity,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 24.dp,
    vm: DownloadsViewModel = hiltViewModel(),
) {
    val outside by vm.family.outside.collectAsStateWithLifecycle()
    when (outside.add) {
        OutsideAdd.Save -> {
            SaveHeart(track, vm.family, modifier, size, iconSize)
            return
        }
        OutsideAdd.None -> {
            FoundOnlineMark(modifier, size, iconSize, vm::explainNoAdd)
            return
        }
        OutsideAdd.Download -> Unit
    }
    val phases by vm.phases.collectAsStateWithLifecycle()
    val phase = phases[track.id] ?: DownloadPhase.None
    val appCalm by vm.reduceMotion.collectAsStateWithLifecycle()
    val calm = appCalm || rememberSystemReduceMotion()
    // Progress is asked for more often while this button is on screen.
    LifecycleStartEffect(track.id) {
        val release = vm.showing(track.id)
        onStopOrDispose { release() }
    }
    val failed = phase as? DownloadPhase.Failed
    val canFollow by vm.canFollow.collectAsStateWithLifecycle()
    // On its way, a tap follows it in the server downloads sheet. With
    // nothing to do, a tap says where the song stands: the button always
    // takes its own tap, so a second tap never falls through and plays the row.
    val follows = canFollow && phase != DownloadPhase.None && phase != DownloadPhase.Done && failed == null
    val asks = phase == DownloadPhase.None || failed != null
    Box(
        modifier
            .size(size)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = if (failed != null) "Try again" else if (follows) "Follow it" else null,
                onLongClickLabel = if (failed != null) "Why" else null,
                onLongClick = failed?.let { { vm.explain(it.reason) } },
            ) {
                when {
                    follows -> vm.follow(track.id)
                    asks -> vm.request(track)
                    else -> vm.tell(phase)
                }
            }
            .semantics {
                contentDescription = AddToLibraryText
                stateDescription = downloadStateText(phase)
            },
        contentAlignment = Alignment.Center,
    ) {
        // Keyed by song, so a button that moves on to another song (as the
        // player's does) starts its ring afresh.
        key(track.id) {
            when (phase) {
                DownloadPhase.None -> GlowIcon(
                    painterResource(OctoIcons.AddToLibrary),
                    tint = OctoColors.TextPrimary.copy(alpha = 0.6f),
                    lit = false,
                    modifier = Modifier.size(iconSize),
                )
                is DownloadPhase.Failed -> DownloadAlert(Modifier.size(iconSize))
                else -> DownloadRing(phase, calm, Modifier.size(iconSize))
            }
        }
    }
}

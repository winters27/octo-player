package app.winters.octo.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.catalog.isFind
import app.winters.octo.discovery.AdoptedSongs
import app.winters.octo.discovery.DownloadPhase
import app.winters.octo.discovery.Downloads
import app.winters.octo.discovery.OwnedFinds
import app.winters.octo.data.SessionRepository
import app.winters.octo.family.FamilyHub
import app.winters.octo.player.PlayerSettings
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.OutsideMusic
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

// What TalkBack adds for artwork of something not in the library.
const val NotInLibraryText = "Not in your library"

// Songs found online that have since been downloaded into the library, so
// their artwork goes back to clean before the list around them refreshes.
val LocalAdoptedFinds = compositionLocalOf<Set<String>> { emptySet() }

// Songs the server owns that the phone's copy lacked when a list named them
// (OwnedFinds), by find id: shown as library songs, never with an add button.
// They are in LocalAdoptedFinds too.
val LocalOwnedFinds = compositionLocalOf<Set<String>> { emptySet() }

// The same finds, each with the library song it became, so a find's row
// can turn into that song. Null until known.
val LocalAdoptions = compositionLocalOf<Map<String, String>?> { null }

// Where a find's row follows the library song it became.
val LocalAdoptedSongs = staticCompositionLocalOf<AdoptedSongs?> { null }

// Whether songs found online are left out everywhere ("Library songs
// only"), and how to switch it from a screen.
val LocalLibraryOnly = compositionLocalOf { false }
val LocalSetLibraryOnly = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

// The server's Outside music, and what an add on a song found online does
// for this account, for every screen.
val LocalOutsideMusic = compositionLocalOf { OutsideMusic.Unreported }
val LocalOutsideAdd = compositionLocalOf { OutsideAdd.Download }

@HiltViewModel
class AdoptedFindsViewModel @Inject constructor(
    downloads: Downloads,
    private val player: PlayerSettings,
    val songs: AdoptedSongs,
    ownedFinds: OwnedFinds,
    sessions: SessionRepository,
    family: FamilyHub,
) : ViewModel() {
    // "Library songs only" as it holds, for every screen: the setting, or a
    // server with songs found online off.
    val libraryOnly: StateFlow<Boolean> = combine(player.prefs, sessions.outsideMusic) { p, mode -> p.libraryOnly(mode) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val outsideMusic: StateFlow<OutsideMusic> = sessions.outsideMusic

    val outsideAdd: StateFlow<OutsideAdd> = family.outside.map { it.add }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OutsideAdd.Download)

    fun setLibraryOnly(on: Boolean) {
        viewModelScope.launch { player.setLibraryOnly(on) }
    }

    val owned: StateFlow<Set<String>> = ownedFinds.ids

    // Finds downloaded into the library, and songs the server owns already.
    val adopted: StateFlow<Set<String>> = combine(downloads.phases, ownedFinds.ids) { phases, mine -> adoptedFinds(phases) + mine }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val adoptions: StateFlow<Map<String, String>?> = downloads.adoptions

    // Octo's own Reduce motion, beside the phone's.
    val reduceMotion: StateFlow<Boolean> = player.prefs
        .map { it.reduceMotion }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

// Gives everything inside the songs found online that are now in the library.
@Composable
fun ProvideAdoptedFinds(vm: AdoptedFindsViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    val adopted by vm.adopted.collectAsStateWithLifecycle()
    val adoptions by vm.adoptions.collectAsStateWithLifecycle()
    val owned by vm.owned.collectAsStateWithLifecycle()
    val appCalm by vm.reduceMotion.collectAsStateWithLifecycle()
    val libraryOnly by vm.libraryOnly.collectAsStateWithLifecycle()
    val outsideMusic by vm.outsideMusic.collectAsStateWithLifecycle()
    val outsideAdd by vm.outsideAdd.collectAsStateWithLifecycle()
    CompositionLocalProvider(
        LocalLibraryOnly provides libraryOnly,
        LocalOutsideMusic provides outsideMusic,
        LocalOutsideAdd provides outsideAdd,
        LocalSetLibraryOnly provides vm::setLibraryOnly,
        LocalAdoptedFinds provides adopted,
        LocalOwnedFinds provides owned,
        LocalAdoptions provides adoptions,
        LocalAdoptedSongs provides vm.songs,
        LocalReduceMotion provides (appCalm || rememberSystemReduceMotion()),
        content = content,
    )
}

// The finds whose download has arrived in the library.
fun adoptedFinds(phases: Map<String, DownloadPhase>): Set<String> =
    phases.filterValues { it == DownloadPhase.Done }.keys.toSet()

// Whether a song is one found online and not in the library yet.
fun isOutsideLibrary(trackId: String?, adopted: Set<String>): Boolean =
    trackId != null && isFind(trackId) && trackId !in adopted

@Composable
fun isOutsideLibrary(trackId: String?): Boolean = isOutsideLibrary(trackId, LocalAdoptedFinds.current)

// How a song row says a song is not in the library: the add button at its
// end, only in words to TalkBack on its artwork, or not at all.
enum class AddSign { Button, Spoken, None }

// In a list that offers the button, a find keeps it after it is added, so
// the check has its moment before the row turns into the library song.
// Elsewhere a find is said to be outside the library until it is in it. A
// song the server owns already (`owned`) has neither.
fun rowAddSign(trackId: String, adopted: Set<String>, offersAdd: Boolean, owned: Set<String> = emptySet()): AddSign = when {
    !isFind(trackId) || trackId in owned -> AddSign.None
    offersAdd -> AddSign.Button
    trackId in adopted -> AddSign.None
    else -> AddSign.Spoken
}

// Whether a row keeps an empty space where the add button would be, so its
// length lines up with the rows that have one. Only where the list gives its
// library songs that space (`librarySpace`): a list mixing them with finds
// does, search among them. A find's row that turned into its library song ends the same way.
fun rowKeepsAddSpace(sign: AddSign, librarySpace: Boolean): Boolean = librarySpace && sign != AddSign.Button

// What a song row has after its length: the add button, the button's space
// left empty, or what the list puts there (maybe nothing).
enum class RowEnd { AddButton, AddSpace, Trailing }

fun rowEnd(sign: AddSign, librarySpace: Boolean, hasTrailing: Boolean): RowEnd = when {
    sign == AddSign.Button -> RowEnd.AddButton
    !hasTrailing && rowKeepsAddSpace(sign, librarySpace) -> RowEnd.AddSpace
    else -> RowEnd.Trailing
}

// What TalkBack says for a picture, with the note for one not in the library.
fun artworkDescription(description: String?, outside: Boolean): String? = when {
    !outside -> description
    description.isNullOrEmpty() -> NotInLibraryText
    else -> "$description, ${NotInLibraryText.lowercase()}"
}

// The quiet line on an album page from the server, beside its add button,
// where the big cover says nothing. Only for an album partly in the
// library: the button already says the rest is not.
fun albumLibraryNote(songs: Int, outside: Int): String? = when {
    outside <= 0 || outside >= songs -> null
    else -> "${songs - outside} of $songs in your library"
}

// The words for adding the songs of an album the library lacks, as the
// desktop says them.
fun addMissingLabel(count: Int): String = if (count == 1) "Add the missing song" else "Add the $count missing songs"

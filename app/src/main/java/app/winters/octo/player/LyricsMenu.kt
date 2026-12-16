package app.winters.octo.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.winters.octo.catalog.matchKey
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassPopup
import app.winters.octo.design.PopupPager
import app.winters.octo.design.rememberPopupPages
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.SelectedFill
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.lyrics.CandidateOrigin
import app.winters.octo.lyrics.CandidateSearch
import app.winters.octo.lyrics.LyricsCandidate
import app.winters.octo.lyrics.LyricsKind
import app.winters.octo.lyrics.LyricsPick
import app.winters.octo.lyrics.LyricsRepository
import app.winters.octo.lyrics.LyricsSong
import app.winters.octo.lyrics.LyricsSource
import app.winters.octo.lyrics.LyricsTiming
import app.winters.octo.lyrics.TIMING_LIMIT_MS
import app.winters.octo.lyrics.candidateLabel
import app.winters.octo.lyrics.candidateList
import app.winters.octo.lyrics.showingPick
import app.winters.octo.lyrics.OUTPUT_TIMING_LIMIT_MS
import app.winters.octo.lyrics.sourceLine
import app.winters.octo.lyrics.OutputTiming
import app.winters.octo.lyrics.automaticOutputTiming
import app.winters.octo.lyrics.outputTimingAbout
import app.winters.octo.lyrics.timingSummary
import app.winters.octo.subsonic.LYRICS_AUTO
import app.winters.octo.playback.NowPlaying
import app.winters.octo.sound.AudioOutput
import app.winters.octo.sound.SoundEngine
import app.winters.octo.ui.common.Choice
import app.winters.octo.ui.common.QuietButton
import app.winters.octo.ui.common.GlassMenuBack
import app.winters.octo.ui.common.GlassMenuOptions
import app.winters.octo.ui.common.GlassMenuTitle
import app.winters.octo.ui.common.LocalHaze
import app.winters.octo.ui.common.TimingAdjuster
import app.winters.octo.ui.common.asClock
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

// The lyrics menu's work: the song's timing, hiding its lyrics or showing
// them again, and the lyrics to choose from, found afresh each time the
// chooser opens, with a search by hand.
@HiltViewModel
class LyricsMenuViewModel @Inject constructor(
    private val repository: LyricsRepository,
    private val timing: LyricsTiming,
    private val sound: SoundEngine,
) : ViewModel() {
    fun offsetFor(trackId: String): Flow<Long> = timing.offsetFor(trackId)

    fun step(trackId: String, steps: Int) {
        viewModelScope.launch { timing.step(trackId, steps) }
    }

    fun resetTiming(trackId: String) {
        viewModelScope.launch { timing.reset(trackId) }
    }

    // The output playing now, and its own timing, for every song on it.
    val output: StateFlow<AudioOutput> = sound.output

    val outputTiming: StateFlow<OutputTiming> = timing.outputTimingFor(sound.output)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OutputTiming(automaticOutputTiming(sound.output.value.key), automatic = true))

    fun stepOutput(steps: Int) {
        val output = sound.output.value
        viewModelScope.launch { timing.stepOutput(output, steps) }
    }

    fun resetOutput() {
        val output = sound.output.value
        viewModelScope.launch { timing.resetOutput(output) }
    }

    // On the server too, for every app, when it keeps lyrics choices.
    fun hide(trackId: String) {
        viewModelScope.launch { repository.hide(trackId) }
    }

    fun show(trackId: String) {
        viewModelScope.launch { repository.show(trackId) }
    }

    private val foundNow = MutableStateFlow<FoundLyrics>(FoundLyrics.Looking(""))
    val found: StateFlow<FoundLyrics> = foundNow

    private val searchedNow = MutableStateFlow<SearchedLyrics>(SearchedLyrics.Nothing)
    val searched: StateFlow<SearchedLyrics> = searchedNow

    // Set when the server could not take a choice, until the next one.
    private val notTakenNow = MutableStateFlow(false)
    val notTaken: StateFlow<Boolean> = notTakenNow

    private var looking: Job? = null
    private var searching: Job? = null

    fun look(song: LyricsSong) {
        looking?.cancel()
        searching?.cancel()
        searchedNow.value = SearchedLyrics.Nothing
        notTakenNow.value = false
        foundNow.value = FoundLyrics.Looking(song.id)
        looking = viewModelScope.launch {
            foundNow.value = try {
                FoundLyrics.Ready(song.id, repository.candidatesFor(song))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FoundLyrics.Ready(song.id, CandidateSearch(emptyList(), emptySet(), onlineAllowed = false))
            }
        }
    }

    // Searches the server's sources when it keeps lyrics choices for the
    // song, or else the online library.
    fun search(trackId: String, query: String) {
        val words = query.trim()
        searching?.cancel()
        if (words.isEmpty()) {
            searchedNow.value = SearchedLyrics.Nothing
            return
        }
        val onServer = (foundNow.value as? FoundLyrics.Ready)?.search?.serverChoice != null
        searchedNow.value = SearchedLyrics.Searching
        searching = viewModelScope.launch {
            searchedNow.value = try {
                SearchedLyrics.Ready(if (onServer) repository.searchOnServer(trackId, words) else repository.searchOnline(words))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SearchedLyrics.Failed
            }
        }
    }

    // Uses the candidate for the song from now on: on this phone, or for a
    // server choice, on the server for every app. Its timing starts as the
    // new lyrics are written: an offset set for other lyrics would be wrong
    // for these. `onDone` runs once the choice is made; a server choice
    // the server could not take leaves the chooser open and says so.
    fun choose(trackId: String, candidate: LyricsCandidate, onDone: () -> Unit) {
        val pick = candidate.pick
        if (pick !is LyricsPick.OnServer) {
            viewModelScope.launch {
                timing.reset(trackId)
                repository.choose(trackId, candidate)
            }
            onDone()
            return
        }
        notTakenNow.value = false
        viewModelScope.launch {
            try {
                repository.chooseOnServer(trackId, pick.choice)
                timing.reset(trackId)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notTakenNow.value = true
            }
        }
    }
}

// What the chooser found for a song.
sealed interface FoundLyrics {
    val trackId: String

    data class Looking(override val trackId: String) : FoundLyrics
    data class Ready(override val trackId: String, val search: CandidateSearch) : FoundLyrics
}

// What a search by hand found.
sealed interface SearchedLyrics {
    data object Nothing : SearchedLyrics
    data object Searching : SearchedLyrics
    data class Ready(val found: List<LyricsCandidate>) : SearchedLyrics
    data object Failed : SearchedLyrics
}

private val MenuWidth = 280.dp

// What the lyrics menu shows: its options, or the timing control in their place.
private enum class MenuPage { Options, Timing }

// The lyrics menu, a glass card beside the small player's "..." button:
// where the lyrics came from, then other lyrics to choose, the timing, and
// hiding them for this song, or showing them again.
@Composable
fun LyricsMenu(
    visible: Boolean,
    anchor: IntRect?,
    state: LyricsState,
    trackId: String?,
    onDismiss: () -> Unit,
    onChooseOther: () -> Unit,
    model: LyricsMenuViewModel = hiltViewModel(),
) {
    val pages = rememberPopupPages(MenuPage.Options)
    LaunchedEffect(visible) {
        if (visible) pages.reset(MenuPage.Options)
    }
    GlassPopup(visible = visible, anchor = anchor, onDismiss = onDismiss, backdrop = LocalHaze.current, title = "Lyrics", onBack = pages::back) {
        if (trackId == null) return@GlassPopup
        PopupPager(pages) { page, _ ->
            Column(Modifier.width(MenuWidth).padding(6.dp)) {
                when (page) {
                    MenuPage.Options -> MenuOptions(
                        state,
                        trackId,
                        model,
                        onTiming = { pages.open(MenuPage.Timing) },
                        onChooseOther = {
                            onDismiss()
                            onChooseOther()
                        },
                        onDismiss = onDismiss,
                    )
                    MenuPage.Timing -> {
                        GlassMenuBack("Lyrics timing") { pages.back() }
                        TimingControl(trackId, model)
                    }
                }
            }
        }
    }
}

// Where the lyrics came from, in plain words, at the top of the menu.
private fun sourceLine(state: LyricsState): String = when (state) {
    is LyricsState.Found -> state.lyrics.sourceLine()
    LyricsState.HiddenForSong -> OctoStrings.t("lyrics.hidden_for_song")
    LyricsState.None -> "No lyrics found for this song"
    is LyricsState.Failed -> OctoStrings.t("lyrics.failed")
    LyricsState.Loading, LyricsState.Hidden -> "Looking for lyrics"
}

@Composable
private fun MenuOptions(
    state: LyricsState,
    trackId: String,
    model: LyricsMenuViewModel,
    onTiming: () -> Unit,
    onChooseOther: () -> Unit,
    onDismiss: () -> Unit,
) {
    val offset by remember(trackId) { model.offsetFor(trackId) }.collectAsStateWithLifecycle(0L)
    val output by model.output.collectAsStateWithLifecycle()
    val outputTiming by model.outputTiming.collectAsStateWithLifecycle()
    val lyrics = (state as? LyricsState.Found)?.lyrics
    val entries = buildList<Pair<Choice, () -> Unit>> {
        if (state == LyricsState.HiddenForSong) {
            add(
                Choice("Show lyrics again") to {
                    model.show(trackId)
                    onDismiss()
                },
            )
            add(Choice("Choose other lyrics") to onChooseOther)
        } else {
            add(Choice(if (lyrics == null) "Find lyrics" else "Choose other lyrics", "Every copy that can be found for this song") to onChooseOther)
            if (lyrics != null && lyrics.synced && !lyrics.instrumental) {
                val moved = timingSummary(offset, outputTiming.ms, output.label, outputTiming.automatic)
                add(Choice("Adjust timing", moved ?: "Move the words earlier or later") to onTiming)
            }
            if (lyrics != null) {
                add(
                    Choice("Hide lyrics for this song") to {
                        model.hide(trackId)
                        onDismiss()
                    },
                )
            }
        }
    }
    GlassMenuTitle(sourceLine(state))
    GlassMenuOptions(entries.map { it.first }, selected = -1, onPick = { entries[it].second() })
}

// Moves the lyrics earlier or later a twentieth of a second a tap, while
// they keep playing behind the menu: for this song, and for every song on
// the output playing now (the phone's speaker, a pair of earbuds).
@Composable
private fun TimingControl(trackId: String, model: LyricsMenuViewModel) {
    val offset by remember(trackId) { model.offsetFor(trackId) }.collectAsStateWithLifecycle(0L)
    val output by model.output.collectAsStateWithLifecycle()
    val outputTiming by model.outputTiming.collectAsStateWithLifecycle()
    Text(
        "If the words light up late, tap Earlier. If early, tap Later.",
        style = OctoType.caption,
        color = OctoColors.TextMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 12.dp),
    )
    TimingAdjuster(
        title = "This song",
        about = "For this song only, on every output.",
        offsetMs = offset,
        limitMs = TIMING_LIMIT_MS,
        onStep = { model.step(trackId, it) },
        onReset = { model.resetTiming(trackId) },
    )
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).height(1.dp).background(LineColour))
    Spacer(Modifier.height(8.dp))
    TimingAdjuster(
        title = output.label,
        about = outputTimingAbout(output.key, outputTiming.automatic),
        offsetMs = outputTiming.ms,
        limitMs = OUTPUT_TIMING_LIMIT_MS,
        onStep = model::stepOutput,
        onReset = model::resetOutput,
        canReset = !outputTiming.automatic,
        resetLabel = "Use automatic",
    )
}

private val RowShape = RoundedCornerShape(14.dp)
private val LineColour: Color @Composable @ReadOnlyComposable get() = OctoColors.TextPrimary.copy(alpha = 0.08f)

// The lyrics to choose from for the song playing, as the lines of a glass
// sheet: a search by hand at the top, for a song whose title or artist is
// filed wrong, then the lyrics showing now in the darker pill, then every
// other copy found. Each says where it is from, what its source calls it,
// and its first lines. Picking one uses it for this song from now on and
// closes the sheet; Done on the top line closes it as it is. With a server
// that keeps lyrics choices for every app, the list and the search come
// from the server, and a pick from it holds for every app, which one quiet
// line at the foot says.
@Composable
fun ColumnScope.LyricsChooser(now: NowPlaying, state: LyricsState, onDone: () -> Unit, model: LyricsMenuViewModel = hiltViewModel()) {
    val trackId = now.trackId ?: return
    LyricsChooser(
        song = LyricsSong(trackId, now.title.orEmpty(), now.artist.orEmpty(), now.album.orEmpty(), now.durationMs),
        state = state,
        onDone = onDone,
        model = model,
    )
}

@Composable
fun ColumnScope.LyricsChooser(song: LyricsSong, state: LyricsState, onDone: () -> Unit, model: LyricsMenuViewModel = hiltViewModel()) {
    val trackId = song.id
    LaunchedEffect(trackId) {
        model.look(song)
    }
    val found by model.found.collectAsStateWithLifecycle()
    val searched by model.searched.collectAsStateWithLifecycle()
    val notTaken by model.notTaken.collectAsStateWithLifecycle()
    var query by rememberSaveable(trackId) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val showing = (state as? LyricsState.Found)?.lyrics
    val pick: (LyricsCandidate, Boolean) -> Unit = { candidate, isShowing ->
        if (isShowing) onDone() else model.choose(trackId, candidate, onDone)
    }
    val side = Modifier.padding(horizontal = 16.dp)

    val ready = (found as? FoundLyrics.Ready)?.takeIf { it.trackId == trackId }
    val serverChoice = ready?.search?.serverChoice
    val onServer = serverChoice != null
    val current = showingPick(serverChoice, showing)

    Row(side.padding(start = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Choose lyrics", style = OctoType.section, color = OctoColors.TextPrimary, maxLines = 1, modifier = Modifier.semantics { heading() })
        Text(
            listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" by "),
            style = OctoType.caption,
            color = OctoColors.TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        QuietButton("Done", onDone)
    }

    val onlineAllowed = ready?.search?.onlineAllowed ?: true
    if (onServer || onlineAllowed) {
        val searchPlace = if (onServer) "your server" else "LRCLIB"
        GlassInput(
            value = query,
            onValueChange = { query = it },
            placeholder = if (onServer) "Search by title, or artist - title" else "Search LRCLIB by title or artist",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                model.search(trackId, query)
            }),
            modifier = side,
            trailing = {
                Box(
                    Modifier
                        .size(40.dp)
                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                            focus.clearFocus()
                            model.search(trackId, query)
                        }
                        .semantics { contentDescription = "Search" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(OctoIcons.Search), contentDescription = null, tint = OctoColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
            },
        )
        when (val result = searched) {
            SearchedLyrics.Nothing -> Unit
            SearchedLyrics.Searching -> QuietLine("Searching $searchPlace", side)
            SearchedLyrics.Failed -> QuietLine("Could not reach $searchPlace", side)
            is SearchedLyrics.Ready -> {
                SectionTitle("Search results", side)
                if (result.found.isEmpty()) QuietLine("Nothing found for that", side)
                result.found.forEachIndexed { index, candidate ->
                    val isShowing = current != null && candidate.pick == current
                    if (index > 0) Hairline(side)
                    CandidateRow(candidate, isShowing, song, byHand = true, modifier = side) { pick(candidate, isShowing) }
                }
            }
        }
    } else {
        QuietLine("Online lyrics are off in Settings, so only your server and this phone are searched.", side)
    }

    SectionTitle("For this song", side)
    if (notTaken) QuietLine("Your server could not use those lyrics this time. Try again, or pick others.", side)
    when (val result = found) {
        is FoundLyrics.Looking -> QuietLine("Looking for lyrics", side)
        is FoundLyrics.Ready -> {
            if (result.trackId != trackId) return
            val list = remember(result, current, showing) { candidateList(result.search.found, current, showing) }
            if (list.items.isEmpty()) QuietLine("No lyrics found for this song", side)
            list.items.forEachIndexed { index, candidate ->
                val isShowing = index == list.showing
                if (index > 0) Hairline(side, drawn = index - 1 != list.showing)
                CandidateRow(candidate, isShowing, song, byHand = false, modifier = side) { pick(candidate, isShowing) }
            }
            missedLine(result.search.missed)?.let { QuietLine(it, side) }
        }
    }
    if (onServer) QuietLine(SERVER_LYRICS_NOTE, side.padding(top = 8.dp))
    Spacer(Modifier.height(8.dp))
}

// The note at the chooser's foot while its lyrics come from the server.
const val SERVER_LYRICS_NOTE = "Lyrics picked from your server show on all your devices and apps."

// The lyrics chooser in a large glass panel in the middle of the screen,
// since it holds a search and previews. It rises above the keyboard while
// the search is typed, and the list scrolls within it.
@Composable
fun LyricsChooserPanel(visible: Boolean, now: NowPlaying, model: PlayerViewModel, backdrop: HazeState, onDismiss: () -> Unit) {
    GlassPopup(
        visible = visible,
        anchor = null,
        onDismiss = onDismiss,
        backdrop = backdrop,
        title = "Choose lyrics",
        maxWidth = 440.dp,
        heightShare = 0.8f,
    ) {
        val lyrics by model.lyrics.collectAsStateWithLifecycle()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 18.dp, bottom = 6.dp)) {
            LyricsChooser(now, lyrics, onDone = onDismiss)
        }
    }
}

internal fun lyricsStateForSong(
    targetTrackId: String,
    playingTrackId: String?,
    liveState: LyricsState,
): LyricsState {
    if (playingTrackId == null || targetTrackId != playingTrackId) return LyricsState.None
    if (liveState is LyricsState.Found && liveState.trackId != targetTrackId) return LyricsState.None
    return liveState
}

@Composable
fun LyricsChooserForSongPanel(
    song: LyricsSong?,
    backdrop: HazeState,
    onDismiss: () -> Unit,
    playerModel: PlayerViewModel = hiltViewModel(),
) {
    var last by remember { mutableStateOf<LyricsSong?>(null) }
    if (song != null) last = song
    GlassPopup(
        visible = song != null,
        anchor = null,
        onDismiss = onDismiss,
        backdrop = backdrop,
        title = "Choose lyrics",
        maxWidth = 440.dp,
        heightShare = 0.8f,
    ) {
        val target = song ?: last ?: return@GlassPopup
        val now by playerModel.now.collectAsStateWithLifecycle()
        val liveLyrics by playerModel.lyrics.collectAsStateWithLifecycle()
        val state = lyricsStateForSong(target.id, now.trackId, liveLyrics)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 18.dp, bottom = 6.dp)) {
            LyricsChooser(song = target, state = state, onDone = onDismiss)
        }
    }
}

// Which sources could not be reached this time, in plain words.
private fun missedLine(missed: Set<LyricsSource>): String? {
    val names = buildList {
        if (LyricsSource.Server in missed) add("your server")
        if (LyricsSource.Online in missed) add("LRCLIB")
        if (LyricsSource.SongFile in missed || LyricsSource.LyricsFile in missed) add("the song's files")
    }
    return if (names.isEmpty()) null else "Could not reach ${names.joinToString(" or ")} this time."
}

// One set of lyrics to choose: where it is from, what it is, and its
// first two lines. The one showing now sits in the darker pill with a check.
@Composable
private fun CandidateRow(
    candidate: LyricsCandidate,
    showing: Boolean,
    song: LyricsSong,
    byHand: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val detail = candidateDetail(candidate, song, byHand)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RowShape)
            .clickable(role = Role.Button, onClickLabel = if (showing) "Keep these lyrics" else "Use these lyrics", onClick = onClick)
            .semantics { if (showing) stateDescription = "Showing now" },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (showing) Box(Modifier.matchParentSize().background(OctoColors.AccentSelected, RowShape))
        SelectedFill(showing) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(candidateLabel(candidate), style = OctoType.bodySmall, color = OctoColors.TextPrimary)
                    if (detail.isNotEmpty()) {
                        Text(detail, style = OctoType.caption, color = OctoColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val preview = if (candidate.kind == LyricsKind.Instrumental) listOf(OctoStrings.t("lyrics.instrumental")) else candidate.preview
                    if (preview.isNotEmpty()) {
                        Text(
                            preview.joinToString("\n"),
                            style = OctoType.caption,
                            color = OctoColors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (showing) {
                    Icon(painterResource(OctoIcons.Check), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

// What a candidate is: for the server's "Automatic", what it does; for a
// copy from the online library or the server's sources, its title and
// artist when they differ from the song's (or it came from a search by
// hand), its album and length; then how it is timed.
private fun candidateDetail(candidate: LyricsCandidate, song: LyricsSong, byHand: Boolean): String {
    val parts = mutableListOf<String>()
    if (candidate.pick == LyricsPick.OnServer(LYRICS_AUTO)) {
        parts += if (candidate.lyrics == null) "Let your server find the best match" else "Found by your server"
    }
    val copy = candidate.origin == CandidateOrigin.OnlineMatch ||
        candidate.origin == CandidateOrigin.OnlineSearch ||
        candidate.origin == CandidateOrigin.ServerCopy
    if (copy) {
        val otherName = byHand || matchKey(candidate.title) != matchKey(song.title)
        if (otherName && candidate.title.isNotBlank()) {
            parts += if (candidate.artist.isNotBlank()) "${candidate.title} by ${candidate.artist}" else candidate.title
        }
        if (candidate.album.isNotBlank()) parts += candidate.album
        if (candidate.durationMs >= 1_000) parts += (candidate.durationMs / 1_000).toInt().asClock()
    }
    if (candidate.lyrics != null || candidate.origin == CandidateOrigin.ServerCopy) {
        candidate.kind.label.takeIf(String::isNotEmpty)?.let { parts += it }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier) {
    Text(
        text,
        style = OctoType.label,
        color = OctoColors.TextSecondary,
        modifier = modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun QuietLine(text: String, modifier: Modifier) {
    Text(
        text,
        style = OctoType.caption,
        color = OctoColors.TextMuted,
        modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

// A 1dp line between rows, kept (undrawn) beside the darker pill so the
// rows never shift.
@Composable
private fun Hairline(modifier: Modifier, drawn: Boolean = true) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(1.dp)
            .background(if (drawn) LineColour else Color.Transparent),
    )
}

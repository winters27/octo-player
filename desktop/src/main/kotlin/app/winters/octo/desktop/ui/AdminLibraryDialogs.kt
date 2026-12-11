package app.winters.octo.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.DesktopType
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.design.PopupPadding
import app.winters.octo.design.SettingsSize
import app.winters.octo.design.Space
import app.winters.octo.design.TextAction
import app.winters.octo.design.Txt
import app.winters.octo.design.WholeTxt
import app.winters.octo.design.scrollFades
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.NoticeAction
import app.winters.octo.desktop.catchUp
import app.winters.octo.desktop.pages.SheetMainButton
import app.winters.octo.desktop.pages.capsMiddle
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.desktop.songfix.ADMIN_ACTION_MOVE_TO_TRASH
import app.winters.octo.desktop.songfix.TagDraft
import app.winters.octo.desktop.songfix.computeTagEdits
import app.winters.octo.desktop.songfix.effectiveLibrarySongId
import app.winters.octo.desktop.songfix.moveSongsToTrash
import app.winters.octo.desktop.songfix.tagDraftOf
import app.winters.octo.desktop.songfix.undoLibraryAction
import app.winters.octo.health.countText
import app.winters.octo.health.deleteBody
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.subsonic.LIBRARY_ACTION_RETAG
import app.winters.octo.subsonic.LibraryActionState
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

fun showEditTagsDialog(app: AppState, song: Song) {
    val firstFocus = FocusRequester()
    app.popups.showCentred(
        width = SettingsSize.Sheet + Space.Section,
        maxHeight = SettingsSize.SheetMax,
        scrim = true,
        scrollsItself = true,
        first = firstFocus,
        holdTop = true,
    ) { close ->
        EditTagsDialog(app, song, firstFocus, close)
    }
}

@Composable
private fun ColumnScope.EditTagsDialog(
    app: AppState,
    song: Song,
    firstFocus: FocusRequester,
    close: () -> Unit,
) {
    val initial = remember(song) { tagDraftOf(song) }
    var draft by remember(song) { mutableStateOf(initial) }
    var saving by remember(song) { mutableStateOf(false) }
    var error by remember(song) { mutableStateOf<String?>(null) }
    val active = remember { AtomicBoolean(true) }
    DisposableEffect(Unit) {
        onDispose { active.set(false) }
    }
    val changed = remember(initial, draft) { computeTagEdits(initial, draft) }
    val targetId = remember(song) { app.effectiveLibrarySongId(song) }
    val targetSong = remember(song, targetId) { if (targetId == song.id) song else song.copy(id = targetId) }

    fun save() {
        val client = app.connection?.client
        if (client == null) {
            error = SongFixWords.OFFLINE
            return
        }
        if (changed.isEmpty() || saving) return
        val edits = changed
        val nextTitle = draft.title.trim().ifEmpty { song.title }
        saving = true
        error = null
        app.scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    client.libraryAction(targetId, LIBRARY_ACTION_RETAG, edits)
                }
                if (result.outcome == LibraryActionState.Applied) {
                    if (active.get()) close()
                    app.catchUp()
                    val words = "Updated tags for $nextTitle"
                    app.passingNotice(
                        words,
                        NoticeAction(words, SongFixWords.UNDO) {
                            app.undoLibraryAction(targetSong, "Restored previous tags for ${song.title}")
                        },
                    )
                } else {
                    val message = result.detail?.takeIf(String::isNotBlank) ?: "Could not save tags."
                    if (active.get()) {
                        error = message
                        saving = false
                    } else {
                        app.passingNotice(message)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubsonicException) {
                val message = e.userMessage()
                if (active.get()) {
                    error = message
                    saving = false
                } else {
                    app.passingNotice(message)
                }
            } catch (e: Exception) {
                if (active.get()) {
                    error = SongFixWords.SERVER_UNREACHABLE
                    saving = false
                } else {
                    app.passingNotice(SongFixWords.SERVER_UNREACHABLE)
                }
            }
        }
    }

    val titleCaps = capsMiddle(DesktopType.pageTitle)
    val closeCaps = capsMiddle(OctoType.label)
    Column(
        Modifier.fillMaxWidth().padding(start = Space.L, end = Space.S, top = Space.M, bottom = Space.S),
        verticalArrangement = Arrangement.spacedBy(Space.Xxs),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M)) {
            WholeTxt(
                "Edit tags",
                DesktopType.pageTitle,
                OctoColors.TextPrimary,
                Modifier.weight(1f).alignBy { it[FirstBaseline] - titleCaps }.semantics { heading() },
            )
            TextAction(
                SongFixWords.CLOSE,
                close,
                Modifier.alignBy { it[FirstBaseline] - closeCaps },
                enabled = !saving,
            )
        }
        Txt(SongFixWords.songLine(song.title, song.displayArtist ?: song.artist.orEmpty()), DesktopType.body, OctoColors.TextMuted, maxLines = 2)
    }

    val scroll = rememberScrollState()
    Box(Modifier.weight(1f, fill = false)) {
        Column(
            Modifier
                .fillMaxWidth()
                .scrollFades(scroll, Space.Page, eased = true)
                .verticalScroll(scroll)
                .padding(horizontal = Space.L, vertical = Space.S),
            verticalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            TagInputField("Title", draft.title, { draft = draft.copy(title = it); error = null }, enabled = !saving, focusRequester = firstFocus, onSubmit = ::save, onEscape = close)
            TagInputField("Artist", draft.artist, { draft = draft.copy(artist = it); error = null }, enabled = !saving, onSubmit = ::save, onEscape = close)
            TagInputField("Album", draft.album, { draft = draft.copy(album = it); error = null }, enabled = !saving, onSubmit = ::save, onEscape = close)
            TagInputField("Album artist", draft.albumArtist, { draft = draft.copy(albumArtist = it); error = null }, enabled = !saving, onSubmit = ::save, onEscape = close)
            TagInputField("Genre", draft.genre, { draft = draft.copy(genre = it); error = null }, enabled = !saving, onSubmit = ::save, onEscape = close)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                TagInputField("Year", draft.year, { draft = draft.copy(year = it); error = null }, Modifier.weight(1f), enabled = !saving, onSubmit = ::save, onEscape = close)
                TagInputField("Track #", draft.track, { draft = draft.copy(track = it); error = null }, Modifier.weight(1f), enabled = !saving, onSubmit = ::save, onEscape = close)
                TagInputField("Disc #", draft.disc, { draft = draft.copy(disc = it); error = null }, Modifier.weight(1f), enabled = !saving, onSubmit = ::save, onEscape = close)
            }
            error?.let { message ->
                Txt(message, DesktopType.meta, OctoColors.ErrorWords, maxLines = 4)
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(FrameSize.Hairline).background(OctoColors.TextPrimary.copy(alpha = 0.12f)))
        Row(
            Modifier
                .fillMaxWidth()
                .background(OctoColors.TextPrimary.copy(alpha = 0.04f))
                .padding(horizontal = Space.L, vertical = Space.M),
            horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlazeCapsule(null, SongFixWords.CANCEL, close, enabled = !saving)
            AccentButton(
                "Save",
                ::save,
                Modifier.widthIn(min = SheetMainButton),
                enabled = changed.isNotEmpty() && !saving,
                loading = saving,
                size = ButtonSize.Medium,
            )
        }
    }
}

@Composable
private fun TagInputField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onSubmit: (() -> Unit)? = null,
    onEscape: (() -> Unit)? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
        Txt(label, DesktopType.label, OctoColors.TextSecondary)
        GlassField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = label,
            focusRequester = focusRequester,
            onSubmit = onSubmit,
            onEscape = onEscape,
            enabled = enabled,
            name = label,
        )
    }
}

fun askToMoveToTrash(app: AppState, songs: List<Song>) {
    if (songs.isEmpty()) return
    val cancelFocus = FocusRequester()
    val names = songs.singleOrNull()?.title ?: countText(songs.size, "song", "songs")
    val keepDays = app.health.actions?.keepDays ?: 0
    val title = if (songs.size == 1) "Move to Trash?" else "Move ${countText(songs.size, "song", "songs")} to Trash?"
    app.popups.showCentred(width = SettingsSize.Sheet, scrim = true, first = cancelFocus) { close ->
        Txt(
            title,
            DesktopType.section,
            OctoColors.TextPrimary,
            Modifier.padding(horizontal = Space.Xl, vertical = Space.M).semantics { heading() },
            maxLines = 2,
        )
        PopupPadding {
            Txt(deleteBody(names, keepDays), DesktopType.body, OctoColors.TextSecondary, maxLines = 8)
            Row(
                Modifier.fillMaxWidth().padding(top = Space.S),
                horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlazeCapsule(null, SongFixWords.CANCEL, close, Modifier.focusRequester(cancelFocus))
                AccentButton(
                    ADMIN_ACTION_MOVE_TO_TRASH,
                    {
                        close()
                        app.moveSongsToTrash(songs)
                    },
                    Modifier.widthIn(min = SheetMainButton),
                    size = ButtonSize.Medium,
                    fill = OctoColors.DestructiveFill,
                )
            }
        }
    }
}

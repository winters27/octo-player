package app.winters.octo.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.Corner
import app.winters.octo.design.DesktopType
import app.winters.octo.design.Focus
import app.winters.octo.design.FrameSize
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.Glyph
import app.winters.octo.design.IconSize
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.RowHeight
import app.winters.octo.design.SettingsSize
import app.winters.octo.design.Space
import app.winters.octo.design.Spinner
import app.winters.octo.design.TextAction
import app.winters.octo.design.Txt
import app.winters.octo.design.WholeTxt
import app.winters.octo.design.hoverLift
import app.winters.octo.design.scrollFades
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.library.isOutsideSong
import app.winters.octo.desktop.lyrics.LyricsSong
import app.winters.octo.desktop.lyrics.showLyricsChooser
import app.winters.octo.desktop.pages.FormType
import app.winters.octo.desktop.pages.RowAction
import app.winters.octo.desktop.pages.SheetMainButton
import app.winters.octo.desktop.pages.capsMiddle
import app.winters.octo.desktop.pages.lookUpSong
import app.winters.octo.desktop.songfix.ADMIN_ACTION_EDIT_TAGS
import app.winters.octo.desktop.songfix.effectiveLibrarySongId
import app.winters.octo.desktop.songfix.fixSongCover
import app.winters.octo.desktop.songfix.listsSongFix
import app.winters.octo.desktop.songfix.offersOctoAdminLibraryActions
import app.winters.octo.desktop.versions.listsStreamVersions
import app.winters.octo.songfix.SongFixEvent
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixSubmitKind
import app.winters.octo.songfix.SongFixTarget
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.subsonic.FixIssue
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.refusalNote
import app.winters.octo.server.songFixIssues
import app.winters.octo.subsonic.PutBackInfo
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.WrongVersionKind

fun showSongFix(
    app: AppState,
    song: Song,
    entryId: String? = null,
    outsideHint: Boolean? = null,
) {
    val done = FocusRequester()
    val effectiveId = app.effectiveLibrarySongId(song)
    val outside = outsideHint ?: isOutsideSong(song, app.library?.index, canFetch = app.fetches != null)
    val isFind = outside && app.fetches?.landedId(song.id) == null
    val target = SongFixTarget(
        songId = effectiveId,
        title = song.title,
        artist = song.displayArtist ?: song.artist.orEmpty(),
        entryId = entryId,
        isFind = isFind,
    )
    val openEvent = when {
        app.connection == null -> SongFixEvent.Open(target, online = false)
        !app.listsSongFix && isFind && app.listsStreamVersions -> SongFixEvent.OpenStreamFallback(target)
        else -> SongFixEvent.Open(target, online = true)
    }
    app.popups.showCentred(
        width = SettingsSize.Sheet + Space.Section,
        maxHeight = SettingsSize.SheetMax,
        scrim = true,
        scrollsItself = true,
        first = done,
        holdTop = true,
    ) { close ->
        SongFixDialog(app, song, target, openEvent, done, close)
    }
}

@Composable
private fun ColumnScope.SongFixDialog(
    app: AppState,
    song: Song,
    target: SongFixTarget,
    openEvent: SongFixEvent,
    doneFocus: FocusRequester,
    close: () -> Unit,
) {
    val session = remember(target.songId, target.entryId) {
        app.songFix.attach(target, openEvent)
    }
    val state by session.state.collectAsState()
    val playerState by app.player.state.collectAsState()

    DisposableEffect(session) {
        onDispose { session.detach() }
    }

    LaunchedEffect(playerState.current?.key) {
        session.dispatch(SongFixEvent.EntryChanged(playerState.current?.key?.toString()))
    }

    LaunchedEffect(state) {
        if (state is SongFixSheetState.Closed || state is SongFixSheetState.ManualPick) {
            close()
        }
    }

    fun chooseStreamVersion(video: String?) {
        val playing = app.player.state.value.current
        session.chooseStreamVersion(video, playing?.key?.toString(), playing?.song?.id)
    }

    fun submit(kind: SongFixSubmitKind) {
        session.submit(kind)
    }

    when (val current = state) {
        SongFixSheetState.Closed -> Unit
        is SongFixSheetState.StreamVersions -> {
            VersionsContent(
                view = viewOf(current.versions),
                songLine = SongFixWords.songLine(target.title, target.artist),
                done = close,
                retry = { session.retry() },
                pick = { chooseStreamVersion(it) },
                undo = { chooseStreamVersion(null) },
                doneFocus = doneFocus,
            )
            if (current.options?.metadataPaths?.canChooseLyrics != false) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.Xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextAction(
                        SongFixWords.WRONG_LYRICS_LINK,
                        {
                            close()
                            showLyricsChooser(app, LyricsSong.of(song))
                        },
                        icon = OctoIcons.Lyrics,
                    )
                }
            }
        }
        else -> {
            FixHeader(
                title = SongFixWords.TITLE,
                songLine = SongFixWords.songLine(target.title, target.artist),
                subtitle = if (current is SongFixSheetState.Chooser) SongFixWords.SUBTITLE else null,
                done = close,
                doneFocus = doneFocus,
            )
            when (current) {
                is SongFixSheetState.Offline -> FixStatusBody(
                    icon = OctoIcons.Info,
                    title = SongFixWords.OFFLINE,
                    detail = null,
                    error = false,
                ) {
                    GlazeCapsule(null, SongFixWords.TRY_AGAIN, { session.retry() })
                    GlazeCapsule(null, SongFixWords.DONE, close)
                }
                is SongFixSheetState.Loading -> {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.Xl),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.M),
                    ) {
                        Spinner()
                        Txt(SongFixWords.LOADING, DesktopType.body, OctoColors.TextSecondary, maxLines = 3)
                    }
                }
                is SongFixSheetState.LoadFailed -> FixStatusBody(
                    icon = OctoIcons.Error,
                    title = SongFixWords.FAILED_TITLE,
                    detail = current.message,
                    error = true,
                ) {
                    if (current.retryable) {
                        GlazeCapsule(null, SongFixWords.TRY_AGAIN, { session.retry() })
                    }
                    GlazeCapsule(null, SongFixWords.DONE, close)
                }
                is SongFixSheetState.Chooser -> {
                    val scroll = rememberScrollState()
                    val canAdminEditTags = app.offersOctoAdminLibraryActions(song, outsideHint = false)
                    Box(Modifier.weight(1f, fill = false)) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .scrollFades(scroll, Space.Page, eased = true)
                                .verticalScroll(scroll)
                                .padding(horizontal = Space.L, vertical = Space.S),
                            verticalArrangement = Arrangement.spacedBy(Space.M),
                        ) {
                            current.putBack?.let { info ->
                                PutBackCard(
                                    info = info,
                                    enabled = current.canPutBack,
                                    loading = current.submitting && current.submittingKind == SongFixSubmitKind.PutBack,
                                    onPutBack = { submit(SongFixSubmitKind.PutBack) },
                                )
                            }
                            if (!current.options.canReplace) {
                                val reason = current.options.roleReason?.trim()?.takeIf(String::isNotEmpty)
                                    ?: if (!current.hasAnyAction) SongFixWords.NOTHING_AVAILABLE else null
                                reason?.let { NoticeBanner(it, error = false) }
                            }
                            if (!app.outsideMusic.savesOutside) NoticeBanner(refusalNote(app.outsideMusic, OutsideAdd.None), error = false)
                            Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
                                songFixIssues(app.outsideMusic.savesOutside, FixIssue.entries).forEach { issue ->
                                    val chosen = current.selectedIssue == issue
                                    IssueCard(
                                        issue = issue,
                                        selected = chosen,
                                        enabled = !current.submitting,
                                        onClick = { session.dispatch(SongFixEvent.SelectIssue(issue)) },
                                    )
                                    if (chosen && current.showsMismatchChips) {
                                        MismatchSelector(
                                            selected = current.selectedMismatch,
                                            enabled = !current.submitting,
                                            onSelect = { kind ->
                                                val nextKind = if (current.selectedMismatch == kind) null else kind
                                                session.dispatch(SongFixEvent.SelectMismatch(nextKind))
                                            },
                                        )
                                    }
                                    if (chosen && current.showsMetadataPaths) {
                                        MetadataRoutesRow(
                                            canChooseLyrics = current.options.metadataPaths.canChooseLyrics,
                                            canLookupTags = current.options.metadataPaths.canLookupTags,
                                            canSwapCover = current.options.metadataPaths.canSwapCover,
                                            canEditTags = canAdminEditTags,
                                            onChooseLyrics = {
                                                close()
                                                showLyricsChooser(app, LyricsSong.of(song))
                                            },
                                            onLookupTags = {
                                                close()
                                                lookUpSong(app, song, settle = null)
                                            },
                                            onSwapCover = {
                                                close()
                                                app.fixSongCover(song)
                                            },
                                            onEditTags = {
                                                close()
                                                showEditTagsDialog(app, song)
                                            },
                                        )
                                    }
                                }
                            }
                            if (!current.options.canReplace && current.options.canRequestFix && current.isAudioIssue) {
                                GlassField(
                                    value = current.requestNote,
                                    onValueChange = { session.dispatch(SongFixEvent.UpdateRequestNote(it)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = SongFixWords.REQUEST_NOTE_HINT,
                                    enabled = !current.submitting,
                                    onEscape = close,
                                    name = SongFixWords.REQUEST_NOTE_HINT,
                                )
                            }
                            current.errorMessage?.let { message ->
                                NoticeBanner(message, error = true)
                            }
                        }
                    }
                    FixStickyFooter {
                        when {
                            current.options.canReplace -> {
                                if (current.options.canPickManually) {
                                    GlazeCapsule(
                                        OctoIcons.Search,
                                        SongFixWords.PICK_MANUALLY,
                                        { submit(SongFixSubmitKind.ManualPick) },
                                        enabled = current.canSubmitManualPick,
                                    )
                                }
                                AccentButton(
                                    SongFixWords.FIND_AND_REPLACE,
                                    { submit(SongFixSubmitKind.Replace) },
                                    Modifier.widthIn(min = SheetMainButton),
                                    enabled = current.canSubmitReplace,
                                    loading = current.submitting && current.submittingKind == SongFixSubmitKind.Replace,
                                    size = ButtonSize.Medium,
                                )
                            }
                            current.options.canRequestFix -> {
                                AccentButton(
                                    SongFixWords.REQUEST_FIX,
                                    { submit(SongFixSubmitKind.RequestFix) },
                                    Modifier.widthIn(min = SheetMainButton),
                                    enabled = current.canSubmitRequestFix,
                                    loading = current.submitting && current.submittingKind == SongFixSubmitKind.RequestFix,
                                    size = ButtonSize.Medium,
                                )
                            }
                            current.options.canPickManually -> {
                                AccentButton(
                                    SongFixWords.PICK_MANUALLY,
                                    { submit(SongFixSubmitKind.ManualPick) },
                                    Modifier.widthIn(min = SheetMainButton),
                                    enabled = current.canSubmitManualPick,
                                    loading = current.submitting && current.submittingKind == SongFixSubmitKind.ManualPick,
                                    size = ButtonSize.Medium,
                                )
                            }
                            else -> {
                                GlazeCapsule(null, SongFixWords.DONE, close)
                            }
                        }
                    }
                }
                is SongFixSheetState.Working -> {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.Xl),
                        verticalArrangement = Arrangement.spacedBy(Space.M),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Space.M),
                        ) {
                            Spinner()
                            Column(verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
                                Txt(
                                    current.snapshot.stageText?.takeIf(String::isNotBlank) ?: SongFixWords.WORKING_DEFAULT,
                                    DesktopType.emphasis,
                                    OctoColors.TextPrimary,
                                    maxLines = 3,
                                )
                                SongFixWords.candidateProgress(current.snapshot.candidateIndex, current.snapshot.candidateTotal)?.let { progress ->
                                    Txt(progress, DesktopType.meta, OctoColors.TextSecondary)
                                }
                            }
                        }
                        if (current.connectionLost) {
                            NoticeBanner(SongFixWords.CONNECTION_LOST_POLLING, error = false)
                        }
                    }
                    FixStickyFooter {
                        GlazeCapsule(null, SongFixWords.CLOSE, close)
                    }
                }
                is SongFixSheetState.ManualPick -> {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.Xl),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.M),
                    ) {
                        Spinner()
                        Txt(SongFixWords.MANUAL_PICK_OPENING, DesktopType.body, OctoColors.TextSecondary)
                    }
                }
                is SongFixSheetState.RequestSent -> FixStatusBody(
                    icon = OctoIcons.Check,
                    title = SongFixWords.REQUEST_SENT_TITLE,
                    detail = current.snapshot.detail?.takeIf(String::isNotBlank) ?: SongFixWords.REQUEST_SENT_DETAIL,
                    error = false,
                ) {
                    GlazeCapsule(null, SongFixWords.DONE, close)
                }
                is SongFixSheetState.Done -> FixStatusBody(
                    icon = OctoIcons.Check,
                    title = if (current.wasPutBack) SongFixWords.PUT_BACK_DONE else SongFixWords.DONE_TITLE,
                    detail = current.snapshot.detail?.takeIf(String::isNotBlank)
                        ?: if (current.wasPutBack) null else SongFixWords.DONE_DETAIL,
                    error = false,
                ) {
                    GlazeCapsule(null, SongFixWords.DONE, close)
                }
                is SongFixSheetState.NotFound -> FixStatusBody(
                    icon = OctoIcons.Info,
                    title = SongFixWords.NOT_FOUND_TITLE,
                    detail = current.snapshot.detail?.takeIf(String::isNotBlank) ?: SongFixWords.NOT_FOUND_DETAIL,
                    error = false,
                ) {
                    GlazeCapsule(null, SongFixWords.BACK, { session.dispatch(SongFixEvent.BackToChooser) })
                    if (current.options.canPickManually) {
                        AccentButton(
                            SongFixWords.PICK_MANUALLY,
                            { submit(SongFixSubmitKind.ManualPick) },
                            Modifier.widthIn(min = SheetMainButton),
                            size = ButtonSize.Medium,
                        )
                    }
                }
                is SongFixSheetState.Failed -> FixStatusBody(
                    icon = OctoIcons.Error,
                    title = SongFixWords.FAILED_TITLE,
                    detail = current.message,
                    error = true,
                ) {
                    GlazeCapsule(null, SongFixWords.BACK, { session.dispatch(SongFixEvent.BackToChooser) })
                    if (current.options.canPickManually) {
                        AccentButton(
                            SongFixWords.PICK_MANUALLY,
                            { submit(SongFixSubmitKind.ManualPick) },
                            Modifier.widthIn(min = SheetMainButton),
                            size = ButtonSize.Medium,
                        )
                    }
                }
                is SongFixSheetState.StreamVersions, SongFixSheetState.Closed -> Unit
            }
        }
    }
}

@Composable
private fun FixHeader(
    title: String,
    songLine: String,
    subtitle: String?,
    done: () -> Unit,
    doneFocus: FocusRequester?,
) {
    val titleCaps = capsMiddle(DesktopType.pageTitle)
    val doneCaps = capsMiddle(OctoType.label)
    Column(
        Modifier.fillMaxWidth().padding(start = Space.L, end = Space.S, top = Space.M, bottom = Space.S),
        verticalArrangement = Arrangement.spacedBy(Space.Xxs),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M)) {
            WholeTxt(
                title,
                DesktopType.pageTitle,
                OctoColors.TextPrimary,
                Modifier.weight(1f).alignBy { it[FirstBaseline] - titleCaps }.semantics { heading() },
            )
            TextAction(
                SongFixWords.DONE,
                done,
                Modifier.alignBy { it[FirstBaseline] - doneCaps }.then(if (doneFocus != null) Modifier.focusRequester(doneFocus) else Modifier),
            )
        }
        Txt(songLine, DesktopType.body, OctoColors.TextMuted, maxLines = 2)
        if (subtitle != null) {
            Txt(subtitle, DesktopType.meta, OctoColors.TextSecondary, Modifier.padding(top = Space.Xs), maxLines = 2)
        }
    }
}

@Composable
private fun PutBackCard(
    info: PutBackInfo,
    enabled: Boolean,
    loading: Boolean,
    onPutBack: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Corner.PanelShape)
            .background(OctoColors.SurfaceRaised)
            .border(FrameSize.Hairline, OctoColors.Edge, Corner.PanelShape)
            .padding(horizontal = Space.L, vertical = Space.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.M),
    ) {
        Glyph(OctoIcons.History, size = IconSize.Toolbar, tint = OctoColors.Accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
            Txt(SongFixWords.PUT_BACK_TITLE, DesktopType.emphasis, OctoColors.TextPrimary, maxLines = 2)
            Txt(SongFixWords.putBackSummary(info), DesktopType.meta, OctoColors.TextSecondary, maxLines = 3)
        }
        AccentButton(
            SongFixWords.PUT_BACK_ACTION,
            onPutBack,
            enabled = enabled,
            loading = loading,
            size = ButtonSize.Small,
        )
    }
}

@Composable
private fun IssueCard(
    issue: FixIssue,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val fill = if (selected) OctoColors.AccentSelected else OctoColors.SurfaceRaised
    val borderColor = if (selected) OctoColors.Accent.copy(alpha = 0.65f) else OctoColors.Edge
    val titleColor = if (selected) OctoColors.SelectedWords else OctoColors.TextPrimary
    val detailColor = if (selected) OctoColors.SelectedWords else OctoColors.TextSecondary
    val caps = capsMiddle(DesktopType.tableTitle)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = RowHeight.Roomy)
            .alpha(if (enabled) 1f else 0.6f)
            .clip(Corner.PanelShape)
            .background(fill)
            .border(FrameSize.Hairline, borderColor, Corner.PanelShape)
            .hoverLift(Corner.PanelShape, clickable = enabled)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected }
            .padding(horizontal = Space.L, vertical = Space.M),
        horizontalArrangement = Arrangement.spacedBy(Space.M),
    ) {
        Column(Modifier.weight(1f).alignBy(FirstBaseline), verticalArrangement = Arrangement.spacedBy(Space.Xxs)) {
            Txt(SongFixWords.issueTitle(issue), DesktopType.tableTitle, titleColor, maxLines = 2)
            Txt(SongFixWords.issueDetail(issue), DesktopType.meta, detailColor, maxLines = 3)
        }
        Box(
            Modifier.size(IconSize.Toolbar).alignBy { it.measuredHeight / 2 + caps },
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Glyph(OctoIcons.Check, size = IconSize.Table, tint = OctoColors.SelectedWords)
            }
        }
    }
}

@Composable
private fun MismatchSelector(
    selected: WrongVersionKind?,
    enabled: Boolean,
    onSelect: (WrongVersionKind) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.M, end = Space.Xs, top = Space.Xs, bottom = Space.Xs),
        verticalArrangement = Arrangement.spacedBy(Space.S),
    ) {
        Txt(SongFixWords.MISMATCH_PROMPT, DesktopType.label, OctoColors.TextSecondary)
        WrongVersionKind.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.S)) {
                pair.forEach { kind ->
                    val chosen = selected == kind
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = Focus.MinTarget + Space.M)
                            .clip(Corner.ControlShape)
                            .background(if (chosen) OctoColors.AccentSelected else OctoColors.SurfaceRaised)
                            .border(
                                FrameSize.Hairline,
                                if (chosen) OctoColors.Accent.copy(alpha = 0.65f) else OctoColors.Edge,
                                Corner.ControlShape,
                            )
                            .hoverLift(Corner.ControlShape, clickable = enabled)
                            .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(kind) }
                            .semantics(mergeDescendants = true) { this.selected = chosen }
                            .padding(horizontal = Space.M, vertical = Space.S),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.Xs),
                    ) {
                        if (chosen) Glyph(OctoIcons.Check, size = IconSize.Inline, tint = OctoColors.SelectedWords)
                        Txt(
                            SongFixWords.mismatchLabel(kind),
                            DesktopType.meta,
                            if (chosen) OctoColors.SelectedWords else OctoColors.TextPrimary,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataRoutesRow(
    canChooseLyrics: Boolean,
    canLookupTags: Boolean,
    canSwapCover: Boolean,
    canEditTags: Boolean,
    onChooseLyrics: () -> Unit,
    onLookupTags: () -> Unit,
    onSwapCover: () -> Unit,
    onEditTags: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.M, end = Space.Xs, top = Space.Xs, bottom = Space.Xs),
        verticalArrangement = Arrangement.spacedBy(Space.S),
    ) {
        if (!canChooseLyrics && !canLookupTags && !canSwapCover && !canEditTags) {
            Txt(SongFixWords.NOTHING_AVAILABLE, DesktopType.meta, OctoColors.TextMuted, maxLines = 2)
            return
        }
        if (canChooseLyrics || canLookupTags) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Space.S),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canChooseLyrics) RowAction(SongFixWords.ACTION_CHOOSE_LYRICS, onChooseLyrics, icon = OctoIcons.Lyrics)
                if (canLookupTags) RowAction(SongFixWords.ACTION_LOOKUP_TAGS, onLookupTags, icon = OctoIcons.Search)
            }
        }
        if (canSwapCover || canEditTags) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Space.S),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canSwapCover) RowAction(SongFixWords.ACTION_SWAP_COVER, onSwapCover, icon = OctoIcons.Album)
                if (canEditTags) RowAction(ADMIN_ACTION_EDIT_TAGS, onEditTags, icon = OctoIcons.Rename)
            }
        }
    }
}

@Composable
private fun NoticeBanner(text: String, error: Boolean) {
    val caps = capsMiddle(FormType.note)
    val ink = if (error) OctoColors.ErrorWords else OctoColors.TextSecondary
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Corner.ControlShape)
            .background(OctoColors.SurfaceRaised)
            .border(FrameSize.Hairline, if (error) OctoColors.ErrorWords.copy(alpha = 0.4f) else OctoColors.Edge, Corner.ControlShape)
            .padding(horizontal = Space.M, vertical = Space.S),
        horizontalArrangement = Arrangement.spacedBy(Space.M),
    ) {
        Glyph(
            if (error) OctoIcons.Error else OctoIcons.Info,
            Modifier.alignBy { it.measuredHeight / 2 + caps },
            size = IconSize.Table,
            tint = if (error) ink else OctoColors.Accent,
        )
        Txt(text, FormType.note, ink, Modifier.weight(1f).alignBy(FirstBaseline), maxLines = Int.MAX_VALUE)
    }
}

@Composable
private fun ColumnScope.FixStatusBody(
    icon: ImageVector,
    title: String,
    detail: String?,
    error: Boolean,
    actions: @Composable () -> Unit,
) {
    val ink = if (error) OctoColors.ErrorWords else OctoColors.TextPrimary
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.Xl),
        horizontalArrangement = Arrangement.spacedBy(Space.M),
        verticalAlignment = Alignment.Top,
    ) {
        Glyph(
            icon,
            size = IconSize.Toolbar,
            tint = if (error) OctoColors.ErrorWords else OctoColors.Accent,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
            Txt(title, DesktopType.emphasis, ink, maxLines = 3)
            if (detail != null) {
                Txt(detail, DesktopType.body, OctoColors.TextSecondary, maxLines = 6)
            }
        }
    }
    FixStickyFooter { actions() }
}

@Composable
private fun FixStickyFooter(content: @Composable () -> Unit) {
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
            content()
        }
    }
}

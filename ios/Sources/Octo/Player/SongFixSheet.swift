import OctoKit
import SwiftUI

private enum TagLookupState {
    case idle
    case loading
    case empty
    case ready(SongLookup, changes: [TagChange], selected: Set<String>)
    case applying
    case failed(String)
}

struct SongFixSheet: View {
    let request: FixRequest
    @Environment(LibraryActions.self) private var actions
    @Environment(Session.self) private var session
    @Environment(Player.self) private var player
    @Environment(Router.self) private var router
    @Environment(Connectivity.self) private var connectivity
    @Environment(ServerDownloads.self) private var serverDownloads
    @Environment(\.dismiss) private var dismiss

    @State private var state: SongFixSheetState = .closed
    @State private var observerId = UUID()
    @State private var resolvedServerId: String?
    @State private var loadTrigger = 0
    @State private var streamTrigger = 0
    @State private var lastAction: SongFixAction?
    @State private var showsLyricsChooser = false
    @State private var tagLookup: TagLookupState = .idle
    @State private var coverBusy = false
    @State private var coverNotice: (error: Bool, text: String)?

    private var songArtist: String {
        request.song.artist ?? request.song.byline
    }

    private var streamShown: StreamVersionsShown? {
        if case .shown(let shown) = state.streamVersions { return shown }
        return nil
    }

    private var streamTaskKey: String {
        let looking: Bool
        if case .looking = state.streamVersions { looking = true } else { looking = false }
        return "\(state.phase == .streamPicker)|\(looking)|\(streamTrigger)|\(resolvedServerId ?? "")"
    }

    private var lyricsTarget: LyricsSong {
        let track = request.track
        let id = track?.id ?? request.song.id
        let title = track?.title.isEmpty == false ? (track?.title ?? request.song.title) : request.song.title
        let artist = track?.artist.isEmpty == false ? (track?.artist ?? songArtist) : songArtist
        let album = track?.album.isEmpty == false ? (track?.album ?? (request.song.album ?? "")) : (request.song.album ?? "")
        let durationMs = track.map { Int($0.durationMs) } ?? (request.song.duration * 1_000)
        return LyricsSong(id, title, artist, album, durationMs)
    }

    private var hasStickyFooter: Bool {
        switch state.phase {
        case .streamPicker:
            return streamShown?.answer.playsFrom == PLAYS_FROM_STREAM
        case .chooser:
            guard let options = state.options else { return false }
            return options.canReplace || options.canRequestFix || state.canPickManually
        case .notFound, .failed, .requested:
            return true
        default:
            return false
        }
    }

    var body: some View {
        NavigationStack {
            contentWithBar
                .navigationTitle(SongFixWords.title)
                .navigationSubtitle(StreamVersionWords.songLine(title: request.song.title, artist: songArtist))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(SongFixWords.done) { closeSheet() }
                    }
                }
        }
        .task(id: loadTrigger) { await loadOptions() }
        .task(id: streamTaskKey) { await loadStreamVersions() }
        .onChange(of: player.currentItem?.entryId) { _, now in
            guard state.phase == .streamPicker else { return }
            let next = state.on(.streamVersions(.entryChanged(now)))
            guard next != state else { return }
            state = next
            if next == .closed { closeSheet() }
        }
        .onChange(of: state.phase) { _, phase in
            handlePhaseChange(phase)
        }
        .onDisappear {
            actions.detachSongFixObserver(observerId)
            if state.isPolling {
                serverDownloads.wake()
                player.readVersionChanges()
            }
            state = state.on(.close)
        }
        .sheet(isPresented: $showsLyricsChooser) {
            lyricsSheet
        }
    }

    @ViewBuilder
    private var lyricsSheet: some View {
        if request.overArt {
            LyricsChooserContent(target: lyricsTarget) { showsLyricsChooser = false }
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
                .preferredColorScheme(.dark)
                .octoOverArt()
        } else {
            LyricsChooserContent(target: lyricsTarget) { showsLyricsChooser = false }
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    @ViewBuilder
    private var contentWithBar: some View {
        if hasStickyFooter {
            listContent.safeAreaBar(edge: .bottom, spacing: 0) { stickyFooter }
        } else {
            listContent
        }
    }

    private var listContent: some View {
        let issues = songFixIssues(savesOutside: session.outsideMusic.savesOutside)
        let mismatches = WrongVersionKind.allCases
        let versions = streamShown?.rows ?? []
        return List {
            switch state.phase {
            case .closed, .loadingOptions:
                Section {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(SongFixWords.loadingOptions)
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textSecondary)
                    }
                }
            case .offline:
                Section {
                    FormNote(.info, SongFixWords.offlineMessage)
                    Button(SongFixWords.tryAgain) { retryOptions() }
                }
            case .optionsFailed(let message):
                Section {
                    FormNote(.error, message)
                    Button(SongFixWords.tryAgain) { retryOptions() }
                }
            case .streamPicker:
                streamPickerSections(versions: versions)
            case .chooser:
                chooserSections(issues: issues, mismatches: mismatches)
            case .submitting, .running:
                progressSections
            case .manualPickReady:
                Section {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(SongFixWords.searchingCopy)
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textSecondary)
                    }
                }
            case .requested:
                Section {
                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(OctoColor.accent)
                        Text(state.progressLine ?? SongFixWords.requestSent)
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textPrimary)
                    }
                }
            case .done:
                Section {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(lastAction == .putBack ? SongFixWords.puttingBack : SongFixWords.replacedToast(title: request.song.title))
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textSecondary)
                    }
                }
            case .notFound(let message):
                Section {
                    FormNote(.info, message)
                }
            case .failed(let message):
                Section {
                    FormNote(.error, message)
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollDismissesKeyboard(.interactively)
    }

    @ViewBuilder
    private func streamPickerSections(versions: [StreamVersion]) -> some View {
        let shown = streamShown
        if let shown, let playing = shown.playing {
            Section {
                FixPlayingVersionRow(
                    playing: playing,
                    note: StreamVersionWords.playingNote(playing, heardVideoId: shown.answer.heardVideoId)
                )
            } header: {
                groupTitle(StreamVersionWords.playingNow)
            }
        }
        if shown == nil, let line = StreamVersionWords.stateLine(state.streamVersions) {
            Section {
                if case .looking = state.streamVersions {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(line)
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textSecondary)
                    }
                } else {
                    FormNote(.error, line)
                }
                if case .couldNotReach = state.streamVersions {
                    Button(StreamVersionWords.tryAgain) { retryStreamVersions() }
                }
            }
        }
        if let shown, shown.picksOpen {
            Section {
                if let empty = shown.emptyText {
                    Text(empty)
                        .font(.octoBodySmall)
                        .foregroundStyle(OctoColor.textSecondary)
                }
                ForEach(versions, id: \.videoId) { version in
                    let checking = shown.checking == version.videoId
                    FixVersionChoiceRow(
                        version: version,
                        checking: checking,
                        refused: shown.refused == version.videoId ? shown.refusal : nil
                    ) {
                        pickStreamVersion(version.videoId)
                    }
                    .disabled(shown.checking != nil)
                    .opacity(shown.checking != nil && !checking ? 0.5 : 1)
                }
            } header: {
                groupTitle(StreamVersionWords.otherVersions)
            } footer: {
                if let notice = shown.notice { FormNote(.info, notice) }
            }
        } else if let shown, let notice = shown.notice {
            Section { FormNote(.info, notice) }
        }
        Section {
            Button {
                showsLyricsChooser = true
            } label: {
                Label(SongFixWords.wrongLyricsLink, systemImage: "quote.bubble")
                    .font(.octoBodySmall.weight(.medium))
                    .foregroundStyle(OctoColor.accent)
            }
        }
    }

    @ViewBuilder
    private func chooserSections(issues: [FixIssue], mismatches: [WrongVersionKind]) -> some View {
        if let options = state.options {
            if state.canPutBack, let putBack = options.putBack {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Image(systemName: OctoIcon.restore.symbol)
                                .font(.body.weight(.semibold))
                                .foregroundStyle(OctoColor.accent)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(SongFixWords.putBackTitle)
                                    .font(.octoBody.weight(.semibold))
                                    .foregroundStyle(OctoColor.textPrimary)
                                Text(SongFixWords.putBackSummary(putBack))
                                    .font(.octoCaption)
                                    .foregroundStyle(OctoColor.textSecondary)
                                if let swappedAt = nonEmpty(putBack.swappedAt) {
                                    Text(swappedAt)
                                        .font(.octoCaption)
                                        .foregroundStyle(OctoColor.textMuted)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        AccentButton(SongFixWords.putBackAction, icon: .restore, size: .medium, dense: true, tonal: true, fillWidth: true) {
                            submitPutBack()
                        }
                    }
                    .padding(.vertical, 4)
                }
            }

            if !session.outsideMusic.savesOutside {
                Section {
                    FormNote(.info, refusalNote(session.outsideMusic, .none))
                }
            }

            if !options.canReplace, let reason = nonEmpty(options.roleReason) {
                Section {
                    FormNote(.info, reason)
                }
            }

            Section {
                ForEach(issues, id: \.self) { issue in
                    let selected = state.selectedIssue == issue
                    let allowed = issue.isAudioIssue
                        ? (options.canReplace || options.canRequestFix)
                        : (options.metadataPaths.hasAny || options.canEditMetadata)
                    SongFixIssueRow(issue: issue, selected: selected, enabled: allowed) {
                        state = state.on(.selectIssue(issue))
                    }
                    if issue == .wrongVersion && selected {
                        WrongVersionChipRow(mismatches: mismatches, selected: state.selectedMismatch) { kind in
                            state = state.on(.selectMismatch(kind))
                        }
                    }
                }
            } header: {
                groupTitle(SongFixWords.chooserPrompt)
            }

            if options.canRequestFix && !options.canReplace,
               state.selectedIssue?.isAudioIssue == true,
               !state.needsMismatchChoice {
                Section {
                    TextField(
                        SongFixWords.notePlaceholder,
                        text: Binding(
                            get: { state.requestNote },
                            set: { state = state.on(.setRequestNote($0)) }
                        ),
                        axis: .vertical
                    )
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textPrimary)
                    .lineLimit(2...4)
                }
            }

            if state.showsMetadataActions {
                metadataSection(options: options)
            }
        }
    }

    @ViewBuilder
    private func metadataSection(options: SongFixOptions) -> some View {
        let paths = options.metadataPaths
        Section {
            if paths.canChooseLyrics || options.canEditMetadata {
                Button {
                    showsLyricsChooser = true
                } label: {
                    Label(SongFixWords.chooseSyncedLyrics, systemImage: "quote.bubble")
                        .foregroundStyle(OctoColor.textPrimary)
                }
            }
            if paths.canLookupTags {
                tagLookupRow
            }
            if paths.canSwapCover {
                coverArtRow
            }
        } header: {
            groupTitle(SongFixWords.metadataTitle)
        }
    }

    @ViewBuilder
    private var tagLookupRow: some View {
        switch tagLookup {
        case .idle:
            Button {
                runTagLookup()
            } label: {
                Label(SongFixWords.lookUpTags, systemImage: "tag")
                    .foregroundStyle(OctoColor.textPrimary)
            }
        case .loading, .applying:
            HStack(spacing: 10) {
                ProgressView()
                Text(SongFixWords.lookUpTags)
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textSecondary)
            }
        case .empty:
            FormNote(.info, "No tag changes found for this song.")
        case .failed(let message):
            VStack(alignment: .leading, spacing: 8) {
                FormNote(.error, message)
                Button(SongFixWords.tryAgain) { runTagLookup() }
                    .font(.octoLabel)
            }
        case .ready(let lookup, let changes, let selected):
            VStack(alignment: .leading, spacing: 10) {
                Text(lookup.origin)
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textSecondary)
                ForEach(changes, id: \.tag) { change in
                    let on = selected.contains(change.tag)
                    Button {
                        toggleTagChange(change.tag)
                    } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Image(systemName: on ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(on ? OctoColor.accent : OctoColor.textMuted)
                            Text(change.words)
                                .font(.octoBodySmall)
                                .foregroundStyle(OctoColor.textPrimary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                let chosen = changes.filter { selected.contains($0.tag) }
                if !chosen.isEmpty {
                    AccentButton(
                        chosen.count == 1 ? "Write 1 change" : "Write \(chosen.count) changes",
                        size: .medium,
                        dense: true,
                        tonal: true,
                        fillWidth: true
                    ) {
                        applyTagChanges(chosen)
                    }
                }
            }
            .padding(.vertical, 4)
        }
    }

    @ViewBuilder
    private var coverArtRow: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                runCoverFix()
            } label: {
                HStack(spacing: 10) {
                    Label(SongFixWords.fixCoverArt, systemImage: "photo")
                        .foregroundStyle(OctoColor.textPrimary)
                    Spacer(minLength: 0)
                    if coverBusy { ProgressView().controlSize(.small) }
                }
            }
            .disabled(coverBusy)
            if let notice = coverNotice {
                FormNote(notice.error ? .error : .info, notice.text)
            }
        }
    }

    @ViewBuilder
    private var progressSections: some View {
        Section {
            HStack(spacing: 12) {
                ProgressView()
                VStack(alignment: .leading, spacing: 3) {
                    if let issue = state.selectedIssue {
                        Text(SongFixWords.issueTitle(issue))
                            .font(.octoBody.weight(.semibold))
                            .foregroundStyle(OctoColor.textPrimary)
                    }
                    Text(state.progressLine ?? SongFixWords.searchingCopy)
                        .font(.octoBodySmall)
                        .foregroundStyle(OctoColor.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.vertical, 4)
            if let notice = state.pollNotice {
                FormNote(.info, notice)
            }
        }
    }

    @ViewBuilder
    private var stickyFooter: some View {
        VStack(alignment: .leading, spacing: 10) {
            switch state.phase {
            case .streamPicker:
                if let shown = streamShown {
                    streamFooter(shown)
                }
            case .chooser:
                if let options = state.options {
                    if options.canReplace || options.canRequestFix {
                        let label = options.canReplace ? SongFixWords.findAndReplace : SongFixWords.requestFix
                        AccentButton(label, size: .medium, bright: true, enabled: state.canSubmitPrimary, fillWidth: true) {
                            submitPrimary()
                        }
                    }
                    if state.canPickManually {
                        GlazeButton(SongFixWords.pickYourself, size: .medium, dense: true, fillWidth: true) {
                            submitManualPick()
                        }
                    }
                }
            case .notFound, .failed:
                if state.canPickManually {
                    AccentButton(SongFixWords.pickYourself, size: .medium, bright: true, fillWidth: true) {
                        submitManualPick()
                    }
                }
                GlazeButton(SongFixWords.back, size: .medium, dense: true, fillWidth: true) {
                    if state.options != nil {
                        state = state.on(.backToChooser)
                    } else {
                        loadTrigger += 1
                    }
                }
            case .requested:
                AccentButton(SongFixWords.done, size: .medium, bright: true, fillWidth: true) {
                    closeSheet()
                }
            default:
                EmptyView()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
    }

    @ViewBuilder
    private func streamFooter(_ shown: StreamVersionsShown) -> some View {
        Text(StreamVersionWords.note)
            .font(.octoCaption)
            .foregroundStyle(OctoColor.textSecondary)
        if shown.canUndo {
            HStack(spacing: 8) {
                Button(StreamVersionWords.goBack) { pickStreamVersion(nil) }
                    .font(.octoLabel)
                    .disabled(shown.checking != nil)
                if shown.checking == STREAM_VERSION_AUTO { ProgressView() }
            }
        }
        if shown.refused == STREAM_VERSION_AUTO, let words = shown.refusal {
            FormNote(.error, words)
        }
    }

    private func groupTitle(_ text: String) -> some View {
        Text(text)
            .font(.octoFormGroup)
            .foregroundStyle(OctoColor.textPrimary)
            .textCase(nil)
            .accessibilityAddTraits(.isHeader)
    }

    private func closeSheet() {
        if actions.songFix?.id == request.id {
            actions.songFix = nil
        }
        dismiss()
    }

    private func resolveTarget() async -> SongFixTarget? {
        let song = request.song
        let find = request.track?.isFound == true || song.isExternal || isFind(song.id)
        let id: String?
        if find {
            id = findServerId(request.track?.id ?? song.id)
        } else if let track = request.track, let found = await actions.state.serverId(track) {
            id = found
        } else if let item = player.currentItem, item.entryId == request.entryId, let parsed = parseStreamUri(item.uri) {
            id = parsed.serverId
        } else if let direct = serverId(of: song.id, sourceId: session.inUse?.sourceId) {
            id = direct
        } else if !song.id.contains(":") {
            id = song.id
        } else {
            id = nil
        }
        guard let id, !id.isEmpty else { return nil }
        resolvedServerId = id
        return SongFixTarget(
            songId: id,
            title: song.title,
            artist: songArtist,
            entryId: request.entryId,
            isFind: find
        )
    }

    private func loadOptions() async {
        guard let target = await resolveTarget() else {
            state = SongFixSheetState(phase: .optionsFailed(message: SongFixWords.serverUnreachable))
            return
        }
        let online = connectivity.online && session.client != nil
        let hasSongFix = session.extensions.contains("\(songFixExtension):1")
        if !hasSongFix && target.isFind {
            state = SongFixSheetState.closed.on(.openLegacyStreamVersions(target, online: online))
            return
        }
        if let active = actions.reattachActiveSongFix(
            songId: target.songId,
            observerId: observerId,
            onEvent: { handleTrackerEvent($0) }
        ) {
            lastAction = active.action
            let phase: SongFixPhase = if active.isCompleting {
                .done
            } else if active.isSubmitting {
                .submitting(action: active.action)
            } else {
                .running
            }
            state = SongFixSheetState(
                phase: phase,
                target: target,
                options: active.options,
                selectedIssue: active.selectedIssue ?? active.snapshot?.issue,
                selectedMismatch: active.selectedMismatch ?? active.snapshot?.mismatch,
                snapshot: active.snapshot,
                pollNotice: active.pollNotice,
                pollAttempts: active.pollAttempts,
                elapsedPollSeconds: active.elapsedPollSeconds
            )
            return
        }
        state = SongFixSheetState.closed.on(.open(target, online: online))
        guard online, let client = session.client else { return }
        do {
            let options = try await client.songFixOptions(id: target.songId)
            guard !Task.isCancelled else { return }
            let loaded = state.on(.optionsLoaded(options))
            state = loaded
            if loaded.phase == .running, let activeSnap = loaded.snapshot {
                lastAction = .replace
                actions.attachOrTrackActiveSongFix(
                    songId: target.songId,
                    title: target.title,
                    action: .replace,
                    snapshot: activeSnap,
                    options: options,
                    observerId: observerId,
                    onEvent: { handleTrackerEvent($0) }
                )
            }
        } catch {
            guard !Task.isCancelled else { return }
            state = state.on(.optionsFailed(message: Self.refusal(error) ?? SongFixWords.serverUnreachable))
        }
    }

    private func retryOptions() {
        let online = connectivity.online && session.client != nil
        state = state.on(.retryOptions(online: online))
        if online { loadTrigger += 1 }
    }

    private func loadStreamVersions() async {
        guard state.phase == .streamPicker, case .looking = state.streamVersions else { return }
        guard let serverId = resolvedServerId, let client = session.client else {
            state = state.on(.streamVersions(.listFailed(message: nil)))
            return
        }
        let event: StreamVersionsEvent
        do {
            event = .listed(try await client.streamVersions(serverId))
        } catch {
            guard !Task.isCancelled else { return }
            event = .listFailed(message: Self.refusal(error))
        }
        state = state.on(.streamVersions(event))
    }

    private func retryStreamVersions() {
        let next = state.on(.streamVersions(.retry))
        guard next != state else { return }
        state = next
        streamTrigger += 1
    }

    private func pickStreamVersion(_ video: String?) {
        guard let serverId = resolvedServerId, let client = session.client else { return }
        let item = player.currentItem
        let playingSong = item.flatMap { parseStreamUri($0.uri)?.serverId }
        let event: StreamVersionsEvent = if let video {
            .pick(videoId: video, playingEntryId: item?.entryId, playingSongId: playingSong)
        } else {
            .undo(playingEntryId: item?.entryId, playingSongId: playingSong)
        }
        let asked = state.on(.streamVersions(event))
        guard asked != state else { return }
        state = asked
        let entryId = request.entryId
        let chosen = video ?? STREAM_VERSION_AUTO
        Task {
            let answer: StreamVersions
            do {
                answer = try await client.setStreamVersion(serverId, video: chosen)
            } catch {
                state = state.on(.streamVersions(.pickFailed(message: Self.refusal(error) ?? StreamVersionWords.pickUnreachable)))
                return
            }
            state = state.on(.streamVersions(.picked(answer)))
            await player.streamVersionTaken(entryId: entryId, answer: answer)
        }
    }

    private func submitPutBack() {
        guard let serverId = resolvedServerId else { return }
        let next = state.on(.submitPutBack)
        guard next != state else { return }
        lastAction = .putBack
        state = next
        actions.submitSongFix(
            songId: serverId,
            title: request.song.title,
            action: .putBack,
            options: state.options,
            observerId: observerId,
            onEvent: { handleTrackerEvent($0) }
        )
    }

    private func submitPrimary() {
        guard let serverId = resolvedServerId,
              let action = state.primaryAction else { return }
        let issue = state.selectedIssue
        let mismatch = state.selectedMismatch
        let note = action == .requestFix ? nonEmpty(state.requestNote) : nil
        let next = state.on(.submitPrimary)
        guard next != state else { return }
        lastAction = action
        state = next
        actions.submitSongFix(
            songId: serverId,
            title: request.song.title,
            action: action,
            issue: issue,
            mismatch: mismatch,
            manualPick: false,
            note: note,
            options: state.options,
            observerId: observerId,
            onEvent: { handleTrackerEvent($0) }
        )
    }

    private func submitManualPick() {
        guard let serverId = resolvedServerId else { return }
        let issue = state.selectedIssue
        let mismatch = state.selectedMismatch
        let next = state.on(.submitManualPick)
        guard next != state else { return }
        lastAction = .replace
        state = next
        actions.submitSongFix(
            songId: serverId,
            title: request.song.title,
            action: .replace,
            issue: issue,
            mismatch: mismatch,
            manualPick: true,
            options: state.options,
            observerId: observerId,
            onEvent: { handleTrackerEvent($0) }
        )
    }

    private func handleTrackerEvent(_ event: SongFixTrackerEvent) {
        switch event {
        case .snapshot(let snap):
            switch state.phase {
            case .submitting:
                state = state.on(.fixAccepted(snap))
            case .running:
                state = state.on(.pollUpdated(snap))
            default:
                break
            }
        case .pollNotice(let notice):
            if state.phase == .running {
                state = state.on(.pollFailed(message: notice))
            }
        case .failed(let message):
            state = state.on(.fixFailed(message: message))
        case .timedOut:
            if state.phase == .running {
                state = state.on(.pollTick(elapsedSeconds: SongFixSheetState.maxPollDurationSeconds))
            }
        case .completed(let snap, let action):
            lastAction = action
            switch state.phase {
            case .submitting:
                state = state.on(.fixAccepted(snap))
            case .running:
                state = state.on(.pollUpdated(snap))
            default:
                break
            }
            state = state.on(.consumeReload)
            closeSheet()
        }
    }

    private func handlePhaseChange(_ phase: SongFixPhase) {
        switch phase {
        case .manualPickReady(let searchId):
            let songId = resolvedServerId ?? findServerId(request.song.id)
            let title = request.song.title
            actions.handOffManualPick(songId: songId, title: title, searchId: searchId)
        default:
            break
        }
    }

    private func runTagLookup() {
        guard let serverId = resolvedServerId else { return }
        tagLookup = .loading
        Task {
            do {
                let lookup = try await actions.state.files.lookUp(serverId)
                if lookup.found {
                    let paired = lookup.changes()
                    if paired.isEmpty {
                        tagLookup = .empty
                    } else {
                        let initial = Set(paired.filter(\.1).map(\.0.tag))
                        tagLookup = .ready(lookup, changes: paired.map(\.0), selected: initial)
                    }
                } else {
                    tagLookup = .failed(nonEmpty(lookup.detail) ?? "No tag match found for this song.")
                }
            } catch {
                tagLookup = .failed(Self.refusal(error) ?? userMessage(error))
            }
        }
    }

    private func toggleTagChange(_ tag: String) {
        guard case .ready(let lookup, let changes, var selected) = tagLookup else { return }
        if selected.contains(tag) {
            selected.remove(tag)
        } else {
            selected.insert(tag)
        }
        tagLookup = .ready(lookup, changes: changes, selected: selected)
    }

    private func applyTagChanges(_ chosen: [TagChange]) {
        guard let serverId = resolvedServerId,
              let step = retagStep(serverId, title: request.song.title, changes: chosen) else { return }
        let server = actions.state.files.server()
        tagLookup = .applying
        Task {
            let outcome = await actions.state.files.run([step], on: server)
            actions.state.files.say(outcome.summary(), outcome, on: server)
            tagLookup = .idle
        }
    }

    private func runCoverFix() {
        guard let serverId = resolvedServerId, !coverBusy else { return }
        let server = actions.state.files.server()
        let sourceId = session.inUse?.sourceId
        let albumId = request.track?.serverAlbumId ?? request.song.albumId
        let aliasIds = [
            serverId,
            "mf-\(serverId)",
            request.song.coverArt,
            coverId(of: request.track?.artwork),
            albumId,
            albumId.map { $0.hasPrefix("al-") ? $0 : "al-\($0)" },
        ].compactMap { $0 }
        coverBusy = true
        coverNotice = nil
        Task {
            let outcome = await actions.state.files.run([.addCover(id: serverId, title: request.song.title)], on: server)
            coverBusy = false
            if !outcome.done.isEmpty {
                if let sourceId {
                    await Covers.shared.drop(coverIds: aliasIds, sourceId: sourceId)
                    await ArtworkCache.shared.drop(coverIds: Set(aliasIds), sourceId: sourceId)
                }
                actions.state.files.say(outcome.summary(), outcome, on: server) { _ in
                    if let sourceId {
                        await Covers.shared.drop(coverIds: aliasIds, sourceId: sourceId)
                        await ArtworkCache.shared.drop(coverIds: Set(aliasIds), sourceId: sourceId)
                    }
                }
                coverNotice = (false, outcome.summary())
            } else {
                coverNotice = (true, outcome.summary())
            }
        }
    }

    private func nonEmpty(_ text: String?) -> String? {
        guard let text else { return nil }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    private static func refusal(_ error: Error) -> String? {
        if let message = serverWords(error), !message.isEmpty { return message }
        switch error as? OctoError {
        case .server(_, let message)?: return message.isEmpty ? nil : message
        case .notFound(let message)?: return message.isEmpty ? nil : message
        default: return nil
        }
    }
}

private struct SongFixIssueRow: View {
    let issue: FixIssue
    let selected: Bool
    let enabled: Bool
    let pick: () -> Void

    var body: some View {
        Button(action: pick) {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(SongFixWords.issueTitle(issue))
                        .font(.octoBody)
                        .foregroundStyle(OctoColor.textPrimary)
                    Text(SongFixWords.issueDetail(issue))
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "checkmark")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(OctoColor.accent)
                    .opacity(selected ? 1 : 0)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : OctoInkColor.disabled)
        .octoOnSelectedFill(selected)
        .listRowBackground(selected ? Rectangle().fill(OctoColor.accentSelected) : nil)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct WrongVersionChipRow: View {
    let mismatches: [WrongVersionKind]
    let selected: WrongVersionKind?
    let pick: (WrongVersionKind) -> Void

    var body: some View {
        FlowRow(spacing: 8) {
            ForEach(mismatches, id: \.self) { kind in
                let active = selected == kind
                Button {
                    pick(kind)
                } label: {
                    HStack(spacing: 6) {
                        if active {
                            Image(systemName: "checkmark")
                                .font(.caption.weight(.bold))
                        }
                        Text(SongFixWords.wrongVersionLabel(kind))
                            .font(.octoCaption.weight(.semibold))
                    }
                    .foregroundStyle(active ? OctoColor.onAccentFill : OctoColor.textPrimary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(
                        Capsule().fill(active ? AnyShapeStyle(OctoColor.accentFill) : AnyShapeStyle(OctoColor.backgroundTertiary))
                    )
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(.vertical, 4)
    }
}

private struct FixPlayingVersionRow: View {
    let playing: StreamVersionPlaying
    let note: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(playing.title ?? playing.videoId)
                    .font(.octoBody)
                    .foregroundStyle(OctoColor.textPrimary)
                    .lineLimit(2)
                Text(StreamVersionWords.rowDetail(channel: playing.channel, seconds: playing.duration, kind: playing.kind))
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textSecondary)
                Text(note)
                    .font(.octoCaption)
                    .fontWeight(.semibold)
                    .foregroundStyle(OctoColor.accent)
            }
            Spacer(minLength: 0)
            Image(systemName: "checkmark")
                .font(.body.weight(.semibold))
                .foregroundStyle(OctoColor.accent)
        }
        .octoOnSelectedFill()
        .listRowBackground(Rectangle().fill(OctoColor.accentSelected))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isSelected)
    }
}

private struct FixVersionChoiceRow: View {
    let version: StreamVersion
    let checking: Bool
    let refused: String?
    let pick: () -> Void

    var body: some View {
        Button(action: pick) {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(version.title)
                        .font(.octoBody)
                        .foregroundStyle(OctoColor.textPrimary)
                        .lineLimit(2)
                    Text(checking ? StreamVersionWords.checking
                                  : StreamVersionWords.rowDetail(channel: version.channel, seconds: version.duration, kind: version.kind))
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textSecondary)
                    if let refused {
                        Text(refused)
                            .font(.octoCaption)
                            .foregroundStyle(OctoColor.errorWords)
                    }
                }
                Spacer(minLength: 0)
                Image(systemName: "checkmark")
                    .font(.body.weight(.semibold))
                    .hidden()
                    .overlay {
                        if checking { ProgressView().controlSize(.small) }
                    }
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

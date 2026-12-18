import OctoKit
import SwiftUI
import UniformTypeIdentifiers

/// Bring your music: lists over from another service, a file or pasted text; Spotify kept in
/// step; the lists Octo holds, which play from the web; and keeping copies of what is not on
/// this server. The server does the work; this page asks it while it shows.
struct ImportScreen: View {
    @Environment(Session.self) private var session
    @Environment(Accounts.self) private var accounts
    @Environment(Player.self) private var player
    @Environment(Router.self) private var router
    @State private var language = LanguageState.shared
    @State private var model: ImportModel?
    @State private var picking = false
    @State private var pasting = false
    @SceneStorage("import.link") private var link = ""
    @SceneStorage("import.waiting") private var waitingFor = ""
    @State private var removing: String?

    var body: some View {
        let _ = language.locale
        ScrollViewReader { scroller in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    PageHeader(shownList?.name ?? ImportText.bringYourMusic, count: shownList.map { $0.countsLine(web: webPlays($0)) })
                    if let model {
                        LazyVStack(alignment: .leading, spacing: 0) {
                            content(model, scroller)
                        }
                        .readableColumn()
                    }
                }
                .padding(.top, pageTopGap)
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .barClearance()
        .toolbar {
            if let model, shownList != nil {
                ToolbarItem(placement: .confirmationAction) {
                    Button(OctoStrings.t("action.done")) { model.close() }
                }
            }
        }
        .onAppear {
            let model = model ?? makeModel()
            self.model = model
            if !waitingFor.isEmpty { model.restoreWaiting(waitingFor) }
            model.watch()
            accounts.imports.showing = true
            Task { _ = await accounts.family.model.plan() }
        }
        .onDisappear {
            model?.stop()
            accounts.imports.showing = false
        }
        .onChange(of: session.activeId) {
            model?.forget()
            model?.watch()
        }
        .onChange(of: model?.waitingServiceId) { _, id in waitingFor = id ?? "" }
        .task(id: "\(model?.overview != nil)|\(accounts.imports.waiting != nil)") { takeShared() }
        .opensWhenAsked("paste_list") { pasting = true }
        .opensWhenAsked("remove_list") { removing = model?.overview?.lists.first?.id }
        .opensWhenAsked("import_headsup") {
            Task {
                guard let model else { return }
                await model.refresh()
                if let first = model.services?.services.first { model.choose(first) }
            }
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: ImportFiles.pickTypes) { result in
            guard case .success(let url) = result, let model else { return }
            ImportFiles.send(.file(ImportFiles.read(url), name: url.lastPathComponent, type: ImportFiles.type(of: url)), to: model)
        }
        .sheet(isPresented: $pasting) {
            PasteSheet(close: { pasting = false }) { text, name in
                model?.sendText(text, name: name)
            }
            .padding(.top, 24)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: headsUpShown) {
            if let model, let guide = model.guide {
                HeadsUpSheet(guide: guide, open: { model.confirmOpen() }, notNow: { model.dismissHeadsUp() })
            }
        }
    }

    /// The heads-up sheet shows while the step is a heads-up; closing it any way is Not now.
    private var headsUpShown: Binding<Bool> {
        Binding(get: { model?.step.headsUpService != nil }, set: { shown in if !shown { model?.dismissHeadsUp() } })
    }

    private func makeModel() -> ImportModel {
        let session = session
        let accounts = accounts
        return ImportModel(client: { session.client }, openUrl: { ImportBrowser.open($0) },
                           catcher: { host, path in await LoopbackListener.open(host: host, path: path) },
                           outside: { session.outsideMusic },
                           family: {
                               guard session.family, let me = accounts.family.model.me, me.managed else { return nil }
                               return ImportFamily(cleanOnly: me.abilities.cleanOnly, owner: me.ownerName,
                                                   addToLibrary: me.abilities.addToLibrary, member: me.role != .owner)
                           })
    }

    /// A list shared in goes to the server once it has answered with an overview.
    private func takeShared() {
        guard let model, model.overview != nil, let share = accounts.imports.take() else { return }
        ImportFiles.send(share, to: model)
    }

    /// The list opened, while one is.
    private var shownList: ImportListSummary? {
        guard let model, let openId = model.openId else { return nil }
        return model.overview?.lists.first { $0.id == openId }
    }

    private func webPlays(_ list: ImportListSummary) -> Bool {
        list.playsFromWeb(session.outsideMusic, cleanOnly: model?.cleanOnly == true)
    }

    @ViewBuilder
    private func content(_ model: ImportModel, _ scroller: ScrollViewProxy) -> some View {
        if model.overview != nil, let list = shownList {
            openedList(model, list)
        } else if let overview = model.overview {
            if let problem = overview.libraryProblemLine() { line(problem, color: OctoColor.signalOrange) }
            if model.cleanOnly && model.streams && session.outsideMusic.showsOutside {
                line(OctoStrings.t("imports.note.kid"), color: OctoColor.textSecondary)
            }
            cards(model, scroller)
            if let services = model.services {
                BringYourMusicView(model: model, services: services, pick: { picking = true }, paste: { pasting = true },
                                   play: { list in play(list, from: nil) }, open: { list in openList(list) })
                if let said = model.said { line(said.text(), color: OctoColor.textSecondary) }
                SectionTitle("Spotify").padding(.top, 12)
                spotifyCard(model, overview.spotify, reading: overview.reading)
                publicLink(model)
            } else {
                spotifyCard(model, overview.spotify, reading: overview.reading)
                publicLink(model)
                if let said = model.said { line(said.text(), color: OctoColor.textSecondary) }
            }
            yourLists(model, overview).id("lists")
            trickle(model, overview.trickle)
        } else {
            line(model.problem?.text() ?? OctoStrings.t("imports.asking"))
        }
    }

    private func line(_ text: String) -> some View { line(text, color: OctoColor.textMuted) }

    private func line<S: ShapeStyle>(_ text: String, color: S) -> some View {
        Text(text)
            .font(.octoBodySmall)
            .foregroundStyle(color)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.vertical, 6)
    }

    // MARK: Cards

    @ViewBuilder
    private func cards(_ model: ImportModel, _ scroller: ScrollViewProxy) -> some View {
        if let web = model.webCard {
            ImportCard(title: web.title, lines: [web.line]) {
                AccentButton(web.button, size: .medium, enabled: !model.working, fillWidth: true, lines: 2) { model.playAllFromWeb() }
            }
            .padding(.top, 8)
        }
        if let keep = model.keepCard {
            ImportCard(title: keep.title, lines: (keep.status.map { [$0] } ?? []) + keep.lines) {
                if let fraction = keep.fraction { Meter(fraction: fraction) }
                if keep.stage == .progress || keep.stage == .asked {
                    ForEach(Array(keep.buttons.enumerated()), id: \.offset) { _, button in
                        GlazeButton(button.label, size: .medium, enabled: !model.working, fillWidth: true, lines: 2) {
                            keepTapped(button.action, model, scroller)
                        }
                    }
                } else {
                    ForEach(Array(keep.buttons.enumerated()), id: \.offset) { index, button in
                        if index == 0 {
                            AccentButton(button.label, size: .medium, enabled: !model.working, fillWidth: true, lines: 2) {
                                keepTapped(button.action, model, scroller)
                            }
                        } else {
                            GlazeButton(button.label, size: .medium, enabled: !model.working, fillWidth: true, lines: 2) {
                                keepTapped(button.action, model, scroller)
                            }
                        }
                    }
                }
            }
            .padding(.top, 8)
        }
    }

    private func keepTapped(_ action: KeepAction, _ model: ImportModel, _ scroller: ScrollViewProxy) {
        switch action {
        case .keepAll, .ask: model.keepAll()
        case .stop: model.stopKeeping()
        case .pause: model.pause()
        case .resume: model.resume()
        case .pickLists: withAnimation { scroller.scrollTo("lists", anchor: .top) }
        }
    }

    // MARK: Spotify

    private func spotifyCard(_ model: ImportModel, _ spotify: SpotifyStatus, reading: ImportReading) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(spotify.title()).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            Text(spotify.line()).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
            FlowRow(spacing: 8) {
                if model.signingIn {
                    GlazeButton(OctoStrings.t("action.cancel"), size: .medium, lines: 2) { model.cancelSignIn() }
                } else {
                    GlazeButton(spotify.connected ? OctoStrings.t("imports.spotify.connect_again") : OctoStrings.t("imports.spotify.connect"),
                                size: .medium, enabled: spotify.configured && spotify.redirectProblem == nil, lines: 2) { model.connect() }
                    if spotify.connected {
                        GlazeButton(OctoStrings.t("imports.spotify.read_again"), size: .medium, enabled: !reading.busy && !model.working,
                                    loading: reading.busy, lines: 2) {
                            model.readAgain()
                        }
                        GlazeButton(OctoStrings.t("imports.spotify.disconnect"), size: .medium, enabled: !model.working, lines: 2) {
                            model.disconnect()
                        }
                    }
                }
            }
            if let step = reading.stepLine() {
                Text(step + "…").font(.octoCaption).foregroundStyle(OctoColor.textSecondary)
            } else if let error = reading.errorLine() {
                Text(error).font(.octoCaption).foregroundStyle(OctoColor.textSecondary)
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private func publicLink(_ model: ImportModel) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(OctoStrings.t("imports.link.title")).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            Text(OctoStrings.t("imports.link.line"))
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textMuted)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 8) {
                GlassInput("https://open.spotify.com/playlist/…", text: $link, submitLabel: .done) { addLink(model) }
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                GlazeButton(OctoStrings.t("action.add"), size: .medium, enabled: !link.trimmingCharacters(in: .whitespaces).isEmpty && !model.working) {
                    addLink(model)
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private func addLink(_ model: ImportModel) {
        let text = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        link = ""
        model.addLink(text)
    }

    // MARK: Lists

    @ViewBuilder
    private func yourLists(_ model: ImportModel, _ overview: ImportOverview) -> some View {
        SectionTitle(OctoStrings.t("imports.lists.title")).padding(.top, 8)
        if overview.lists.isEmpty {
            if overview.spotify.connected {
                line(OctoStrings.t("imports.lists.none_connected"))
            } else if model.services != nil {
                line(OctoStrings.t("imports.lists.none_services"))
            } else {
                line(OctoStrings.t("imports.lists.none"))
            }
        }
        ForEach(overview.lists) { list in listRow(model, list) }
    }

    /// One list, compact: its name and one muted line of where it came from and how much is on
    /// this server, the meter, and More with its switches, Read again and Remove. A tap opens it.
    private func listRow(_ model: ImportModel, _ list: ImportListSummary) -> some View {
        let mode = session.outsideMusic
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Button { model.open(list.id) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(list.name).font(.octoBody).foregroundStyle(OctoColor.textPrimary).lineLimit(2)
                        Text([list.originLine(), list.countsLine(web: webPlays(list))].filter { !$0.isEmpty }
                            .joined(separator: OctoStrings.t("imports.count.separator")))
                            .font(.octoCaption)
                            .foregroundStyle(OctoColor.textMuted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
                GlassMoreMenu(label: OctoStrings.t("action.more")) {
                    if playablePlaylistId(list) != nil {
                        Button(OctoStrings.t("action.play"), systemImage: OctoIcon.play.symbol) { play(list, from: nil) }
                        Button(OctoStrings.t("imports.open_list"), systemImage: OctoIcon.playlists.symbol) { openList(list) }
                    }
                    Toggle(isOn: Binding(get: { list.keepPlaylist }, set: { model.keepPlaylist(list.id, on: $0) })) {
                        Text(ImportText.keepAsPlaylist)
                    }
                    .disabled(model.working)
                    if model.streams && mode.showsOutside && !model.cleanOnly {
                        Toggle(isOn: Binding(get: { list.streamWithoutDownloading }, set: { model.playFromWeb(list.id, on: $0) })) {
                            Text(OctoStrings.t("imports.switch.stream"))
                        }
                        .disabled(model.working)
                    }
                    if importGetMissingShown(mode) {
                        Toggle(isOn: Binding(get: { list.getMissing }, set: { model.keepCopies(list.id, on: $0) })) {
                            Text(OctoStrings.t("imports.switch.keep"))
                        }
                        .disabled(model.working)
                    } else if let note = keepingNote(mode) {
                        Button {} label: { Label(note, systemImage: OctoIcon.info.symbol) }
                            .disabled(true)
                    }
                    if list.canRefresh {
                        Button(OctoStrings.t("imports.lists.read_again"), systemImage: OctoIcon.sync.symbol) { model.readList(list.id) }
                            .disabled(model.working)
                    }
                    Button(OctoStrings.t("action.remove"), systemImage: OctoIcon.delete.symbol, role: .destructive) { removing = list.id }
                        .disabled(model.working)
                }
                .padding(.trailing, -7)
            }
            Meter(fraction: list.fraction)
            if let partial = list.partialLine() { Text(partial).font(.octoCaption).foregroundStyle(OctoColor.textMuted) }
            if let note = list.playlistNoteLine() { Text(note).font(.octoCaption).foregroundStyle(OctoColor.textMuted) }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
        .confirmationDialog(ImportText.removeList,
                            isPresented: Binding(get: { removing == list.id }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible) {
            Button(OctoStrings.t("action.remove"), role: .destructive) { model.remove(list.id) }
        } message: {
            Text(list.removeLine())
        }
    }

    @ViewBuilder
    private func openedList(_ model: ImportModel, _ list: ImportListSummary) -> some View {
        let web = webPlays(list)
        let mode = session.outsideMusic
        Button { model.close() } label: {
            HStack(spacing: 4) {
                IconView(.back, size: 14, color: OctoColor.textSecondary)
                Text(ImportText.bringYourMusic)
                    .font(.octoLabel)
                    .foregroundStyle(OctoColor.textSecondary)
            }
            .padding(.horizontal, 20)
            .frame(minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressScale())
        if !list.originLine().isEmpty {
            line(list.originLine())
        }
        if playablePlaylistId(list) != nil {
            FlowRow(spacing: 8) {
                AccentButton(OctoStrings.t("action.play"), icon: .play, size: .medium, lines: 2) { play(list, from: nil) }
                GlazeButton(OctoStrings.t("imports.open_list"), size: .medium, lines: 2) { openList(list) }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 6)
        }
        if !importGetMissingShown(mode), let note = keepingNote(mode) {
            line(note)
        } else if list.missing > 0 && !list.getMissing && model.familyFacts?.addToLibrary != .saveOnly {
            line(OctoStrings.pGrouped("imports.list.not_here", count: list.missing))
            GlazeButton(OctoStrings.t("imports.list.keep_this"), size: .medium, enabled: !model.working, lines: 2) {
                model.keepCopies(list.id, on: true)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 6)
        }
        if let detail = model.detail, detail.list.id == list.id {
            ForEach(Array(detail.tracks.enumerated()), id: \.offset) { _, track in
                TrackLine(track: track, streaming: web) {
                    trackActions(model, list, track, web: web)
                }
            }
        } else {
            line(OctoStrings.t("imports.list.reading"))
        }
    }

    @ViewBuilder
    private func trackActions(_ model: ImportModel, _ list: ImportListSummary, _ track: ImportTrack, web: Bool) -> some View {
        let add = model.familyFacts?.addToLibrary ?? .direct
        let rowSongId = web ? (track.songId ?? track.libraryId) : track.libraryId
        if let songId = rowSongId, playablePlaylistId(list) != nil {
            Button { play(list, from: songId) } label: {
                Image(systemName: OctoIcon.play.symbol)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(OctoColor.textSecondary)
                    .frame(width: 36, height: 36)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressScale())
            .accessibilityLabel(OctoStrings.t("imports.ios.row.play", ["title": track.title]))
            .padding(.leading, 4)
        }
        if track.stage == .missing || track.stage == .notFound, importGetMissingShown(session.outsideMusic), add != .saveOnly {
            GlassMoreMenu(label: OctoStrings.t("action.more"), quiet: true) {
                Button(add == .request ? OctoStrings.t("imports.ios.row.ask_copy") : OctoStrings.t("imports.row.keep_copy"), systemImage: OctoIcon.download.symbol) {
                    model.getSongs(list.id, keys: [track.key])
                }
                .disabled(model.working)
            }
        }
    }

    private func playablePlaylistId(_ list: ImportListSummary) -> String? {
        list.streamingPlaylistId ?? list.playlistId
    }

    /// Plays the list's own playlist from the web or server library, from a song when one is given.
    private func play(_ list: ImportListSummary, from songId: String?) {
        guard let id = playablePlaylistId(list), let client = session.client else { return }
        Task {
            guard let playlist = try? await client.playlist(id), !playlist.entry.isEmpty else {
                router.show(OctoStrings.t("imports.list.play_failed"))
                return
            }
            let start = songId.flatMap { wanted in playlist.entry.firstIndex { $0.id == wanted } } ?? 0
            player.playServerList(playlist.entry, from: start, id: playlist.id, name: playlist.name, octoGroup: playlist.octoGroup)
        }
    }

    /// Opens the list's own playlist page.
    private func openList(_ list: ImportListSummary) {
        guard let id = playablePlaylistId(list), let client = session.client else { return }
        Task {
            guard let playlist = try? await client.playlist(id) else {
                router.show(OctoStrings.t("imports.list.play_failed"))
                return
            }
            router.go(.playlist(playlist))
        }
    }

    // MARK: Keeping copies

    @ViewBuilder
    private func trickle(_ model: ImportModel, _ trickle: TrickleStatus) -> some View {
        SectionTitle(OctoStrings.t("imports.trickle.section")).padding(.top, 12)
        VStack(alignment: .leading, spacing: 8) {
            Text(trickle.title()).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            Text(trickle.line()).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
            if !importRetryShown(session.outsideMusic), let note = keepingNote(session.outsideMusic) {
                Text(note).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
            }
            FlowRow(spacing: 8) {
                if trickle.stage != .idle || trickle.queued > 0 {
                    if trickle.stage == .paused {
                        if importRetryShown(session.outsideMusic) {
                            GlazeButton(OctoStrings.t("imports.keep.resume"), size: .small, enabled: !model.working, lines: 2) { model.resume() }
                        }
                    } else {
                        GlazeButton(OctoStrings.t("imports.keep.pause"), size: .small, enabled: !model.working, lines: 2) { model.pause() }
                    }
                }
                if trickle.notFound > 0 && importRetryShown(session.outsideMusic) {
                    GlazeButton(OctoStrings.t("imports.trickle.look_again"), size: .small, enabled: !model.working, lines: 2) { model.retry() }
                }
                if trickle.done + trickle.notFound + trickle.skipped > 0 {
                    GlazeButton(OctoStrings.t("imports.trickle.clear_finished"), size: .small, enabled: !model.working, lines: 2) {
                        model.clearFinished()
                    }
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
        if let current = trickle.current { TrackLine(track: current, streaming: false) }
        ForEach(Array(trickle.shownNext.enumerated()), id: \.offset) { _, track in
            TrackLine(track: track, streaming: false) {
                GlazeButton(OctoStrings.t("imports.trickle.skip"), size: .extraSmall, enabled: !model.working) { model.skip(track.key) }.padding(.leading, 8)
            }
        }
        ForEach(Array(trickle.recent.enumerated()), id: \.offset) { _, track in
            TrackLine(track: track, streaming: false) {
                if (track.stage == .notFound || track.stage == .skipped) && importRetryShown(session.outsideMusic) {
                    GlazeButton(OctoStrings.t("action.retry"), size: .extraSmall, enabled: !model.working) { model.retry([track.key]) }.padding(.leading, 8)
                }
            }
        }
    }
}

/// How much of a list is on this server: a 3 point line, the accent over a muted track.
private struct Meter: View {
    let fraction: Double

    var body: some View {
        GeometryReader { box in
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 2).fill(OctoColor.textMuted.opacity(0.25))
                RoundedRectangle(cornerRadius: 2).fill(OctoColor.accent).frame(width: box.size.width * fraction)
            }
        }
        .frame(height: 3)
        .accessibilityHidden(true)
    }
}

/// One song of a list or of keeping: title, artist and the server's detail, then its state.
private struct TrackLine<Actions: View>: View {
    let track: ImportTrack
    let streaming: Bool
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 1) {
                Text(track.title).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary).lineLimit(1)
                Text(track.artist).font(.octoCaption).foregroundStyle(OctoColor.textMuted).lineLimit(1)
                if let detail = track.detailLine() {
                    Text(detail).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Text(stateWords).font(.octoCaption).foregroundStyle(stateColor).multilineTextAlignment(.trailing).padding(.leading, 12)
            actions
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private var stateWords: String {
        let word = trackStateLabel(track.stage, streaming: streaming)
        guard let progress = track.progress else { return word }
        return OctoStrings.t("imports.state.progress", ["state": word, "percent": formatCount(Int((progress * 100).rounded(.down)))])
    }

    private var stateColor: AnyShapeStyle {
        switch track.stage {
        case .have, .done: AnyShapeStyle(OctoColor.signalGreen)
        case .notFound where !streaming, .skipped: AnyShapeStyle(OctoColor.signalOrange)
        default: AnyShapeStyle(OctoColor.textSecondary)
        }
    }
}

extension TrackLine where Actions == EmptyView {
    init(track: ImportTrack, streaming: Bool) {
        self.init(track: track, streaming: streaming) { EmptyView() }
    }
}

/// Bring your music: the services as tiles, the step under way in a card, and the ways to use a
/// file already saved. Under the heads-up sheet it draws the step the sheet came from.
private struct BringYourMusicView: View {
    let model: ImportModel
    let services: ImportServices
    let pick: () -> Void
    let paste: () -> Void
    let play: (ImportListSummary) -> Void
    let open: (ImportListSummary) -> Void

    var body: some View {
        let shown = model.step.under
        let sending = if case .sending = shown { true } else { false }
        VStack(alignment: .leading, spacing: 24) {
            switch shown {
            case .choose, .headsUp:
                grid(title: ImportText.whereIsYourMusic, sending: sending)
                SettingsGroup(title: OctoStrings.t("imports.have_a_file")) {
                    fileRow(ImportText.useAFile, OctoStrings.t("imports.use_a_file_line"), button: OctoStrings.t("imports.choose_file"), action: pick)
                    fileRow(ImportText.pasteAList, ImportText.pasteLine, button: OctoStrings.t("imports.paste"), action: paste)
                }
            case .spotifyWays(let service):
                ImportCard(title: service.name, lines: [OctoStrings.t("imports.spotify.ways_line")]) {
                    AccentButton(ImportText.connectSpotifyKeepsUpdating, size: .medium, enabled: !model.signingIn, fillWidth: true, lines: 2) {
                        model.connectSpotify()
                    }
                    GlazeButton(ImportText.useAFile, size: .medium, fillWidth: true, lines: 2) { model.showSteps(service) }
                    GlazeButton(OctoStrings.t("action.back"), size: .small, fillWidth: true, lines: 2) { model.backToServices() }
                }
                grid(title: ImportText.pickAnother, sending: sending)
            case .waiting(let service):
                ImportCard(title: waitingTitle(service), lines: [service.map { waitingLine($0) } ?? ImportText.waitingAnyLine], mark: service?.id) {
                    AccentButton(ImportText.useDownloadedFile, size: .medium, fillWidth: true, lines: 2, action: pick)
                    if let service {
                        GlazeButton(ImportText.showStepsAgain, size: .medium, fillWidth: true, lines: 2) { model.showSteps(service) }
                    }
                    GlazeButton(ImportText.pasteAList, size: .medium, fillWidth: true, lines: 2, action: paste)
                    if let service {
                        GlazeButton(ImportText.openAgain, size: .small, fillWidth: true, lines: 2) { model.openExport(service) }
                    }
                }
                grid(title: ImportText.pickAnother, sending: sending)
            case .sending(_, let name):
                ImportCard(title: OctoStrings.t("imports.sending_title", ["list": name]), lines: [OctoStrings.t("imports.sending_line")]) {
                    GlazeButton(OctoStrings.t("imports.sending"), size: .medium, enabled: false, loading: true, fillWidth: true, lines: 2) {}
                }
                grid(title: ImportText.pickAnother, sending: sending)
            case .sent:
                if let result = model.result {
                    ImportCard(title: result.title, lines: [result.line, result.notice].compactMap { $0 }) {
                        if let list = result.playList {
                            AccentButton(OctoStrings.t("action.play"), icon: .play, size: .medium, fillWidth: true, lines: 2) { play(list) }
                            GlazeButton(OctoStrings.t("imports.open_list"), size: .medium, fillWidth: true, lines: 2) { open(list) }
                            GlazeButton(ImportText.bringMore, size: .small, fillWidth: true, lines: 2) { model.backToServices() }
                        } else {
                            AccentButton(ImportText.bringMore, size: .medium, fillWidth: true, lines: 2) { model.backToServices() }
                        }
                    }
                }
                grid(title: ImportText.pickAnother, sending: sending)
            }
        }
        .padding(.top, 8)
        .padding(.bottom, 8)
    }

    private func grid(title: String, sending: Bool) -> some View {
        let chosen = model.step.service?.id
        let tiles = services.services
        return SettingsGroup(title: title) {
            VStack(alignment: .leading, spacing: 8) {
                if case .choose = model.step.under {
                    Text(ImportText.chooseLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
                }
                ForEach(Array(stride(from: 0, to: tiles.count, by: 2)), id: \.self) { start in
                    HStack(spacing: 8) {
                        tile(tiles[start], chosen: chosen, sending: sending)
                        if start + 1 < tiles.count {
                            tile(tiles[start + 1], chosen: chosen, sending: sending)
                        } else {
                            Color.clear.frame(maxWidth: .infinity, minHeight: 1)
                        }
                    }
                }
            }
            .padding(16)
        }
    }

    /// A service's tile: its mark 22 by 22 at the leading edge and 10 before the name, the name
    /// at the same inset when there is no mark. Picked, it keeps the neutral surface and shows an
    /// accent ring with a check. Every tap goes through `choose`.
    private func tile(_ service: ImportServiceLink, chosen: String?, sending: Bool) -> some View {
        let picked = service.id == chosen
        let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        return Button { model.choose(service) } label: {
            HStack(spacing: 10) {
                if BrandMarkView.has(service.id) { BrandMarkView(service.id, size: 22) }
                Text(service.name)
                    .font(.system(size: 15, weight: .semibold))
                    .multilineTextAlignment(.leading)
                    .lineLimit(2)
                    .minimumScaleFactor(10.0 / 15.0)
                    .foregroundStyle(OctoColor.textPrimary)
            }
            .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
            .padding(.leading, 14)
            .padding(.trailing, 24)
            .padding(.vertical, 8)
            .background(OctoColor.accent.opacity(0.06), in: shape)
            .overlay(shape.strokeBorder(picked ? AnyShapeStyle(OctoColor.accent) : AnyShapeStyle(OctoColor.textMuted.opacity(0.25)),
                                        lineWidth: picked ? 1.5 : 1))
            .overlay(alignment: .topTrailing) {
                if picked {
                    Image(systemName: OctoIcon.check.symbol)
                        .font(.system(size: 11, weight: .bold))
                        .frame(width: 14, height: 14)
                        .foregroundStyle(OctoColor.accent)
                        .padding(6)
                }
            }
            .animation(.easeOut(duration: 0.2), value: picked)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .disabled(sending)
        .opacity(sending ? 0.5 : 1)
        .accessibilityLabel(service.name)
        .accessibilityHint(OctoStrings.t("imports.tile_hint"))
        .accessibilityAddTraits(picked ? [.isSelected, .isButton] : .isButton)
    }

    private func fileRow(_ title: String, _ caption: String, button: String, action: @escaping () -> Void) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) {
                fileWords(title, caption)
                GlazeButton(button, size: .small, lines: 2, action: action)
            }
            VStack(alignment: .leading, spacing: 8) {
                fileWords(title, caption)
                GlazeButton(button, size: .small, lines: 2, action: action)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    private func fileWords(_ title: String, _ caption: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            Text(caption).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A card on Bring your music: an optional service mark, a heading, its lines, and its buttons
/// stacked full width.
private struct ImportCard<Buttons: View>: View {
    let title: String
    let lines: [String]
    var mark: String?
    @ViewBuilder var buttons: Buttons

    var body: some View {
        SettingsGroup {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    if let mark, BrandMarkView.has(mark) { BrandMarkView(mark, size: 22) }
                    Text(title).font(.octoBody).foregroundStyle(OctoColor.textPrimary).fixedSize(horizontal: false, vertical: true)
                }
                ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary).fixedSize(horizontal: false, vertical: true)
                }
                VStack(spacing: 8) { buttons }.padding(.top, 4)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// The paste sheet: a name, the list one song a line, then Cancel and Add the list always in view.
private struct PasteSheet: View {
    let close: () -> Void
    let send: (String, String) -> Void
    @State private var name = ""
    @State private var text = ""
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        VStack(alignment: .leading, spacing: 12) {
            Text(ImportText.pasteAList).font(.octoHeadline).foregroundStyle(OctoColor.textPrimary)
            Text(ImportText.pasteLine).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary).fixedSize(horizontal: false, vertical: true)
            GlassInput(OctoStrings.t("imports.paste_name_placeholder"), text: $name, submitLabel: .next)
            ZStack(alignment: .topLeading) {
                if text.isEmpty {
                    Text(OctoStrings.t("imports.paste_example")).font(.octoBody).foregroundStyle(OctoColor.textMuted).padding(.horizontal, 19).padding(.vertical, 22)
                        .accessibilityHidden(true)
                }
                TextEditor(text: $text)
                    .font(.octoBody)
                    .scrollContentBackground(.hidden)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .padding(14)
                    .accessibilityLabel(ImportText.pasteAList)
            }
            .frame(minHeight: 140, maxHeight: .infinity)
            .background(OctoColor.accent.opacity(0.1), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(OctoColor.accent.opacity(0.1)))
            HStack(spacing: 10) {
                GlazeButton(OctoStrings.t("action.cancel"), size: .medium, fillWidth: true, lines: 2, action: close)
                AccentButton(OctoStrings.t("imports.add_list"), size: .medium, enabled: !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                             fillWidth: true, lines: 2) {
                    let list = text
                    let named = name.trimmingCharacters(in: .whitespacesAndNewlines)
                    close()
                    send(list, named)
                    text = ""
                    name = ""
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
    }
}

import OctoKit
import SwiftUI

/// Sending plays to ListenBrainz, or a listen server of the person's own, straight from the phone, with
/// or without a music server.
struct ScrobblingSettingsPage: View {
    var highlight: String?
    @Environment(\.openURL) private var openURL
    @State private var settings = AppSettings.shared
    @State private var sync = ListenBrainzSync.shared
    @Environment(Session.self) private var session
    /// The token as typed. Only held here while connecting, never saved as it is.
    @State private var token = ""
    @State private var checking = false
    @State private var problem: String?
    /// Nil while the form shows what is saved.
    @State private var pickedServer: ListenServerPick?
    @State private var typedAddress: String?
    /// Whether the form is open over a connection that still works.
    @State private var changing = false
    @State private var asked: PlainQuestion?
    @State private var serverListens: ServerListens?
    @Environment(\.dynamicTypeSize) private var textSize
    @FocusState private var focus: Field?

    private enum Field { case address, token }

    private struct PlainQuestion: Equatable {
        let ask: PlainAsk
        let base: String
    }

    private var pick: ListenServerPick { pickedServer ?? (settings.listenBrainz.ownServer ? .own : .listenBrainz) }

    private var address: String { typedAddress ?? shownListenAddress(settings.listenBrainz.server) }

    private var ready: Bool {
        !token.isEmpty && (pick == .listenBrainz || !address.trimmingCharacters(in: .whitespaces).isEmpty)
    }

    var body: some View {
        page
            .overlay {
                if let asked {
                    PlainSheet(detail: asked.ask.detail) {
                        self.asked = nil
                        check { await checkToken(asked.base) }
                    } cancel: {
                        problem = asked.ask.refused
                        self.asked = nil
                    }
                    .transition(.opacity)
                }
            }
            .animation(.easeOut(duration: 0.2), value: asked)
            .task { serverListens = await sync.serverListens(session) }
    }

    private var page: some View {
        let prefs = settings.listenBrainz
        let overlap = listenOverlap(serverListens, server: prefs.serverName, account: prefs.user ?? "")
        return SettingsPageFrame(title: SettingsPage.scrobbling.title, highlight: highlight) {
            SettingsGroup(title: "ListenBrainz", mark: { ListenBrainzMark() }) {
                ToggleRow(SettingsIndex.listenBrainz, isOn: prefs.enabled, helper: "The songs you play, on your profile.", onChange: sync.setEnabled)
                if prefs.enabled && prefs.connected {
                    if prefs.needsAttention {
                        NoteRow(prefs.ownServer ? ListenWords.keyStopped(prefs.serverName)
                            : "The saved token stopped working. Paste a new one; plays wait here until then.", color: OctoColor.error)
                    } else {
                        if let user = prefs.user, !user.isEmpty { InfoRow(nil, title: "Connected as", value: user) }
                        if prefs.ownServer {
                            ActionRow(SettingsIndex.listenServer, helper: prefs.serverName, trailing: changing ? "Cancel" : "Change") {
                                guard !checking else { return }
                                resetForm()
                                changing.toggle()
                            }
                        }
                    }
                    if sync.queued > 0 {
                        InfoRow(nil, title: "Waiting to send", value: SettingsSummaries.grouped(sync.queued))
                        if prefs.ownServer, !prefs.needsAttention, let waiting = sync.waiting { NoteRow(waiting) }
                    }
                }
            }
            if prefs.enabled {
                if !prefs.connected || prefs.needsAttention || changing {
                    SettingsGroup(title: "Connect", icon: SettingsIcon.key) {
                        ChoiceRow(SettingsIndex.listenServer, value: pick.label, question: SettingsQuestion(
                            SettingsIndex.listenServer.title, ListenServerPick.allCases, current: pick,
                            answer: { SettingsAnswer($0.label, $0.detail) }, pick: {
                                pickedServer = $0
                                problem = nil
                            }))
                        if pick == .own {
                            NoteRow(ListenWords.keyNote)
                        } else {
                            NoteRow("Paste the user token from your ListenBrainz settings. It stays encrypted on this phone.")
                            ActionRow(nil, title: "Open ListenBrainz settings") { openURL(listenBrainzTokenPage) }
                        }
                        tokenEntry
                    }
                }
                if prefs.connected {
                    SettingsGroup(footer: sendPlaysFooter(prefs, overlap)) {
                        ChoiceRow(SettingsIndex.sendPlays, value: prefs.sendPlays.label, question: SettingsQuestion(
                            SettingsIndex.sendPlays.title, SendPlays.allCases, current: prefs.sendPlays,
                            answer: { SettingsAnswer($0.label, $0.detail) }, pick: sync.setSendPlays))
                        if prefs.sendPlays == .all && overlap == .same {
                            NoteRow(ListenWords.serverSendsHere(prefs.serverName), color: OctoColor.error)
                        } else if prefs.sendPlays == .all && overlap == .maybe {
                            NoteRow(ListenWords.serverSendsMaybeHere(prefs.serverName))
                        }
                        ToggleRow(SettingsIndex.nowPlaying, isOn: prefs.nowPlaying, helper: "Shown on your profile while it plays.",
                                  onChange: sync.setNowPlaying)
                    }
                    SettingsGroup {
                        ActionRow(SettingsIndex.scrobblingDisconnect, chevron: false, destructive: true) {
                            resetForm()
                            changing = false
                            Task { await sync.disconnect() }
                        }
                    }
                }
            }
        }
    }

    private func sendPlaysFooter(_ prefs: ListenBrainzPrefs, _ overlap: ListenOverlap) -> String? {
        if overlap == .none { return "If your server already sends its plays, choose Only songs on this phone so none count twice." }
        return prefs.sendPlays == .phoneOnly ? ListenWords.serverSendsItsOwn(prefs.serverName) : nil
    }

    private var tokenLayout: AnyLayout {
        textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 10))
    }

    private func well(_ field: Field) -> some ViewModifier { ListenFieldWell(typing: focus == field) }

    /// The server's address when it is the person's own, the field the token is pasted into, Connect
    /// beside it, and what went wrong under them.
    private var tokenEntry: some View {
        VStack(alignment: .leading, spacing: 0) {
            if pick == .own {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Server address").font(.octoCaption).foregroundStyle(OctoColor.textMuted).accessibilityHidden(true)
                    TextField("http://192.168.1.5:4110", text: Binding(get: { address }, set: {
                        typedAddress = $0
                        problem = nil
                    }))
                    .keyboardType(.URL)
                    .textContentType(.URL)
                    .submitLabel(.next)
                    .focused($focus, equals: .address)
                    .onSubmit { focus = .token }
                    .accessibilityLabel("Server address")
                    .modifier(well(.address))
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
            tokenLayout {
                SecureField(pick == .own ? "API key" : "User token", text: Binding(get: { token }, set: { token = $0.trimmingCharacters(in: .whitespacesAndNewlines) }))
                    .textContentType(.password)
                    .submitLabel(.done)
                    .focused($focus, equals: .token)
                    .onSubmit(connect)
                    .modifier(well(.token))
                Button(action: connect) {
                    ZStack {
                        Text("Connect").opacity(checking ? 0 : 1)
                        if checking { ProgressView().controlSize(.small) }
                    }
                    .font(.octoBodySmall.weight(.semibold))
                    .frame(maxWidth: textSize.isAccessibilitySize ? .infinity : nil)
                }
                .buttonStyle(.glassProminent)
                .tint(OctoColor.accent)
                .disabled(!ready || checking)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            if let problem {
                Text(problem)
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.error)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 12)
            }
        }
    }

    private func connect() {
        guard !checking, ready else { return }
        let typed = pick == .own ? ListenAddress(address) : .listenBrainz
        check {
            switch typed {
            case .listenBrainz: await checkToken("")
            case .refused(let words): problem = words
            case .own(let server):
                switch await sync.find(server, session: session) {
                case .found(let base): await checkToken(base.absoluteString)
                case .asksFirst(let base, let address):
                    asked = PlainQuestion(ask: PlainAsk(address, home: server.home, mode: .apiKey), base: base.absoluteString)
                case .missed(let words): problem = words
                }
            }
        }
    }

    private func check(_ work: @escaping @MainActor () async -> Void) {
        checking = true
        problem = nil
        Task {
            await work()
            checking = false
        }
    }

    private func checkToken(_ base: String) async {
        let name = listenServerName(base)
        switch await sync.connect(token, base: base, session: session) {
        case .valid:
            resetForm()
            changing = false
        case .invalid:
            problem = base.isEmpty ? "ListenBrainz did not accept that token. Copy it again from your settings page." : ListenWords.keyRefused(name)
        case .unreachable:
            problem = base.isEmpty ? "Couldn't reach ListenBrainz. Check the connection and try again." : ListenWords.unreachable(name)
        }
    }

    private func resetForm() {
        token = ""
        problem = nil
        pickedServer = nil
        typedAddress = nil
    }
}

private enum ListenServerPick: CaseIterable {
    case listenBrainz, own

    var label: String {
        switch self {
        case .listenBrainz: listenBrainzName
        case .own: "My own server"
        }
    }

    var detail: String {
        switch self {
        case .listenBrainz: "Your profile on listenbrainz.org"
        case .own: "Koito or Maloja"
        }
    }
}

private struct ListenFieldWell: ViewModifier {
    let typing: Bool

    func body(content: Content) -> some View {
        content
            .font(.octoBody)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .background(OctoColor.accent.opacity(typing ? 0.15 : 0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(OctoColor.accent.opacity(typing ? 0.6 : 0.1), lineWidth: typing ? 1.5 : 1))
    }
}

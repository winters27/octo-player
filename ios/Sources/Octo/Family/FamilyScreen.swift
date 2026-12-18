import OctoKit
import UserNotifications
import SwiftUI

/// Family on the server in use, in the order every app shows it: a manager's requests waiting
/// and members first; a member's Getting started, plan, requests, saved songs, devices, the login
/// for other apps, and leaving. The server decides; this shows what it says.
struct FamilyScreen: View {
    @Environment(Accounts.self) private var accounts
    @Environment(Router.self) private var router
    @Environment(Session.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @State private var changingPassword = false
    @State private var resetting: FamilyMember?
    @State private var addingMember = false
    @State private var seeAll = false
    @State private var language = LanguageState.shared

    var body: some View {
        let hub = accounts.family
        let model = hub.model
        let _ = language.locale
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                PageHeader(FamilyText.family)
                VStack(alignment: .leading, spacing: 0) {
                    if let info = model.info {
                        NoticesRow()
                        if let said = model.said { PanelLine(text: said, color: OctoColor.textSecondary) }
                        let start = model.gettingStarted(hidden: hub.startHidden)
                        ForEach(model.sections(start), id: \.self) { part in
                            section(part, hub: hub, info: info, start: start)
                        }
                    } else {
                        PanelLine(text: model.problem ?? language.t("family.asking"))
                    }
                }
                .readableColumn()
            }
            .padding(.top, pageTopGap)
        }
        .scrollDismissesKeyboard(.interactively)
        .barClearance()
        .onAppear { model.watch() }
        .onDisappear { model.stop() }
        .onChange(of: scenePhase, initial: true) { _, phase in model.handOver.sheetOnScreen(phase != .background) }
        .opensWhenAsked("reset_password") { resetting = model.info?.manager?.members.first }
        .opensWhenAsked("family_remove") {
            if let member = model.info?.manager?.members.first(where: { model.mayRemove($0) }) { model.openRemove(member) }
        }
        .opensWhenAsked("family_leave") { model.openLeave() }
        .sheet(isPresented: Binding(get: { model.handOver.sheet != nil }, set: { if !$0 { model.handOver.close() } })) {
            HandOverSheetHost(hub: hub).familySheet()
        }
        .sheet(isPresented: Binding(get: { model.invite != nil }, set: { if !$0 { model.closeInvite() } })) {
            InviteSheetHost(hub: hub).familySheet()
        }
        .sheet(isPresented: Binding(get: { model.removal != nil }, set: { if !$0 { model.closeRemove() } })) {
            if let sheet = model.removal { RemoveSheetView(model: model, sheet: sheet).familySheet() }
        }
        .sheet(isPresented: Binding(get: { model.leaving != nil }, set: { if !$0 { model.closeLeave() } })) {
            if let sheet = model.leaving {
                LeaveSheetView(model: model, sheet: sheet, ownerName: model.me?.ownerName, username: model.me?.username ?? "",
                               downloadsGo: hub.leaveDeletesDownloads)
                    .familySheet()
            }
        }
        .sheet(isPresented: $changingPassword) {
            FamilyPasswordSheet(change: hub.changePassword, close: { changingPassword = false })
                .familySheet()
        }
    }

    @ViewBuilder
    private func section(_ part: FamilySection, hub: FamilyHub, info: FamilyInfo, start: GettingStarted?) -> some View {
        let model = hub.model
        switch part {
        case .inbox: inbox(model)
        case .members:
            if let manager = info.manager { members(model, manager) }
        case .start:
            if let start {
                title(part.title)
                GettingStartedCard(start: start, act: { item in startAction(item, model: model) }, hide: hub.hideStart)
            }
        case .plan: plan(info.me, start: start)
        case .requests: requests(model)
        case .saved: saved(hub, me: info.me)
        case .devices: devices(model)
        case .login:
            if let login = model.login {
                title(part.title)
                LoginCard(login: login, fallback: hub.serverAddress, changePassword: { changingPassword = true },
                          showQr: { model.handOver.open() })
            }
        case .leave: leave(model)
        }
    }

    private func startAction(_ item: StartItem, model: FamilyModel) {
        switch item {
        case .music: router.openInSettings(.imports)
        case .devices: model.handOver.open()
        case .joined: break
        }
    }

    private func title(_ text: String) -> some View {
        SectionTitle(text).padding(.top, 16)
    }

    // MARK: My plan

    @ViewBuilder
    private func plan(_ me: FamilyMe, start: GettingStarted?) -> some View {
        let can = me.abilities
        let mode = session.outsideMusic
        title(FamilyText.myPlan)
        VStack(alignment: .leading, spacing: 6) {
            Text(planTitle(me)).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            let library = libraryRow(me)
            if can.musicGoesToShared {
                Text(library.title).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary)
            } else {
                Text(planSpaceLine(me)).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary)
                if let share = library.share {
                    GeometryReader { geometry in
                        ZStack(alignment: .leading) {
                            RoundedRectangle(cornerRadius: 2).fill(OctoColor.textMuted.opacity(0.25))
                            RoundedRectangle(cornerRadius: 2).fill(OctoColor.accent).frame(width: geometry.size.width * share)
                        }
                    }
                    .frame(height: 3)
                    .accessibilityHidden(true)
                }
            }
            if mode.savesOutside && (can.weeklyRequestLimit > 0 || me.requestsThisWeek > 0) {
                Text(weeklyLine(used: me.requestsThisWeek, limit: can.weeklyRequestLimit)).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
            }
            Text(language.t("family.plan.can_do")).font(.octoCaption).foregroundStyle(OctoColor.textSecondary).padding(.top, 6)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
        ForEach(seeAll ? familyPlanLines(can, mode: mode) : planAllowedLines(can, mode: mode), id: \.self) { line in
            HStack(spacing: 12) {
                Image(systemName: line.on ? "checkmark" : "xmark")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(line.on ? OctoColor.textSecondary : OctoColor.textMuted)
                    .frame(width: 16, height: 16)
                    .accessibilityHidden(true)
                Text(line.text).font(.octoBodySmall).foregroundStyle(line.on ? OctoColor.textPrimary : OctoColor.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 6)
        }
        if planHasHeldBack(can, mode: mode) {
            GlazeButton((seeAll ? language.t("action.show_less") : language.t("action.see_all")), size: .extraSmall, lines: 2) {
                withAnimation(.easeInOut(duration: 0.2)) { seeAll.toggle() }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 4)
        }
        if can.importPlaylists && start?.steps.contains(where: { $0.item == .music && !$0.done }) != true {
            VStack(alignment: .leading, spacing: 8) {
                Text(language.t("family.start.bring_title")).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
                Text(language.t("family.start.bring_desc")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
                GlazeButton(language.t("imports.bring_button"), size: .small, lines: 2) { router.openInSettings(.imports) }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
        }
    }

    // MARK: Requests, devices, saved

    @ViewBuilder
    private func requests(_ model: FamilyModel) -> some View {
        title(FamilyText.requests)
        if model.requests.isEmpty {
            PanelLine(text: familyRequestsEmptyLine(session.outsideMusic))
        }
        ForEach(model.requests) { request in
            FamilyItemLine(title: requestTitle(request),
                           line: requestKindLine(request),
                           state: request, cover: request.coverArt ?? request.target) {
                if request.state == .pending {
                    GlazeButton(language.t("action.cancel"), size: .extraSmall, enabled: !model.working, lines: 2) { model.cancel(request.id) }
                }
            }
        }
    }

    @ViewBuilder
    private func devices(_ model: FamilyModel) -> some View {
        title(FamilyText.devices)
        if model.devices.isEmpty { PanelLine(text: language.t("family.devices.empty")) }
        ForEach(model.devices) { device in
            FamilyItemLine(title: device.name.isEmpty ? language.t("family.devices.a_device") : device.name, line: deviceLine(device)) {
                if device.current {
                    Text(language.t("family.devices.this_phone")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                } else {
                    GlazeButton(FamilyText.removeFromList, size: .extraSmall, enabled: !model.working, lines: 2) { model.forget(device: device) }
                }
            }
        }
        VStack(alignment: .leading, spacing: 8) {
            Text(FamilyText.signOutEverywhere).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
            Text(FamilyText.signOutEverywhereLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 8) {
                GlazeButton(FamilyText.changePassword, size: .small, lines: 2) { changingPassword = true }
                GlazeButton(HandOverText.title, icon: .qrCode, size: .small, lines: 2) { model.handOver.open() }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    @ViewBuilder
    private func saved(_ hub: FamilyHub, me: FamilyMe) -> some View {
        let saved = hub.model.saved
        title(FamilyText.saved)
        if saved.isEmpty {
            PanelLine(text: familySavedEmptyLine(session.outsideMusic))
        } else {
            let asks = outsideActions(me, mode: session.outsideMusic).offersRequest
            ForEach(saved.songs) { song in
                let by = [song.artist, song.album].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: OctoStrings.t("imports.count.separator"))
                FamilyItemLine(title: song.title, line: by) {
                    HStack(spacing: 6) {
                        if asks {
                            GlazeButton(language.t("family.notice.request"), size: .extraSmall, lines: 2) { hub.ask(song.id, title: song.title) }
                        }
                        GlazeButton(language.t("action.remove"), size: .extraSmall, lines: 2) { hub.model.unsave(song.id, album: false) }
                    }
                }
            }
            ForEach(saved.albums) { album in
                FamilyItemLine(title: album.name, line: language.t("family.saved.album_line", ["artist": album.artist])) {
                    HStack(spacing: 6) {
                        if asks {
                            GlazeButton(language.t("family.notice.request"), size: .extraSmall, lines: 2) { hub.ask(album.id, title: album.name) }
                        }
                        GlazeButton(language.t("action.remove"), size: .extraSmall, lines: 2) { hub.model.unsave(album.id, album: true) }
                    }
                }
            }
        }
    }

    // MARK: Managers

    @ViewBuilder
    private func members(_ model: FamilyModel, _ manager: FamilyManager) -> some View {
        title(FamilyText.members)
        GlazeButton(language.t("family.members.add_someone"), icon: .person, size: .small, lines: 2) {
            withAnimation(.easeInOut(duration: 0.2)) { addingMember.toggle() }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
        .accessibilityAddTraits(addingMember ? .isSelected : [])
        if addingMember { AddMemberBlock(model: model, onAdded: { withAnimation(.easeInOut(duration: 0.2)) { addingMember = false } }) }
        if manager.liveStreams > 0 { PanelLine(text: language.p("family.members.playing_now", count: manager.liveStreams)) }
        ForEach(manager.members) { member in
            let name = shownName(displayName: member.displayName, username: member.username)
            let summary = [memberLine(member), memberStorageLine(member)].filter { !$0.isEmpty }.joined(separator: OctoStrings.t("imports.count.separator"))
            FamilyItemLine(title: name, line: summary,
                           note: removalLine(member), noteWarns: member.removeProblem != nil && !member.removing) {
                memberActions(model, member, name: name)
            }
        }
    }

    @ViewBuilder
    private func memberActions(_ model: FamilyModel, _ member: FamilyMember, name: String) -> some View {
        let removable = model.mayRemove(member)
        HStack(spacing: 6) {
            if member.removing {
                EmptyView()
            } else if removable && member.removeProblem != nil {
                GlazeButton(FamilySheetText.tryAgain, size: .extraSmall, enabled: !model.working, lines: 2) { model.openRemove(member) }
            } else {
                GlazeButton(FamilyText.resetPassword, size: .extraSmall, enabled: !model.working, lines: 2) { resetting = member }
                    .confirmationDialog(language.t("family.members.reset_title", ["name": name]),
                                        isPresented: Binding(get: { resetting?.id == member.id }, set: { if !$0 { resetting = nil } }),
                                        titleVisibility: .visible) {
                        Button(FamilyText.resetPassword, role: .destructive) { model.resetPassword(member) }
                    } message: {
                        Text(language.t("family.members.reset_line"))
                    }
                if removable {
                    GlazeButton(language.t("family.members.remove"), size: .extraSmall, tint: OctoColor.destructive, enabled: !model.working, lines: 2) {
                        model.openRemove(member)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func inbox(_ model: FamilyModel) -> some View {
        title(FamilyText.requestsWaiting)
        if model.inbox.isEmpty { PanelLine(text: language.t("family.inbox.empty")) }
        ForEach(model.inbox) { request in InboxLine(model: model, request: request) }
    }

    @ViewBuilder
    private func leave(_ model: FamilyModel) -> some View {
        title(FamilySection.leave.title)
        VStack(alignment: .leading, spacing: 8) {
            Text(language.t("family.leave.section_line")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                .fixedSize(horizontal: false, vertical: true)
            GlazeButton(language.t("family.section.leave"), size: .small, tint: OctoColor.destructive, lines: 2) { model.openLeave() }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }
}

/// On iPhone notices need the listener's yes; asked here, where it is clear what they are for.
private struct NoticesRow: View {
    @State private var allowed = true
    @Environment(\.openURL) private var openURL
    @State private var language = LanguageState.shared

    var body: some View {
        Group {
            if !allowed {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(language.t("family.notices.title"))
                            .font(.octoBodySmall)
                            .foregroundStyle(OctoColor.textPrimary)
                            .lineLimit(2)
                        Text(language.t("family.notices.line"))
                            .font(.octoCaption)
                            .foregroundStyle(OctoColor.textMuted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    GlazeButton(language.t("family.notices.turn_on"), size: .small, lines: 2) {
                        Task {
                            let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
                            if status == .denied, let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                                openURL(url)
                            } else {
                                allowed = await FamilyNotices.ask()
                            }
                        }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
            }
        }
        .task { allowed = await FamilyNotices.allowed() }
    }
}

/// A row of a list: its title, a line under it, a request's state when it is one, a note (a
/// removal running or stopped), and actions at the end.
struct FamilyItemLine<Actions: View>: View {
    let title: String
    let line: String
    var state: FamilyRequest?
    var cover: String?
    var note: String?
    var noteWarns = false
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: 0) {
            if let cover, !cover.isEmpty {
                BadgedCover(id: cover, size: 44, radius: 6, external: cover.hasPrefix("ext-")).padding(.trailing, 12)
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary).lineLimit(1)
                if !line.trimmingCharacters(in: .whitespaces).isEmpty {
                    Text(line).font(.octoCaption).foregroundStyle(OctoColor.textMuted).lineLimit(2)
                }
                if let state {
                    Text(requestStateLine(state)).font(.octoCaption).foregroundStyle(stateColor(state.state))
                }
                if let note {
                    Text(note).font(.octoCaption).foregroundStyle(noteWarns ? AnyShapeStyle(OctoColor.signalOrange) : AnyShapeStyle(OctoColor.textSecondary))
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            actions.padding(.leading, 12)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private func stateColor(_ state: FamilyRequestState) -> AnyShapeStyle {
        switch state {
        case .done: AnyShapeStyle(OctoColor.signalGreen)
        case .declined, .failed: AnyShapeStyle(OctoColor.signalOrange)
        default: AnyShapeStyle(OctoColor.textSecondary)
        }
    }
}

/// One waiting request: who asks, for what, a note for them, and the choice.
private struct InboxLine: View {
    let model: FamilyModel
    let request: FamilyRequest
    @State private var note = ""
    @State private var language = LanguageState.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 0) {
                let cover = request.coverArt ?? request.target
                if !cover.isEmpty { BadgedCover(id: cover, size: 44, radius: 6, external: cover.hasPrefix("ext-")).padding(.trailing, 12) }
                VStack(alignment: .leading, spacing: 1) {
                    Text(requestTitle(request)).font(.octoBody).foregroundStyle(OctoColor.textPrimary).lineLimit(2)
                    Text("\(request.displayName.isEmpty ? request.username : request.displayName) · \(requestKindLine(request))")
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textMuted)
                }
            }
            GlassInput(language.t("family.inbox.note"), text: $note)
            HStack(spacing: 8) {
                AccentButton(language.t("family.inbox.approve"), size: .small, enabled: !model.working, lines: 2) { model.approve(request.id, note: note) }
                GlazeButton(language.t("family.inbox.decline"), size: .small, enabled: !model.working, lines: 2) { model.decline(request.id, note: note) }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }
}

/// A new member: the name the family sees, their username and what they may do. They get an
/// invite as a QR code or a link.
private struct AddMemberBlock: View {
    let model: FamilyModel
    let onAdded: () -> Void
    @SceneStorage("family.add.name") private var name = ""
    @SceneStorage("family.add.username") private var username = ""
    @SceneStorage("family.add.preset") private var presetName = FamilyPreset.member.rawValue
    @SceneStorage("family.add.away") private var away = true
    @State private var typingUsername = false
    @State private var language = LanguageState.shared

    var body: some View {
        let preset = FamilyPreset(rawValue: presetName) ?? .member
        VStack(alignment: .leading, spacing: 8) {
            GlassInput(language.t("family.members.name_hint"), text: $name, submitLabel: .next) { typingUsername = true }
                .textInputAutocapitalization(.words)
            GlassInput(language.t("family.members.username_hint"), text: Binding(get: { username }, set: { username = $0.filter { !$0.isWhitespace }.lowercased() }),
                       focus: $typingUsername)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            HStack(spacing: 6) {
                ForEach(FamilyPreset.allCases, id: \.self) { choice in
                    if choice == preset {
                        AccentButton(OctoKit.presetName(choice), size: .extraSmall, lines: 2) { presetName = choice.rawValue }
                    } else {
                        GlazeButton(OctoKit.presetName(choice), size: .extraSmall, lines: 2) { presetName = choice.rawValue }
                    }
                }
            }
            Text(presetLine(preset)).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
            Button { away.toggle() } label: {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(FamilySheetText.allowAway).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                        Text(FamilySheetText.allowAwayLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    OctoSwitch(isOn: $away).allowsHitTesting(false).accessibilityHidden(true)
                }
                .padding(.vertical, 4)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(FamilySheetText.allowAway)
            .accessibilityValue((away ? language.t("family.switch.on") : language.t("family.switch.off")))
            .accessibilityAddTraits(.isToggle)
            AccentButton(language.t("family.members.add_and_invite"), size: .small,
                         enabled: !username.trimmingCharacters(in: .whitespaces).isEmpty && !model.working, lines: 2) {
                model.addMember(username: username, displayName: name, preset: preset, away: away) {
                    username = ""
                    name = ""
                    onAdded()
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }
}

/// The hand-over sheet while the source has one, following its new codes.
private struct HandOverSheetHost: View {
    let hub: FamilyHub

    var body: some View {
        let model = hub.model
        if let sheet = model.handOver.sheet {
            HandOverSheetView(source: model.handOver, sheet: sheet, awayAllowed: model.me?.abilities.away != false,
                              server: hub.serverAddress,
                              avatarName: (model.me?.displayName).flatMap { $0.isEmpty ? nil : $0 } ?? (model.me?.username ?? ""),
                              owner: model.me?.role == .owner,
                              username: (model.me?.username).flatMap { $0.isEmpty ? nil : $0 })
                .id(sheet.id)
        }
    }
}

/// The invite sheet while the family has one open.
private struct InviteSheetHost: View {
    let hub: FamilyHub

    var body: some View {
        let model = hub.model
        if let invite = model.invite {
            InviteSheetView(invite: invite, server: hub.serverAddress, owner: model.me?.role == .owner,
                            newLink: model.sendNewLink, done: model.closeInvite)
        }
    }
}

/// The request sheet, over everything: which quality, the week's requests left, and whether the
/// library is full. Opened from a song's menu and from Saved.
struct FamilyRequestSheetHost: ViewModifier {
    @Environment(Accounts.self) private var accounts

    func body(content: Content) -> some View {
        let hub = accounts.family
        content.sheet(item: Binding(get: { hub.me == nil ? nil : hub.asking }, set: { if $0 == nil { hub.closeSheet() } })) { ask in
            if let me = hub.me {
                RequestSheetBody(hub: hub, ask: ask, sheet: requestSheet(me))
                    .padding(.top, 24)
                    .fittedSheet()
            }
        }
    }
}

extension View {
    /// A family sheet: as tall as the screen allows, with its handle showing, its own header
    /// and footer inside.
    func familySheet() -> some View {
        padding(.top, 16)
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
    }
}

private struct RequestSheetBody: View {
    let hub: FamilyHub
    let ask: CopyAsk
    let sheet: RequestSheet
    @State private var picked: RequestQuality?
    @State private var language = LanguageState.shared

    var body: some View {
        let chosen = picked ?? sheet.initial
        VStack(alignment: .leading, spacing: 0) {
                Text(FamilyText.requestACopy).font(.octoSection).foregroundStyle(OctoColor.textPrimary).padding(.horizontal, 20)
                    .accessibilityAddTraits(.isHeader)
                Text(ask.title).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary).padding(.horizontal, 20).padding(.vertical, 4)
                ForEach(sheet.choices, id: \.self) { choice in
                    Button { picked = choice.quality } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(choice.label).font(.octoBody).foregroundStyle(choice.enabled ? OctoColor.textPrimary : OctoColor.textMuted)
                                Text(choice.detail).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                            }
                            Spacer()
                            if chosen == choice.quality {
                                Image(systemName: "checkmark").font(.system(size: 15, weight: .semibold)).foregroundStyle(OctoColor.textPrimary)
                                    .accessibilityLabel(language.t("family.request.picked"))
                            }
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(!choice.enabled)
                    .accessibilityAddTraits(chosen == choice.quality ? .isSelected : [])
                }
                VStack(alignment: .leading, spacing: 4) {
                    if let line = sheet.storageLine { Text(line).font(.octoCaption).foregroundStyle(OctoColor.signalOrange) }
                    if let line = sheet.quotaLine { Text(line).font(.octoCaption).foregroundStyle(OctoColor.textSecondary) }
                    Text(sheet.approvalLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
                AccentButton(language.t("family.notice.request"), fillWidth: true, lines: 2) { hub.request(ask, quality: chosen) }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 8)
        }
    }
}

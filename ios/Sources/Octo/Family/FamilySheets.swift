import OctoKit
import SwiftUI

/// A new member's invite, or the new sign-in link after a password reset: who it is for, where
/// they will listen, and two equal ways to hand it over (the code to scan here, the link to send
/// somewhere else), what happens next, and a new link.
struct InviteSheetView: View {
    let invite: InviteSheet
    let server: String
    let owner: Bool
    let newLink: () -> Void
    let done: () -> Void
    @State private var picked: LinkReach?
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        let options = invite.options
        let reach = picked ?? options.defaultReach
        let url = options.linkFor(reach)
        let ways = inviteWays(name: invite.name, reach: reach, options: options)
        VStack(spacing: 0) {
            SheetHeader(name: invite.name, title: invite.title, subtitle: FamilySheetText.inviteSubtitle, close: done)
            GeometryReader { geometry in
                SheetScrollArea(target: "then") {
                    if options.choosable {
                        ReachChooser(question: inviteReachQuestion(invite.name), label: inviteReachLabel,
                                     line: inviteReachLine(invite.name, reach, options), reach: reach, options: options,
                                     owner: owner, server: server) { picked = $0 }
                    }
                    if url != nil || invite.loading || invite.url == nil {
                        InviteWayCard(title: ways.nearTitle) {
                            let side = qrSide(geometry.size.width - 68)
                            VStack(spacing: 8) {
                                if let url {
                                    QrWell(link: url, label: language.t("family.invite.qr_label", ["name": invite.name]), side: side)
                                } else {
                                    QrPlaceholder(side: side + 16)
                                }
                                Text(ways.nearLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                                    .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                            }
                            .frame(maxWidth: .infinity)
                        }
                        InviteWayCard(title: ways.farTitle) {
                            Text(ways.farLine).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
                            if let url { SheetLinkRow(url: url) }
                            if ways.farNeedsOutside && url != nil { OutsideFirstBlock(owner: owner, server: server) }
                        }
                    }
                    SheetSection(label: language.t("family.invite.then")) {
                        Text(inviteNext(invite.name, reset: invite.reset)).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                            .fixedSize(horizontal: false, vertical: true).id("then")
                        if let error = invite.error { Text(error).font(.octoCaption).foregroundStyle(OctoColor.signalOrange) }
                    }
                }
            }
            SheetFooter(done: done) {
                Button(action: newLink) {
                    HStack(spacing: 6) {
                        Image(systemName: "square.and.arrow.up").font(.system(size: 14))
                        Text(FamilySheetText.sendNewLink).font(.system(size: 13, weight: .semibold)).lineLimit(2)
                    }
                    .foregroundStyle(OctoColor.accentHover)
                    .padding(.vertical, 8)
                }
                .buttonStyle(.plain)
                .disabled(invite.loading)
                .opacity(invite.loading ? 0.5 : 1)
            }
        }
        .id(invite.username)
    }
}

/// One way to hand an invite over, as a card of the same weight as the other: its title and
/// what it holds.
private struct InviteWayCard<Content: View>: View {
    let title: String
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.octoBody).foregroundStyle(OctoColor.textPrimary).fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            content
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(AccountColor.fill, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(OctoColor.hairline))
    }
}

/// "Sign in on another device": the QR code that hands this phone's sign-in to another device
/// of the same person, renewed while it shows, and the question when a device scans it.
struct HandOverSheetView: View {
    let source: HandOverSource
    let sheet: HandOverSheet
    let awayAllowed: Bool
    let server: String
    let avatarName: String
    let owner: Bool
    let username: String?
    @State private var now = Date()
    @State private var picked: LinkReach?
    @State private var notice = false
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        if let asking = sheet.asking {
            AskingView(asking: asking, sending: sheet.sending, allow: source.allow, deny: source.deny)
        } else {
            codeBody
        }
    }

    private var codeBody: some View {
        let start = sheet.start
        let seconds = secondsLeft(start?.expires, nowMs: Int64(now.timeIntervalSince1970 * 1_000))
        let ended = sheet.done != nil || sheet.failed != nil
        let subtitle = if sheet.done != nil {
            language.t("family.handover.handed_over")
        } else if sheet.waiting {
            language.t("family.handover.making")
        } else if sheet.stale {
            language.t("family.ios.handover.code_expired")
        } else {
            countdownLine(seconds)
        }
        let warn = start != nil && !sheet.stale && !ended && countdownWarns(seconds)
        let options = sheet.options(awayAllowed: awayAllowed, username: username)
        let reach = picked ?? options?.defaultReach ?? .anywhere
        return VStack(spacing: 0) {
            SheetHeader(name: avatarName, title: HandOverText.title, subtitle: subtitle,
                        subtitleColor: warn ? OctoColor.signalOrange : nil, clock: !ended, close: source.close)
            GeometryReader { geometry in
                SheetScrollArea(target: "what") {
                    let side = qrSide(geometry.size.width - 40)
                    if let done = sheet.done {
                        HStack(spacing: 12) {
                            Image(systemName: "checkmark").font(.system(size: 16, weight: .semibold)).foregroundStyle(OctoColor.signalGreen)
                                .frame(width: 32, height: 32).background(OctoColor.signalGreen.opacity(0.18), in: Circle())
                            Text(done).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(AccountColor.fill, in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(OctoColor.hairline))
                    } else if let failed = sheet.failed {
                        ProblemCard(words: failed, retry: source.newCode)
                    } else if let error = sheet.error, start == nil {
                        ProblemCard(words: error, retry: source.retry)
                    } else if let options {
                        if options.choosable {
                            ReachChooser(question: reachQuestion(own: true), label: { $0.label }, line: reachLine(reach, options), reach: reach,
                                         options: options, owner: owner, server: server) { picked = $0 }
                        }
                        codeAndLink(options.linkFor(reach), side: side)
                    } else {
                        QrPlaceholder(side: side + 16, label: language.t("family.handover.making")).frame(maxWidth: .infinity)
                    }
                }
            }
            SheetFooter(done: source.close) { EmptyView() }
        }
        .task {
            while !Task.isCancelled {
                let ms = Date().timeIntervalSince1970.truncatingRemainder(dividingBy: 1)
                try? await Task.sleep(for: .seconds(1 - ms))
                now = Date()
                if start != nil, !sheet.stale, !ended, let words = countdownAnnouncement(secondsLeft(sheet.start?.expires, nowMs: Int64(now.timeIntervalSince1970 * 1_000))) {
                    if words != lastAnnounced { UIAccessibility.post(notification: .announcement, argument: words) }
                    lastAnnounced = words
                }
            }
        }
        .task(id: sheet.renewed) {
            guard sheet.renewed > 0 else { return }
            withAnimation(.easeInOut(duration: 0.2)) { notice = true }
            UIAccessibility.post(notification: .announcement, argument: FamilySheetText.newCode)
            try? await Task.sleep(for: .milliseconds(FamilySheetText.newCodeMs))
            withAnimation(.easeInOut(duration: 0.2)) { notice = false }
        }
    }

    @State private var lastAnnounced: String?

    @ViewBuilder
    private func codeAndLink(_ link: String?, side: CGFloat) -> some View {
        if let link {
            VStack(spacing: 6) {
                QrWell(link: link, label: language.t("family.handover.qr_label"), side: side, dim: sheet.stale, tag: "family-sheet-qr") {
                    if sheet.stale {
                        VStack(spacing: 10) {
                            Text(FamilySheetText.stillThere).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
                            AccentButton(FamilySheetText.makeNewCode, size: .small, bright: true, lines: 2, action: source.newCode)
                        }
                    }
                }
                ZStack {
                    if notice {
                        HStack(spacing: 5) {
                            Image(systemName: "checkmark").font(.system(size: 11, weight: .semibold))
                            Text(FamilySheetText.newCode).font(.system(size: 12, weight: .semibold))
                        }
                        .foregroundStyle(OctoColor.textPrimary)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 2)
                        .octoSelectedFill(Capsule())
                        .transition(.opacity)
                    } else {
                        Text(HandOverText.caption).font(.octoCaption).foregroundStyle(OctoColor.textMuted).multilineTextAlignment(.center).transition(.opacity)
                    }
                }
                .frame(minHeight: 18)
            }
            .frame(maxWidth: .infinity)
            SheetSection(label: language.t("family.handover.or_open")) { SheetLinkRow(url: link) }
        }
        SheetSection(label: language.t("family.handover.what_happens")) {
            NumberedSteps(steps: [
                language.t("family.handover.step_scan"),
                language.t("family.handover.step_allow"),
                language.t("family.handover.step_sealed"),
            ])
        }
        .id("what")
        if sheet.refreshFailed {
            Text(FamilySheetText.renewFailed).font(.octoCaption).foregroundStyle(OctoColor.signalOrange)
        }
    }
}

/// A device scanned the code: its name large, its platform, and Allow or Deny.
struct AskingView: View {
    let asking: FamilySignInPending
    let sending: Bool
    let allow: () -> Void
    let deny: () -> Void
    @State private var language = LanguageState.shared

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: 10) {
                Image(systemName: "iphone")
                    .font(.system(size: 26))
                    .foregroundStyle(OctoColor.textPrimary)
                    .frame(width: 64, height: 64)
                    .octoSelectedFill(Circle())
                Text(language.t("family.handover.sign_in_on")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                Text(asking.deviceName.trimmingCharacters(in: .whitespaces).isEmpty ? language.t("family.handover.new_device") : asking.deviceName)
                    .font(.octoTitle)
                    .foregroundStyle(OctoColor.textPrimary)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                if !asking.platform.isEmpty { Text(asking.platform).font(.octoBody).foregroundStyle(OctoColor.textSecondary) }
                Text(language.t("family.handover.asking_line"))
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textMuted)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 16)
            .frame(maxWidth: .infinity)
            Spacer(minLength: 0)
            SoftHairline()
            HStack(spacing: 10) {
                GlazeButton(HandOverText.deny, size: .medium, enabled: !sending, fillWidth: true, lines: 2, action: deny)
                AccentButton(HandOverText.allow, size: .medium, bright: true, loading: sending, fillWidth: true, lines: 2, action: allow)
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
        .onAppear { UIAccessibility.post(notification: .announcement, argument: askingTitle(asking)) }
    }
}

/// Changing a family member's password: the current one, the new one twice with how strong it
/// looks. It signs every other app and device out. While a change is on its way, from here or
/// Settings' form, Done sends nothing and the sheet stays. The change runs on its own
/// (`PasswordChanges`): once changed the sheet closes and the app's notice says so; a refusal
/// shows here, or in the notice once the sheet is gone.
struct FamilyPasswordSheet: View {
    let change: @MainActor (String, String) async -> PasswordChange
    let close: () -> Void
    @Environment(Session.self) private var session
    @Environment(Router.self) private var router
    @State private var draft = PasswordDraft()
    @State private var problem: String?
    @State private var onScreen = OnScreen()
    /// The field with the focus, by its place.
    @State private var typing: Int?
    @State private var language = LanguageState.shared

    /// A change of password is on its way, from this sheet or another form.
    private var busy: Bool { session.passwordChanges.running }

    var body: some View {
        VStack(spacing: 0) {
            SheetHeader(title: FamilyText.changePassword, subtitle: FamilyText.signOutEverywhereLine, clock: false, closeEnabled: !busy,
                        close: leave)
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    field(language.t("family.password.current"), $draft.current, 0)
                    field(language.t("family.password.new"), $draft.new, 1)
                    if let strength = passwordStrength(draft.new) { Text(strength).font(.octoCaption).foregroundStyle(OctoColor.textMuted) }
                    field(language.t("family.password.again"), $draft.confirm, 2)
                    if let problem { Text(problem).font(.octoCaption).foregroundStyle(OctoColor.error) }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 6)
            }
            SoftHairline()
            HStack(spacing: 10) {
                AccentButton(FamilyText.changePassword, size: .medium, bright: true, loading: busy, fillWidth: true, lines: 2, action: go)
                GlazeButton(language.t("action.cancel"), size: .medium, enabled: !busy, fillWidth: true, lines: 2, action: leave)
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
        .interactiveDismissDisabled(busy)
        .onAppear { onScreen.shown = true }
        .onDisappear { onScreen.shown = false }
    }

    /// One password field with its name over it; Next hands the focus to the field after it, Done
    /// on the last sends.
    private func field(_ name: String, _ text: Binding<String>, _ index: Int) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(name).font(.octoFormName).foregroundStyle(OctoColor.textPrimary).accessibilityHidden(true)
            GlassInput(index == 1 ? language.p("family.password.at_least", count: minPassword) : SignInWords.required,
                       text: Binding(get: { text.wrappedValue }, set: { text.wrappedValue = $0; problem = nil }),
                       secure: true, submitLabel: index == 2 ? .done : .next,
                       focus: Binding(get: { typing == index }, set: { now in if now { typing = index } else if typing == index { typing = nil } })) {
                if index == 2 { go() } else { typing = index + 1 }
            }
            .textContentType(index == 0 ? .password : .newPassword)
            .accessibilityLabel(name)
        }
    }

    /// Closes the sheet, unless a change is on its way: it stays until that answers.
    private func leave() {
        guard !busy else { return }
        close()
    }

    /// Sends the change once: while one is on its way, from here or another form, Done sends
    /// nothing more.
    private func go() {
        guard !busy else { return }
        if let problem = passwordDraftProblem(draft) {
            self.problem = problem
            return
        }
        problem = nil
        let draft = draft
        let change = change
        let router = router
        let onScreen = onScreen
        session.passwordChanges.change {
            await change(draft.current, draft.new)
        } words: { result in
            passwordChangeWords(result, family: true)
        } answered: { result, words in
            guard onScreen.shown else { return false }
            if result == .changed { close() } else { problem = words }
            return true
        } notice: { words, done in
            router.show(words, done: done)
        }
    }
}

/// Your login: the server's addresses and the username, each with a copy button, and the
/// password, changed from here. Under it, signing in on another device, opening it in Octo, and
/// how to use it in each app.
struct LoginCard: View {
    let login: FamilyLogin
    let fallback: String
    let changePassword: () -> Void
    let showQr: () -> Void
    @State private var open: String? = "Octo"
    @State private var language = LanguageState.shared

    var body: some View {
        let anywhere = login.anywhereAvailable && login.awayAllowed ? login.servers.anywhere : nil
        let home = login.servers.home
        let main = anywhere ?? home ?? fallback
        let _ = language.locale
        VStack(alignment: .leading, spacing: 10) {
            SoftCard {
                VStack(alignment: .leading, spacing: 0) {
                    Text(language.t("family.login.server")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                    HStack(spacing: 0) {
                        MonoValue(text: main)
                        CopyButton(value: main, name: language.t("family.login.copy_server"))
                    }
                    if let anywhere, let home, home != anywhere {
                        HStack(spacing: 0) {
                            Text(language.t("family.login.at_home")).font(.octoCaption).foregroundStyle(OctoColor.textMuted).padding(.trailing, 4)
                            MonoValue(text: home)
                            CopyButton(value: home, name: language.t("family.login.copy_home"))
                        }
                    }
                    if anywhere == nil && home != nil {
                        Text(FamilyText.homeOnlyLogin).font(.octoCaption).foregroundStyle(OctoColor.textMuted).padding(.bottom, 4)
                    }
                }
                .padding(.leading, 14)
                .padding(.trailing, 2)
                .padding(.top, 8)
                .padding(.bottom, 6)
                SoftHairline()
                HStack(spacing: 0) {
                    Text(language.t("server.username")).font(.octoCaption).foregroundStyle(OctoColor.textMuted).frame(width: 84, alignment: .leading)
                    MonoValue(text: login.username)
                    CopyButton(value: login.username, name: language.t("family.login.copy_username"))
                }
                .frame(minHeight: 46)
                .padding(.leading, 14)
                .padding(.trailing, 2)
                SoftHairline()
                HStack {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(language.t("server.password")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                        Text(FamilyText.passwordLine).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                    }
                    Spacer()
                    GlazeButton(FamilyText.changePassword, size: .small, lines: 2, action: changePassword)
                }
                .padding(.leading, 14)
                .padding(.trailing, 10)
                .padding(.vertical, 8)
            }
            HStack(spacing: 8) {
                AccentButton(HandOverText.title, icon: .qrCode, size: .small, bright: true, lines: 2, action: showQr)
                GlazeButton(FamilyText.openInOcto, size: .small, lines: 2) {
                    let link = FamilyLink.prefill(FamilySignInPrefill(server: main, username: login.username, home: home.flatMap { $0 == main ? nil : $0 }))
                    SystemEntries.shared?.family.open(.join(link))
                }
            }
            Text(FamilyText.useInAnyApp).font(.system(size: 12, weight: .semibold)).foregroundStyle(OctoColor.textSecondary)
            SoftCard {
                ForEach(Array(loginSteps(server: main, username: login.username).enumerated()), id: \.offset) { index, app in
                    let expanded = open == app.app
                    if index > 0 { SoftHairline() }
                    Button { open = expanded ? nil : app.app } label: {
                        HStack {
                            Text(app.app).font(.system(size: 14, weight: .semibold)).foregroundStyle(OctoColor.textPrimary)
                            Spacer()
                            Image(systemName: expanded ? "chevron.up" : "chevron.right").font(.system(size: 13)).foregroundStyle(OctoColor.textMuted)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 12)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint((expanded ? language.t("family.login.hide_steps") : language.t("family.login.show_steps")))
                    if expanded {
                        NumberedSteps(steps: app.steps).padding(.horizontal, 14).padding(.bottom, 12)
                    }
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }
}

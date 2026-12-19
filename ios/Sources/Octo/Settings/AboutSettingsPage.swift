import OctoKit
import OctoSystem
import SwiftUI
import UIKit

/// Which Octo this is, until when a sideloaded copy is signed, what's new in it, and looking for a newer one.
struct AboutSettingsPage: View {
    var highlight: String?
    /// When this copy's signing ends; nil for a TestFlight or App Store copy.
    private static let signingEnd = ProvisioningProfile.expiry()
    @Environment(\.openURL) private var openURL
    @State private var settings = AppSettings.shared
    @State private var language = LanguageState.shared
    @State private var updates = AppUpdates.shared
    @State private var navigator = SettingsNavigator.shared
    @State private var whatsNewOpen = false
    @State private var octoLicenseOpen = false
    @State private var opusLicenseOpen = false
    @State private var details: BugDetailsModel?
    @State private var gatheringDetails = false
    @State private var crashSwitch = CrashSwitch.isOn
    @State private var crashRecords: [CrashRecord] = []
    @State private var crashOpen = false
    @Environment(Session.self) private var session
    @Environment(SoundStore.self) private var sound
    @Environment(Accounts.self) private var accounts
    @Environment(Library.self) private var library
    @Environment(OfflineDownloads.self) private var offline

    var body: some View {
        let _ = language.locale
        let state = updates.state
        SettingsPageFrame(title: SettingsPage.about.title, highlight: highlight) {
            SettingsGroup {
                InfoRow(SettingsIndex.version, value: Session.appVersion)
                if let end = Self.signingEnd, let until = signedUntilText(end, now: .now) {
                    InfoRow(nil, title: "Signed until", value: until,
                            helper: signingEndsSoon(end, now: .now)
                                ? "Ends within a day. Refresh Octo in the app you installed it with, or it stops opening."
                                : "Refresh Octo in the app you installed it with before then.")
                }
                if let ready = state.ready {
                    ActionRow(nil, title: language.t("about.update_ready", ["version": ready.version]), helper: "Install it the way you put Octo on this iPhone.",
                              trailing: language.t("action.open"), enabled: ready.page != nil) {
                        if let page = ready.page { openURL(page) }
                    }
                    let notes = ready.notes.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !notes.isEmpty { NoteRow(notes, color: OctoColor.textSecondary) }
                }
                ActionRow(SettingsIndex.whatsNew) { whatsNewOpen = true }
            }
            SettingsGroup(title: "Updates", icon: SettingsIcon.sync) {
                if let off = state.off {
                    let localizedOff = off == "This is a test build, so it doesn't update itself." ? language.t("about.test_build_no_update") : off
                    NoteRow(localizedOff)
                } else {
                    ToggleRow(SettingsIndex.checkUpdates, isOn: settings.checkUpdatesAutomatically, helper: language.t("about.check_updates_helper"),
                              onChange: settings.setCheckUpdatesAutomatically)
                    ToggleRow(SettingsIndex.earlyVersions, isOn: settings.earlyVersions, helper: language.t("about.early_versions_helper"),
                              onChange: settings.setEarlyVersions)
                    ActionRow(SettingsIndex.checkNow, helper: state.line, chevron: false, busy: state.checking) { updates.checkNow() }
                }
            }
            SettingsGroup(title: BugDetailsWords.group, icon: SettingsIcon.help) {
                ActionRow(SettingsIndex.bugDetails, helper: BugDetailsWords.rowHelper, trailing: BugDetailsWords.share, chevron: false,
                          busy: gatheringDetails) { openDetails() }
                if let server = CrashServers.inUse(), !CrashRules.kept(server.facts, switchOn: true) {
                    ToggleRow(SettingsIndex.crashSend, isOn: crashSwitch, helper: CrashWords.switchHelper(server: server.facts.label)) { on in
                        CrashSwitch.set(on)
                        crashSwitch = on
                        if on { CrashCollectorHost.shared.requestRun() }
                    }
                }
                let newest = crashRecords.first
                let newestLabel = newest?.serverId.flatMap { CrashServers.facts(forId: $0)?.label } ?? ""
                let sentCount = crashRecords.filter { $0.state == .sent }.count
                let crashSummary = CrashWords.summary(newest: newest, count: sentCount, label: newestLabel)
                let localizedCrash = switch crashSummary {
                case "None yet": language.t("about.crash_reports_none")
                case "Kept on this phone": language.t("about.crash_reports_kept_phone")
                default: crashSummary
                }
                ActionRow(SettingsIndex.crashReports, helper: localizedCrash,
                          chevron: true) { crashOpen = true }
            }
            SettingsGroup(title: "Licenses", icon: SettingsIcon.info) {
                ActionRow(SettingsIndex.octoLicense,
                          helper: language.t("about.octo_license_summary"),
                          trailing: language.t("about.read"), chevron: false) { octoLicenseOpen = true }
                ActionRow(nil, title: "Opus audio decoder",
                          helper: "libopus 1.5.2, under the BSD license. Copyright Xiph.Org Foundation and others.",
                          trailing: language.t("about.read"), enabled: true) { opusLicenseOpen = true }
            }
            credit
        }
        .whatsNewPanel(isPresented: $whatsNewOpen)
        .sheet(isPresented: $octoLicenseOpen) {
            LicenseSheet(title: language.t("about.octo_license"), text: Self.octoLicense, trademark: Self.octoTrademark)
        }
        .sheet(isPresented: $opusLicenseOpen) { LicenseSheet(title: "Opus license", text: Self.opusLicense) }
        .sheet(isPresented: detailsOpen) {
            if let details { BugDetailsSheet(model: details) }
        }
        .sheet(isPresented: $crashOpen, onDismiss: { crashRecords = CrashCollectorHost.shared.store.list() }) { CrashReportsView() }
        .onAppear {
            crashSwitch = CrashSwitch.isOn
            crashRecords = CrashCollectorHost.shared.store.list()
        }
        .onChange(of: navigator.whatsNewOpen, initial: true) { _, open in
            if open {
                navigator.whatsNewOpen = false
                whatsNewOpen = true
            }
        }
    }

    /// Open while a gathered report shows; closing it lets the report go.
    private var detailsOpen: Binding<Bool> {
        Binding(get: { details != nil }, set: { if !$0 { details = nil } })
    }

    /// Gathers the report, the row busy meanwhile, then shows it. Each tap makes a fresh model.
    private func openDetails() {
        guard !gatheringDetails else { return }
        gatheringDetails = true
        let model = BugDetailsModel()
        Task {
            await model.gather {
                BugDetailsSnapshot.take(session: session, sound: sound, accounts: accounts, library: library, offline: offline)
            }
            gatheringDetails = false
            details = model
        }
    }

    /// One centered line: "Made by Winters with" and a small heart, read as one.
    private var credit: some View {
        HStack(spacing: 4) {
            Text("Made by Winters with").font(.octoCaption.italic()).foregroundStyle(OctoColor.textMuted)
            Image(systemName: SettingsIcon.liked).font(.system(size: 10)).frame(width: 12, height: 12).foregroundStyle(OctoColor.textMuted)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 32)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Made by Winters with love")
    }

    /// Octo Player's own license, bundled beside the app's other resources.
    private static let octoLicense: String = {
        guard let url = Bundle.module.url(forResource: "OCTO-LICENSE", withExtension: "txt", subdirectory: "Licenses"),
              let text = try? String(contentsOf: url, encoding: .utf8), !text.isEmpty else {
            return OctoStrings.t("about.license_fallback", ["url": LegalText.polyformURL])
        }
        return LegalText.lines(text)
    }()

    /// The repo's TRADEMARK.md, bundled beside the license and shown under it.
    private static let octoTrademark: String = {
        guard let url = Bundle.module.url(forResource: "OCTO-TRADEMARK", withExtension: "txt", subdirectory: "Licenses"),
              let text = try? String(contentsOf: url, encoding: .utf8), !text.isEmpty else {
            return OctoStrings.t("about.trademark_fallback")
        }
        return LegalText.trademark(text)
    }()

    /// libopus's own notice, bundled beside the app's other resources.
    private static let opusLicense: String = {
        guard let url = Bundle.module.url(forResource: "opus-COPYING", withExtension: "txt", subdirectory: "Licenses"),
              let text = try? String(contentsOf: url, encoding: .utf8) else {
            return "libopus 1.5.2. Copyright Xiph.Org Foundation and others. BSD license: https://opus-codec.org/license/"
        }
        return text
    }()
}

/// A license's full text, to read and copy, with its trademark notice under it when it has one. Copy
/// sits beside Done, never in the top-left place where a sheet keeps Cancel.
private struct LicenseSheet: View {
    let title: String
    let text: String
    var trademark: String? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var copied = false
    /// The phone's text size as a share of the standard size.
    @ScaledMetric(relativeTo: .body) private var textScale: CGFloat = 1

    var body: some View {
        let face: Font = LegalText.monospaced(textScale: Double(textScale)) ? .footnote.monospaced() : .footnote
        let heading = OctoStrings.t("about.trademarks")
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Text(LegalText.readable(text)).font(face)
                    if let trademark {
                        Text(heading)
                            .font(.headline)
                            .accessibilityAddTraits(.isHeader)
                            .padding(.top, 24)
                            .padding(.bottom, 8)
                        Text(LegalText.readable(trademark)).font(face)
                    }
                }
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button(copied ? OctoStrings.t("action.copied") : OctoStrings.t("action.copy")) {
                        UIPasteboard.general.string = trademark.map { LegalText.copyText(license: text, heading: heading, trademark: $0) } ?? text
                        copied = true
                    }
                }
                ToolbarItem(placement: .confirmationAction) { Button(OctoStrings.t("action.done")) { dismiss() } }
            }
            .sensoryFeedback(.success, trigger: copied)
            .task(id: copied) {
                guard copied else { return }
                try? await Task.sleep(for: .milliseconds(1800))
                copied = false
            }
        }
    }
}

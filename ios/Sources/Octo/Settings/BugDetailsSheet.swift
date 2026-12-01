import OctoKit
import SwiftUI
import UIKit

/// What the bug report takes from the app, on main, before anything else when the row is tapped:
/// the settings' values, the finished downloads, the scrub's known values, and the two counts read
/// off main.
struct BugDetailsSnapshot: Sendable {
    let choices: BugDetailsChoices
    let downloads: Int
    let needles: ScrubNeedles
    let librarySongs: @Sendable () async -> Int?
    let savedSongs: @Sendable () async -> Int?

    @MainActor
    static func take(session: Session, sound: SoundStore, accounts: Accounts, library: Library, offline: OfflineDownloads) -> BugDetailsSnapshot {
        let settings = AppSettings.shared
        let choices = BugDetailsChoices(player: settings.player, stream: settings.stream, offline: settings.offline, sound: sound.current,
                                        serverSignedIn: session.client != nil,
                                        family: BugDetails.family(supported: session.family, roleName: accounts.family.model.me?.roleName))
        let store = library.store
        return BugDetailsSnapshot(choices: choices, downloads: offline.done.count,
                                  needles: BugDetails.needles(from: session.servers, packageName: DeviceFacts.bundleId),
                                  librarySongs: { try? await store.count(sql: "SELECT COUNT(*) FROM track") },
                                  savedSongs: { await StreamCache.shared.fullySavedSongs().count })
    }
}

/// The made report: its text, the settings it names, whether a part ran out of time or was left
/// out, and the file to share (nil when it could not be written).
struct BugDetailsReady: Sendable {
    let text: String
    let settings: [DetailField]
    let missing: Bool
    let file: URL?
}

/// One opening of the sheet, made fresh for each so nothing of an earlier one carries over.
@MainActor
@Observable
final class BugDetailsModel {
    private(set) var ready: BugDetailsReady?
    var showAll = false

    /// Deletes any report file left from before, takes the app's values on main (none in the
    /// launch shell) and the memory reading, then reads the logs and builds the text and its file
    /// off main.
    func gather(_ take: @MainActor () -> BugDetailsSnapshot?) async {
        DiagnosticsFiles.sweepDetails()
        let app = take()
        let memory = MemoryRelief.shared.detailsReading()
        let device = DeviceFacts.current
        let upMinutes = Diagnostics.shared.upMinutes
        let writer = Diagnostics.shared.writer
        let fileName = BugDetailsWords.fileName(stamp: HealthTime.fileStamp(HealthTime.nowMs()))
        let made = await Task.detached(priority: .utility) {
            await BugDetailsGather.make(app: app, memoryNow: memory, device: device, upMinutes: upMinutes, writer: writer, fileName: fileName)
        }.value
        ready = made
        showAll = made.file == nil
    }

    /// The sheet closed: its file goes.
    func close() {
        guard let file = ready?.file else { return }
        try? FileManager.default.removeItem(at: file)
    }
}

/// Reads what the report holds, each part within `partSeconds`, all at once so the whole is done
/// within the same; a part not back in time is left out (or unknown, for a count). Then builds the
/// text and writes its file. Without the app's values (the launch shell) it reads the logs folder
/// alone: every setting and count is unknown, and the crash part is left out, since there are no
/// known values to scrub it with.
enum BugDetailsGather {
    static let partSeconds = 2.0

    static func make(app: BugDetailsSnapshot?, memoryNow: [DetailField], device: DeviceFacts, upMinutes: Int64, writer: HealthWriter,
                     fileName: String) async -> BugDetailsReady {
        async let log = DetailsWait.first(within: partSeconds) { () -> [String] in
            await writer.written()
            return RollingLog(folder: DiagnosticsFiles.logs).lastLines(BugDetails.logLinesKept)
        }
        async let launches = DetailsWait.first(within: partSeconds) { () -> [LaunchFacts] in
            (LaunchRecord.read(DiagnosticsFiles.launch) ?? []).map(\.facts)
        }
        async let exits = DetailsWait.first(within: partSeconds) { () -> [ExitCount] in DiagnosticsFiles.readExits() }
        async let crash = DetailsWait.first(within: partSeconds) { () -> String? in app == nil ? nil : DiagnosticsFiles.newestCrash() }
        async let songs = DetailsWait.first(within: partSeconds) { () -> Int? in await app?.librarySongs() }
        async let saved = DetailsWait.first(within: partSeconds) { () -> Int? in await app?.savedSongs() }
        let logLines = await log
        let launchFacts = await launches
        let exitCounts = await exits
        let crashText = await crash
        let songCount = await songs
        let savedCount = await saved

        var leftOut: Set<BugDetailsSection> = []
        if launchFacts == nil { leftOut.insert(.launches) }
        if exitCounts == nil { leftOut.insert(.exits) }
        if logLines == nil { leftOut.insert(.memoryLog) }
        if crashText == nil { leftOut.insert(.crash) }
        if app == nil { leftOut.insert(.crash) }
        let late = launchFacts == nil || exitCounts == nil || logLines == nil || crashText == nil || songCount == nil || savedCount == nil

        let counts = BugDetailsCounts(librarySongs: songCount ?? nil, downloads: app?.downloads, savedSongs: savedCount ?? nil)
        let settings = BugDetails.settings(app?.choices, counts: counts)
        let input = BugDetailsInput(version: device.version, build: device.build, system: device.system, upMinutes: upMinutes,
                                    memoryNow: memoryNow, settings: settings, launches: launchFacts ?? [], exits: exitCounts ?? [],
                                    logLines: logLines ?? [], crash: crashText ?? nil,
                                    needles: app?.needles ?? ScrubNeedles(servers: [], users: [], packageName: device.packageName),
                                    leftOut: leftOut)
        let text = BugDetails.text(input)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(fileName)
        var file: URL?
        do {
            try Data(text.utf8).write(to: url, options: [.atomic])
            file = url
        } catch {
            file = nil
        }
        return BugDetailsReady(text: text, settings: settings, missing: late || app == nil, file: file)
    }
}

/// The sheet the About page's row opens, once the report is gathered.
struct BugDetailsSheet: View {
    let model: BugDetailsModel

    var body: some View {
        BugDetailsPanel(model: model)
    }
}

/// The launch shell's form: gathered with no part of the app, from the logs folder alone.
struct BugDetailsShellSheet: View {
    @State private var model = BugDetailsModel()

    init() {}

    var body: some View {
        // The shell draws Octo's dark colors whatever the phone's look, and so does its sheet.
        BugDetailsPanel(model: model)
            .preferredColorScheme(.dark)
            .task { await model.gather { nil } }
    }
}

/// What both forms show: the words, the settings that go, and the whole text behind a disclosure,
/// with Cancel and Share. When the file could not be written there is no Share; the text shows open,
/// to copy.
private struct BugDetailsPanel: View {
    @Bindable var model: BugDetailsModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        NavigationStack {
            content
                .navigationTitle(BugDetailsWords.heading)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { toolbar }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onDisappear { model.close() }
    }

    @ViewBuilder
    private var content: some View {
        if let ready = model.ready {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    words(ready)
                    settings(ready)
                    everything(ready)
                }
                .padding(.top, 8)
                .padding(.bottom, 24)
            }
            .scrollEdgeEffectStyle(.soft, for: .top)
        } else {
            ProgressView()
                .tint(OctoColor.accent)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func words(_ ready: BugDetailsReady) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(BugDetailsWords.paragraphOne(device: BugDetailsWords.deviceIphone))
            Text(BugDetailsWords.paragraphTwo)
            if ready.file == nil {
                FormNote(.error, BugDetailsWords.cannotWrite)
            }
            if ready.missing {
                FormNote(.info, BugDetailsWords.notReady)
            }
        }
        .font(.body)
        .foregroundStyle(OctoColor.textSecondary)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 32)
    }

    private func settings(_ ready: BugDetailsReady) -> some View {
        SettingsGroup {
            ForEach(ready.settings, id: \.name) { field in
                setting(field.name, field.value ?? BugDetails.unknown)
            }
        }
    }

    /// One setting: its value beside its name, or under it at the accessibility text sizes, where
    /// beside it a long value would be cut.
    @ViewBuilder
    private func setting(_ name: String, _ value: String) -> some View {
        if textSize.isAccessibilitySize {
            RowFrame {
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.octoBody).foregroundStyle(OctoColor.textPrimary)
                    Text(value).font(.octoBodySmall).foregroundStyle(OctoColor.textSecondary)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
        } else {
            InfoRow(nil, title: name, value: value)
        }
    }

    private func everything(_ ready: BugDetailsReady) -> some View {
        DisclosureGroup(isExpanded: $model.showAll) {
            // On the settings' raised surface, out to the group's edge, its words on the same column.
            DetailsText(text: ready.text)
                .frame(height: 360)
                .padding(.horizontal, 16)
                .raisedPanel()
                .padding(.horizontal, -16)
                .padding(.top, 8)
        } label: {
            Text(BugDetailsWords.showEverything)
                .font(.octoBody)
                .foregroundStyle(OctoColor.textPrimary)
                .multilineTextAlignment(.leading)
        }
        .tint(OctoColor.accent)
        .padding(.horizontal, 32)
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) {
            // The theme's words: the accent falls under 4.5:1 on the bar's glass on a dark theme.
            Button { dismiss() } label: { barLabel(BugDetailsWords.cancel, icon: "xmark") }.tint(OctoColor.textPrimary)
        }
        ToolbarItem(placement: .principal) {
            // Drawn here so it shrinks to the room between the buttons; the bar's own title is cut.
            // It shrinks as far as that room needs, with no floor, and never wraps or cuts.
            Text(BugDetailsWords.heading)
                .font(.headline)
                .lineLimit(1)
                .minimumScaleFactor(0.01)
                .accessibilityAddTraits(.isHeader)
        }
        if let file = model.ready?.file {
            ToolbarItem(placement: .confirmationAction) {
                ShareLink(item: file, preview: SharePreview(BugDetailsWords.shareTitle)) {
                    barLabel(BugDetailsWords.share, icon: "square.and.arrow.up")
                }
                .tint(OctoColor.textPrimary)
            }
        } else {
            // No Share: an unseen twin of Cancel, with no glass, keeps the title on the bar's middle.
            ToolbarItem(placement: .confirmationAction) {
                Button {} label: { barLabel(BugDetailsWords.cancel, icon: "xmark") }
                    .hidden()
                    .disabled(true)
                    .accessibilityHidden(true)
            }
            .sharedBackgroundVisibility(.hidden)
        }
    }

    /// A bar button's words, as wide as the wider of Cancel and Share so the two buttons match and
    /// the title sits on the bar's middle; at the accessibility sizes its icon, which leaves the
    /// title the room the words would take. VoiceOver reads the words either way.
    @ViewBuilder
    private func barLabel(_ words: String, icon: String) -> some View {
        if sheetBarShowsIcons(accessibilitySize: textSize.isAccessibilitySize) {
            Image(systemName: icon).accessibilityLabel(words)
        } else {
            ZStack {
                Text(BugDetailsWords.cancel).hidden()
                Text(BugDetailsWords.share).hidden()
                Text(words)
            }
        }
    }
}

/// The whole report in a selectable, scrolling monospaced block, its lines fading at the block's two
/// ends.
private struct DetailsText: View {
    let text: String
    /// The depth of each end's fade, which the text's own first and last lines start clear of.
    private let fade: CGFloat = 20

    var body: some View {
        DetailsTextView(text: text, inset: fade).fadedEnds(top: fade, bottom: fade)
    }
}

/// A text view keeps a report of a few hundred kilobytes smooth, where one SwiftUI text would lay it
/// all out at once.
private struct DetailsTextView: UIViewRepresentable {
    let text: String
    let inset: CGFloat

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.isEditable = false
        view.isSelectable = true
        view.backgroundColor = .clear
        view.adjustsFontForContentSizeCategory = true
        view.font = UIFontMetrics(forTextStyle: .footnote).scaledFont(for: .monospacedSystemFont(ofSize: 12, weight: .regular))
        view.textColor = .label
        view.textContainerInset = UIEdgeInsets(top: inset, left: 0, bottom: inset, right: 0)
        view.textContainer.lineFragmentPadding = 0
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        if view.text != text { view.text = text }
    }
}

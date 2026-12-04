import Foundation
import Testing
@testable import OctoKit

/// The health log, the memory sampler and the bug report's sheet live in the app target, which has
/// no test target, so how they are wired is pinned by their text; every rule they follow is OctoKit's
/// and tested there.
@Suite struct AppHealthSourceTests {
    static let diagnostics = "Octo/App/Diagnostics.swift"
    static let relief = "Octo/App/MemoryRelief.swift"
    static let sheet = "Octo/Settings/BugDetailsSheet.swift"
    static let about = "Octo/Settings/AboutSettingsPage.swift"

    /// What a health line may never be handed: free text in any form.
    static let forbidden = ["\\(", "\"", ".name", "label", "username", "address", "host", "title", "description", "error", "path",
                            "url", "String(", "message", "server"]

    /// The names of what reads or writes the app's stores, which the launch shell's form and the
    /// gathering must never name.
    static let stores = ["Session", "AppSettings", "StreamCache", "CatalogStore", "Library", "UserDefaults", "Keychain", "SoundStore",
                         "OfflineDownloads", "Accounts", "ThemeState", "@Environment"]

    /// A file's text without its comment lines.
    private static func code(_ path: String) throws -> String {
        try SourceText.read(path).components(separatedBy: "\n")
            .filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }
            .joined(separator: "\n")
    }

    /// Each call of a function named after `prefix`, from its name to its closing parenthesis.
    private static func calls(_ prefix: String, in text: String) -> [String] {
        var out: [String] = []
        var from = text.startIndex
        while let found = text.range(of: prefix, range: from..<text.endIndex) {
            guard let open = text[found.upperBound...].firstIndex(of: "(") else { break }
            var depth = 0
            var index = open
            repeat {
                if text[index] == "(" { depth += 1 } else if text[index] == ")" { depth -= 1 }
                index = text.index(after: index)
            } while index < text.endIndex && depth > 0
            out.append(String(text[found.lowerBound..<index]))
            from = found.upperBound
        }
        return out
    }

    /// Red when the sheet builds its text on main or outside the shared builder, takes its needles
    /// from anywhere but the kept servers, or when the shell's form names a store, passes needles or
    /// keeps the crash part.
    @Test func theSheetBuildsTheTextOffMainThroughTheSharedBuilder() throws {
        let code = try Self.code(Self.sheet)
        let detached = try SourceText.slice(code, from: "Task.detached(priority: .utility) {", to: "}.value")
        #expect(detached.contains("BugDetailsGather.make("))
        #expect(SourceText.count("BugDetails.text(", in: code) == 1)
        let gather = try SourceText.slice(code, from: "enum BugDetailsGather {", to: "\n}\n")
        #expect(gather.contains("let text = BugDetails.text(input)"))
        #expect(code.contains("BugDetails.needles(from: session.servers, packageName: DeviceFacts.bundleId)"))
        #expect(SourceText.count("contentsOf", in: code) == 0)
        #expect(gather.contains("RollingLog(folder: DiagnosticsFiles.logs)"))
        #expect(gather.contains("LaunchRecord.read(DiagnosticsFiles.launch)"))
        #expect(gather.contains("DiagnosticsFiles.readExits()"))
        #expect(gather.contains("DiagnosticsFiles.newestCrash()"))
        #expect(gather.contains("if app == nil { leftOut.insert(.crash) }"))
        #expect(gather.contains("needles: app?.needles ?? ScrubNeedles(servers: [], users: [], packageName: device.packageName)"))
        let shell = try SourceText.slice(code, from: "struct BugDetailsShellSheet: View {", to: "\n}\n")
        #expect(shell.contains("await model.gather { nil }"))
        for name in Self.stores {
            #expect(!shell.contains(name), "the shell's form names \(name)")
            #expect(!gather.contains(name), "the gathering names \(name)")
        }
        let model = try SourceText.slice(code, from: "final class BugDetailsModel {", to: "\n}\n")
        #expect(try SourceText.at("DiagnosticsFiles.sweepDetails()", in: model) < SourceText.at("let app = take()", in: model))
        #expect(model.contains("try? FileManager.default.removeItem(at: file)"))
        #expect(code.contains(".onDisappear { model.close() }"))
    }

    /// Red when a health line is handed anything but numbers, flags, enum names, fixed words and the
    /// allowlisted system values, or is built in a file other than the two that own them.
    @Test func healthLinesGetOnlyNumbersFlagsAndFixedWords() throws {
        let sources = try ServerCallSourceTests.sources().filter { $0.path.hasPrefix("Octo/") }
        let callers = sources.filter { ServerCallSourceTests.code($0).contains("HealthLines.") }.map(\.path)
        #expect(Set(callers) == [Self.diagnostics, Self.relief], "\(callers)")
        var seen = 0
        for path in [Self.diagnostics, Self.relief] {
            for call in Self.calls("HealthLines.", in: try Self.code(path)) {
                seen += 1
                let arguments = String(call.drop { $0 != "(" })
                for token in Self.forbidden { #expect(!arguments.contains(token), "\(path): \(call) is handed \(token)") }
                if call.hasPrefix("HealthLines.start(") {
                    #expect(arguments.contains("version: facts.version"), "\(call)")
                    #expect(arguments.contains("os: DeviceFacts.systemName"), "\(call)")
                    #expect(arguments.contains("osVersion: facts.systemVersion"), "\(call)")
                    #expect(arguments.contains("model: facts.model"), "\(call)")
                }
            }
        }
        #expect(seen >= 18)
        let diagnostics = try Self.code(Self.diagnostics)
        #expect(SourceText.count("privacy: .public", in: diagnostics) == 1)
        #expect(diagnostics.contains("logger.notice(\"\\(text, privacy: .public)\")"))
        #expect(SourceText.count("Logger(", in: diagnostics) == 1)
    }

    /// Red when the row or the sheet types one of the shared words instead of naming it from
    /// BugDetailsWords.
    @Test func theRowAndTheSheetSayOnlyTheSharedWords() throws {
        let words: Set<String> = [
            BugDetailsWords.group, BugDetailsWords.rowTitle, BugDetailsWords.rowHelper, BugDetailsWords.searchHelper, BugDetailsWords.heading,
            BugDetailsWords.paragraphOne, BugDetailsWords.paragraphOne(device: BugDetailsWords.deviceIphone), BugDetailsWords.paragraphTwo,
            BugDetailsWords.notReady, BugDetailsWords.cannotWrite, BugDetailsWords.showEverything, BugDetailsWords.share,
            BugDetailsWords.cancel, BugDetailsWords.shareTitle, BugDetailsWords.fileName, BugDetailsWords.deviceIphone,
        ]
        for path in [Self.about, Self.sheet] {
            for literal in SourceText.literals(try Self.code(path)) {
                #expect(!words.contains(literal), "\(path) types \"\(literal)\"")
            }
        }
        let about = try Self.code(Self.about)
        for name in ["BugDetailsWords.group", "BugDetailsWords.rowHelper", "BugDetailsWords.share", "SettingsIndex.bugDetails"] {
            #expect(about.contains(name), "\(name)")
        }
        let sheet = try Self.code(Self.sheet)
        for name in ["BugDetailsWords.heading", "BugDetailsWords.paragraphOne(device: BugDetailsWords.deviceIphone)",
                     "BugDetailsWords.paragraphTwo", "BugDetailsWords.notReady", "BugDetailsWords.cannotWrite",
                     "BugDetailsWords.showEverything", "BugDetailsWords.share", "BugDetailsWords.cancel", "BugDetailsWords.shareTitle",
                     "BugDetailsWords.fileName(stamp:"] {
            #expect(sheet.contains(name), "\(name)")
        }
    }

    /// Red when the launch's kind reads the app's state, or the window scene's connection is not one
    /// of its events.
    @Test func theLaunchKindComesFromEventsNotTheAppState() throws {
        let diagnostics = try Self.code(Self.diagnostics)
        #expect(!diagnostics.contains("applicationState"))
        #expect(diagnostics.contains("LaunchRecord.kind(events: events, nowMs: now)"))
        let entries = try Self.code("Octo/System/SystemEntries.swift")
        let connect = try SourceText.slice(entries, from: "willConnectTo", to: "\n    }\n")
        #expect(connect.contains("Diagnostics.shared.note(.scene)"))
    }

    /// Red when the launch's events keep growing once its kind is settled: every button press
    /// after that would add one for the life of the process.
    @Test func theLaunchEventsStopOnceTheKindSettles() throws {
        let diagnostics = try Self.code(Self.diagnostics)
        let note = try SourceText.slice(diagnostics, from: "func note(_ event: LaunchEvent)", to: "\n    }\n")
        let guardAt = try #require(note.range(of: "guard kind == nil else { return }"))
        let appendAt = try #require(note.range(of: "events.append("))
        #expect(guardAt.lowerBound < appendAt.lowerBound)
        let settle = try SourceText.slice(diagnostics, from: "private func settle()", to: "\n    }\n")
        #expect(settle.contains("events = []"))
    }

    /// Red when the Help group leaves its place between Updates and Licenses, its icon or its row.
    @Test func theHelpGroupSitsBetweenUpdatesAndLicenses() throws {
        let about = try Self.code(Self.about)
        let updates = try SourceText.at("SettingsGroup(title: \"Updates\"", in: about)
        let help = try SourceText.at("SettingsGroup(title: BugDetailsWords.group, icon: SettingsIcon.help)", in: about)
        let licenses = try SourceText.at("SettingsGroup(title: \"Licenses\"", in: about)
        #expect(updates < help && help < licenses)
        #expect(SourceText.squashed(about).contains(
            "ActionRow(SettingsIndex.bugDetails, helper: BugDetailsWords.rowHelper, trailing: BugDetailsWords.share, chevron: false, busy: gatheringDetails)"))
        #expect(about.contains("BugDetailsSnapshot.take(session: session, sound: sound, accounts: accounts, library: library, offline: offline)"))
        #expect(try Self.code("Octo/Settings/SettingsRows.swift").contains("static let help = \"questionmark.circle\""))
    }

    /// Red when the sheet's words leave the settings' scroll, where at the largest text they pushed
    /// the settings and the disclosure out of reach, or scrolled lines meet a hard edge.
    @Test func theSheetScrollsItsWordsWithItsSettings() throws {
        let sheet = SourceText.squashed(try Self.code(Self.sheet))
        #expect(sheet.contains("ScrollView { VStack(alignment: .leading, spacing: 24) { words(ready) settings(ready) everything(ready) }"))
        #expect(SourceText.count("ScrollView", in: sheet) == 1)
        #expect(sheet.contains(".scrollEdgeEffectStyle(.soft, for: .top)"))
        #expect(sheet.contains("DetailsTextView(text: text, inset: fade).fadedEnds(top: fade, bottom: fade)"))
        #expect(sheet.contains("UIEdgeInsets(top: inset, left: 0, bottom: inset, right: 0)"))
    }

    /// Red when the sheet's title goes back to the bar's own, which cuts it, or a value is cut at the
    /// largest text.
    @Test func theSheetsTitleAndValuesAreNeverCut() throws {
        let sheet = SourceText.squashed(try Self.code(Self.sheet))
        #expect(sheet.contains("ToolbarItem(placement: .principal) { Text(BugDetailsWords.heading) .font(.headline) .lineLimit(1) .minimumScaleFactor(0.01) .accessibilityAddTraits(.isHeader) }"))
        #expect(sheet.contains(".navigationTitle(BugDetailsWords.heading)"))
        #expect(sheet.contains("if textSize.isAccessibilitySize { RowFrame { VStack(alignment: .leading, spacing: 2) {"))
        #expect(sheet.contains("} else { InfoRow(nil, title: name, value: value) }"))
    }

    /// Red when the sheet's title is held to half its size again, where at the largest text it sat at
    /// half the buttons' height, or the buttons keep their words there and take the title's room.
    @Test func theSheetsBarShowsIconsAtTheLargestTextAndItsTitleHasNoFloor() throws {
        let sheet = SourceText.squashed(try Self.code(Self.sheet))
        #expect(SourceText.count(".minimumScaleFactor(", in: sheet) == 1)
        #expect(sheet.contains(".minimumScaleFactor(0.01)"))
        #expect(sheet.contains("Button { dismiss() } label: { barLabel(BugDetailsWords.cancel, icon: \"xmark\") }.tint(OctoColor.textPrimary)"))
        #expect(sheet.contains("barLabel(BugDetailsWords.share, icon: \"square.and.arrow.up\") } .tint(OctoColor.textPrimary)"))
        #expect(sheet.contains("if sheetBarShowsIcons(accessibilitySize: textSize.isAccessibilitySize) { Image(systemName: icon).accessibilityLabel(words) } else {"))
        #expect(!sheet.contains(".labelStyle("))
    }

    /// Red when, with no Share, nothing holds Share's place, and the title sits right of the middle,
    /// or the place shows an empty glass capsule, or Cancel and Share differ in width and the title
    /// sits off the middle with both.
    @Test func theSheetsTitleStaysOnTheMiddleWithoutShare() throws {
        let sheet = SourceText.squashed(try Self.code(Self.sheet))
        #expect(sheet.contains("} else { ToolbarItem(placement: .confirmationAction) { Button {} label: { barLabel(BugDetailsWords.cancel, icon: \"xmark\") } .hidden() .disabled(true) .accessibilityHidden(true) } .sharedBackgroundVisibility(.hidden) }"))
        #expect(sheet.contains("} else { ZStack { Text(BugDetailsWords.cancel).hidden() Text(BugDetailsWords.share).hidden() Text(words) } }"))
    }

    /// Red when the open text floats under its label with no surface, or its fade sits outside it.
    @Test func theOpenTextSitsOnTheSettingsSurface() throws {
        let sheet = SourceText.squashed(try Self.code(Self.sheet))
        #expect(sheet.contains("DetailsText(text: ready.text) .frame(height: 360) .padding(.horizontal, 16) .raisedPanel() .padding(.horizontal, -16) .padding(.top, 8)"))
        #expect(sheet.contains("private let fade: CGFloat = 20"))
    }

    /// Red when a fade is a straight ramp again instead of the eased soft edge, in the scroll fades
    /// or in a long notice's.
    @Test func everyFadeIsTheEasedSoftEdge() throws {
        let fades = SourceText.squashed(try Self.code("Octo/Design/FadedEnds.swift"))
        #expect(fades.contains("Gradient(stops: softEdgeStops.map { .init(color: .black.opacity(fades ? $0.opacity : 1), location: $0.location) })"))
        #expect(fades.contains("LinearGradient(gradient: .softEdge(), startPoint: .top, endPoint: .bottom).frame(height: top)"))
        #expect(fades.contains("LinearGradient(gradient: .softEdge(), startPoint: .bottom, endPoint: .top).frame(height: bottom)"))
        let toasts = SourceText.squashed(try Self.code("Octo/Shell/Toasts.swift"))
        #expect(toasts.contains("LinearGradient(gradient: .softEdge(fades: more.above), startPoint: .top, endPoint: .bottom)"))
        #expect(toasts.contains("LinearGradient(gradient: .softEdge(fades: more.below), startPoint: .bottom, endPoint: .top)"))
        #expect(!fades.contains("LinearGradient(colors:") && !toasts.contains("LinearGradient(colors:"))
    }

    /// Red when a notice goes on a fixed time again, whatever its length, or while its words are being
    /// scrolled.
    @Test func aNoticeStaysToBeRead() throws {
        let router = SourceText.squashed(try Self.code("Octo/App/Router.swift"))
        #expect(router.contains("var seconds: Double { noticeSeconds(words: text, action: action != nil, long: long) }"))
        let toasts = SourceText.squashed(try Self.code("Octo/Shell/Toasts.swift"))
        #expect(toasts.contains("timer.hold = NoticeHold(shownAt: timer.now, seconds: toast.seconds)"))
        #expect(toasts.contains("guard let left = timer.hold.left(at: timer.now) else { try await Task.sleep(for: .milliseconds(250)) continue } if left <= 0 { break } try await Task.sleep(for: .seconds(left))"))
        #expect(toasts.contains("if moving { timer.hold.scrollStarted() } else { timer.hold.scrollStopped(at: timer.now, moreBelow: moreBelow) }"))
        #expect(toasts.contains(".onScrollPhaseChange { _, phase in scrolled(phase != .idle, more.below) }"))
        #expect(!toasts.contains("Task.sleep(for: .seconds(toast.seconds))"))
    }

    /// Red when a row's value or control is centered on its title and helper again, where Share sat
    /// 15 pt under its title, or stays beside them at the largest text, five lines under it.
    @Test func aRowsValueSitsOnItsTitlesLine() throws {
        let rows = SourceText.squashed(try Self.code("Octo/Settings/SettingsRows.swift"))
        let layout = try SourceText.slice(rows, from: "struct TitleValueLayout: Layout {", to: "private static var titleFont: UIFont {")
        #expect(layout.contains("let placed = rowPartTops(parts, anchor: anchor)"))
        #expect(layout.contains("part.place(at: CGPoint(x: x, y: top + line.tops[index]), anchor: .topLeading,"))
        #expect(layout.contains("RowPart(height: Double(size.height), baseline: Double(size[VerticalAlignment.firstTextBaseline]), capHeight: Double(cap))"))
        #expect(layout.contains("return share >= 1 ? titleFont.capHeight : readingFont.capHeight"))
        #expect(!layout.contains("bounds.midY"))
        #expect(rows.contains("struct Reading: View { let value: String var answers: [String] = [] var enabled = true var body: some View { ZStack(alignment: .topTrailing) {"))
        let stacked = "TitleValueLayout(stacked: rowStacksValue(accessibilitySize: textSize.isAccessibilitySize, hasHelper: helper != nil))"
        #expect(SourceText.count(stacked, in: rows) == 4)
        #expect(SourceText.count("TitleValueLayout {", in: rows) == 0)
        let playback = SourceText.squashed(try Self.code("Octo/Settings/PlaybackSettingsPage.swift"))
        #expect(SourceText.count(stacked, in: playback) == 1)
        let toggle = try SourceText.slice(rows, from: "struct ToggleRow: View {", to: ".onTapGesture")
        #expect(toggle.contains("RowLabel(title: title ?? entry?.title ?? \"\", below: helper, enabled: enabled).layoutValue(key: RowShare.self, value: 1)"))
    }

    /// Red when the sheet's notes lose their marks, its words the rows' column, its buttons the words'
    /// color, or the shell's form draws the dark palette on a light sheet.
    @Test func theSheetReadsOnItsOwnSurface() throws {
        let sheet = try Self.code(Self.sheet)
        #expect(sheet.contains("FormNote(.error, BugDetailsWords.cannotWrite)"))
        #expect(sheet.contains("FormNote(.info, BugDetailsWords.notReady)"))
        #expect(SourceText.count(".padding(.horizontal, 32)", in: sheet) == 2)
        #expect(SourceText.count(".tint(OctoColor.textPrimary)", in: sheet) == 2)
        let shell = try SourceText.slice(sheet, from: "struct BugDetailsShellSheet: View {", to: "\n}\n")
        #expect(shell.contains(".preferredColorScheme(.dark)"))
        #expect(SourceText.count(".preferredColorScheme(", in: sheet) == 1)
    }

    /// Red when a busy row gives up its word's room, so its title and helper wrap anew and back, its
    /// spinner leaves the title's line (centered on a two-line word), or VoiceOver still reads the
    /// hidden word. Where the spinner lands is `RowPartsTests.aSpinnerOnItsWordsBaselineSitsOnTheTitlesLine`.
    @Test func aBusyRowKeepsItsWordsPlace() throws {
        let rows = SourceText.squashed(try Self.code("Octo/Settings/SettingsRows.swift"))
        #expect(rows.contains(
            "if let trailing { Reading(value: trailing, enabled: enabled) .opacity(busy ? 0 : 1) .accessibilityHidden(busy) .overlay(alignment: Alignment(horizontal: .trailing, vertical: .firstTextBaseline)) { if busy { spinner.alignmentGuide(.firstTextBaseline) { size in CGFloat(rowControlGuide(height: Double(size.height), capHeight: Double(TitleValueLayout.readingFont.capHeight))) } } } .animation(nil, value: busy) .layoutValue(key: RowShare.self, value: 0.8) } else if busy { spinner }"))
        // The stacked line's widths and start come from the tested rule.
        #expect(rows.contains("let line = rowStackedLine(total: Double(total), ideal: ideal, shares: shares, spacing: Double(spacing))"))
        #expect(rows.contains("var x = bounds.minX + stackedLine(bounds.width, subviews).lineStart"))
    }

    /// Red when the started-over words go back to a line of two, which cut the part that says the
    /// library copies again, or a debug step shows them another way than the library does.
    @Test func theStartedOverWordsShowWhole() throws {
        let parts = SourceText.squashed(try Self.code("Octo/App/AppParts.swift"))
        #expect(parts.contains("announceLong: { words in router.show(words, long: true) })"))
        let data = try Self.code("Octo/Data/DataServices.swift")
        #expect(data.contains("announceLong(LaunchWords.startedOver("))
        #expect(SourceText.count("LaunchWords.startedOver(", in: data) == 1)
        let drive = try SourceText.slice(try Self.code("Octo/App/Drive.swift"), from: "func showStartedOver(", to: "\n    }\n")
        #expect(SourceText.count("LaunchWords.startedOver(", in: drive) == 3)
        #expect(SourceText.count(", long: true)", in: drive) == 3)
    }

    /// Red when the logs are made with file protection or into backups, leave the one serial
    /// utility queue, or MetricKit's crash text goes in uncleaned or its files unbounded.
    @Test func theLogsAreUnprotectedOutOfBackupsAndWrittenInOrder() throws {
        let code = try Self.code(Self.diagnostics)
        #expect(code.contains("attributes: [.protectionKey: FileProtectionType.none]"))
        #expect(code.contains("values.isExcludedFromBackup = true"))
        #expect(SourceText.count("options: [.atomic, .noFileProtection]", in: code) == 1)
        #expect(code.contains("DispatchQueue(label: \"app.winters.octo.health\", qos: .utility)"))
        #expect(code.contains("MXMetricManager.shared.add(inbox)"))
        #expect(code.contains("writer.crash(crash.jsonRepresentation()"))
        #expect(code.contains("kind: .crash"))
        #expect(code.contains("static let crashesKept = CrashFiles.crashesKept"))
        let start = try SourceText.slice(code, from: "func start() {", to: "\n    }\n")
        #expect(try SourceText.at("DiagnosticsFiles.prepare()", in: start) < SourceText.at("writer.begin(", in: start))
        #expect(start.contains("DiagnosticsFiles.sweepDetails()"))
        #expect(start.contains("phase(.`init`)"))
        let phase = try SourceText.slice(code, from: "func phase(_ phase: LaunchPhase) {", to: "\n    }\n")
        #expect(phase.contains("if phase == .initEnd { writer.stopHolding() }"))
    }

    /// Red when the sampler stops running every 5 minutes and at background entry, misses the
    /// footprint jetsam judges or a readout, or a warning clears caches before they exist.
    @Test func theSamplerReadsEveryFiveMinutesAndTheWarningClearsOnlyWhatExists() throws {
        let code = try Self.code(Self.relief)
        #expect(code.contains("static let sampleSeconds = 300.0"))
        #expect(code.contains("static let warningAfterSeconds = 2.0"))
        #expect(code.contains("UIApplication.didReceiveMemoryWarningNotification"))
        #expect(code.contains("UIApplication.didEnterBackgroundNotification"))
        #expect(code.contains("if attached { await clearPictureCaches() }"))
        #expect(code.contains("info.phys_footprint"))
        #expect(code.contains("os_proc_available_memory()"))
        #expect(code.contains("$0.engine.deck.processor.heldHops"))
        for readout in ["CatalogReadouts.current()", "ArtworkCache.ledgerBytes()", "Covers.ledgerBytes()", "SavedCopyWriter.pendingBytes()"] {
            #expect(code.contains(readout), "\(readout)")
        }
        let detailsReading = try SourceText.slice(code, from: "func detailsReading()", to: "\n    }\n")
        #expect(detailsReading.contains("sample()"))
    }
}

import Foundation
import Testing
@testable import OctoKit

@Suite struct BugDetailsTests {
    /// Red when the text differs from the hand-written golden by a line: exits in input order, a 0
    /// printed, 12 launches kept, ? in a header line or a known value let through.
    @Test func theTextIsTheHandWrittenGolden() throws {
        let text = BugDetails.text(try BugDetailsFiles.inputs())
        #expect(text.hasSuffix("\n") && !text.hasSuffix("\n\n"), "one final LF")
        let expected = try BugDetailsFiles.lines("phone-golden.txt")
        let actual = BugDetailsFiles.split(text)
        for index in 0..<max(expected.count, actual.count) {
            let want = index < expected.count ? expected[index] : nil
            let got = index < actual.count ? actual[index] : nil
            #expect(want == got, "line \(index + 1)")
        }
    }

    /// Red when the names list drifts from the shared file.
    @Test func theSettingsNamesAreTheSharedFile() throws {
        let names = try BugDetailsFiles.lines("settings-names.txt")
        #expect(BugDetails.settingsNames == names)
        #expect(BugDetails.settingsNames.count == 15)
    }

    /// Red when an uncut crash or an unbounded log takes the file past 512 KB.
    @Test func theFileStaysUnder512KbWithTheCrashCut() throws {
        var input = try BugDetailsFiles.inputs()
        input.logLines = (0..<10_000).map {
            "2026-11-27T10:09:19 min=\($0) footprint=310 available=1840 app=front playing=yes tap=412 rss=402 java=38 native=61"
        }
        let frame = "    at app.winters.octo.playback.QueueWindow.trim(QueueWindow.kt:1365)"
        input.crash = Array(repeating: frame, count: 30_000).joined(separator: "\n")
        input.launches = (0..<12).map {
            LaunchFacts(time: "2026-11-2\($0 % 8)T10:00:00", kind: "foreground", phase: "active", minutes: 60, footprintMb: 300, current: $0 == 11)
        }
        let text = BugDetails.text(input)
        #expect(text.utf8.count < 512 * 1024, "file is \(text.utf8.count) bytes")
        #expect(text.hasSuffix("\n(cut at 256 KB)\n"))
        let marker = try #require(text.range(of: "\nLast crash (raw):\n"))
        #expect(text[..<marker.lowerBound].utf8.count < 30 * 1024, "lines 1 to 8")
        let crashPart = String(text[marker.upperBound...].dropLast("(cut at 256 KB)\n".count))
        #expect(crashPart.utf8.count <= BugDetails.crashCapBytes)
        #expect(crashPart.hasSuffix(frame + "\n"))
        let lines = BugDetailsFiles.split(text)
        #expect(lines.filter { $0.contains(" min=") }.count == BugDetails.logLinesKept)
        #expect(lines.filter { $0.contains(" kind=foreground ended=") }.count == BugDetails.launchesKept)
    }

    /// Red when a first crash line past the cap is kept whole.
    @Test func aCrashLineLongerThanTheCapIsCutInsideIt() throws {
        var input = try BugDetailsFiles.inputs()
        input.crash = String(repeating: "ab ", count: 100_000)
        let text = BugDetails.text(input)
        let marker = try #require(text.range(of: "\nLast crash (raw):\n"))
        let crashLines = BugDetailsFiles.split(String(text[marker.upperBound...]))
        #expect(crashLines.count == 2)
        #expect((crashLines.first?.utf8.count ?? .max) <= BugDetails.crashCapBytes - 1)
        #expect(crashLines.last == "(cut at 256 KB)")
    }

    /// Red when nothing read says anything but unknown, ? and none reported.
    @Test func nothingReadSaysUnknownAndNoneReported() {
        let empty = BugDetailsInput(version: nil, build: nil, system: nil, upMinutes: nil, memoryNow: [], settings: [], launches: [],
                                    exits: [], logLines: [], crash: nil,
                                    needles: ScrubNeedles(servers: [], users: [], packageName: "app.winters.octo"))
        let expected = [
            "Octo unknown (unknown)",
            "unknown",
            "Up for unknown",
            "Memory now: ?",
            "Settings: " + BugDetails.settingsNames.map { "\($0)=unknown" }.joined(separator: ", "),
            "",
            "Last launches (newest last):",
            "none reported",
            "",
            "Exits (last report):",
            "none reported",
            "",
            "Memory log (newest last):",
            "none reported",
            "",
            "Last crash (raw):",
            "none reported",
        ]
        #expect(BugDetailsFiles.split(BugDetails.text(empty)) == expected)
    }

    /// Red when a section left out keeps its heading, or the rest of the text changes.
    @Test func aSectionLeftOutIsNotWrittenAtAll() throws {
        var input = try BugDetailsFiles.inputs()
        let whole = BugDetailsFiles.split(BugDetails.text(input))
        input.leftOut = [.crash]
        let noCrash = BugDetailsFiles.split(BugDetails.text(input))
        let crashAt = try #require(whole.firstIndex(of: "Last crash (raw):"))
        #expect(noCrash == Array(whole[..<(crashAt - 1)]))
        input.leftOut = [.launches, .exits, .memoryLog, .crash]
        #expect(BugDetailsFiles.split(BugDetails.text(input)) == Array(whole.prefix(5)))
    }

    /// Red when the known values reach past the memory log and the crash text.
    @Test func knownValuesStayOutOfTheFixedSections() throws {
        var input = try BugDetailsFiles.inputs()
        input.needles = ScrubNeedles(servers: ["large"], users: [], packageName: "app.winters.octo")
        input.logLines = ["cache large"]
        input.crash = "kept large"
        let text = BugDetails.text(input)
        #expect(text.contains("song cache=large"))
        #expect(text.contains("\ncache <server>\n"))
        #expect(text.contains("\nkept <server>\n"))
    }

    /// Red when a 0, an unknown side or an unknown kind makes an exits line.
    @Test func noExitAboveZeroReadsNoneReported() {
        #expect(BugDetails.exitLines([ExitCount(side: "front", kind: "normal", count: 0), ExitCount(side: "back", kind: "watchdog", count: 0)])
            == ["none reported"])
        #expect(BugDetails.exitLines([ExitCount(side: "side", kind: "normal", count: 2), ExitCount(side: "front", kind: "crash", count: 2)])
            == ["none reported"])
    }

    // MARK: Settings

    private func server() -> StoredServer {
        StoredServer(id: "den-1", label: "Den Server", address: URL(string: "https://music.example.com:4533/rest")!,
                     homeAddress: URL(string: "http://192.168.1.20:4533")!, username: "brandon_w", serverType: "navidrome",
                     serverVersion: "0.58.0")
    }

    private func choices(_ change: (inout BugDetailsChoices) -> Void = { _ in }) -> BugDetailsChoices {
        var player = PlayerPrefs()
        player.betweenSongs = .crossfade
        player.crossfadeSeconds = 6
        player.skipSilence = true
        player.animatedArt = .fullScreen
        player.theme = .moss
        player.themeLight = .paper
        player.themeDark = .dusk
        player.themeMatch = true
        var stream = StreamPrefs()
        stream.wifi = .original
        stream.mobile = .mp3(kbps: 128)
        var offline = OfflinePrefs()
        offline.cacheSize = .gb5
        offline.wifiOnly = false
        var made = BugDetailsChoices(player: player, stream: stream, offline: offline, sound: SoundSettings(), serverSignedIn: true, family: true)
        change(&made)
        return made
    }

    private func values(_ fields: [DetailField]) -> [String: String?] {
        var out: [String: String?] = [:]
        for field in fields { out[field.name] = .some(field.value) }
        return out
    }

    /// Red when a choice is in the wrong form (stream quality and theme as two names, Gapless as
    /// off, a sound shaping cause missed) or out of the shared order.
    @Test func theSettingsAreChoicesAndCountsInTheSharedOrder() {
        let fields = BugDetails.settings(choices(), counts: BugDetailsCounts(librarySongs: 48_213, downloads: 12, savedSongs: 87))
        #expect(fields.map(\.name) == BugDetails.settingsNames)
        #expect(fields.map(\.value) == [
            "crossfade", "6", "false", "true", "Original/Kbps128", "Gb5", "false", "full_screen", "false", "Paper/Dusk", "true", "true",
            "48213", "12", "87",
        ])
        let gapless = values(BugDetails.settings(choices { $0.player.betweenSongs = .gapless }, counts: BugDetailsCounts()))
        #expect(gapless["between songs"] == "off")
        #expect(gapless["smart automix"] == "false")
        let automix = values(BugDetails.settings(choices { $0.player.betweenSongs = .automix }, counts: BugDetailsCounts()))
        #expect(automix["between songs"] == "automix")
        #expect(automix["smart automix"] == "true")
        let fixed = values(BugDetails.settings(choices { $0.player.themeMatch = false }, counts: BugDetailsCounts()))
        #expect(fixed["theme"] == "Moss")
        #expect(fixed["library songs"] == .some(nil))
    }

    /// Red when one sound shaping cause alone leaves it off.
    @Test func soundShapingIsOnForEachCauseAlone() {
        var eq = SoundSettings()
        eq.eqEnabled = true
        var correction = SoundSettings()
        correction.correction = HeadphoneCorrection(name: "Den Server", source: "brandon_w", preampDb: -3, filters: [])
        var loudness = SoundSettings()
        loudness.replayGain = .track
        var preamp = SoundSettings()
        preamp.preampDb = 2
        for (name, sound) in [("eq", eq), ("correction", correction), ("loudness", loudness), ("preamp", preamp)] {
            #expect(BugDetails.soundShaping(sound), "\(name)")
            let shaped = values(BugDetails.settings(choices { $0.sound = sound }, counts: BugDetailsCounts()))
            #expect(shaped["sound shaping"] == "true", "\(name)")
        }
        #expect(!BugDetails.soundShaping(SoundSettings()))
    }

    /// Red when a setting's value names the server or the account.
    @Test func noSettingNamesTheServerOrTheAccount() {
        let server = server()
        let secret: Set<String> = [server.id, "Den Server", server.address.absoluteString, "music.example.com", "brandon_w",
                                   "http://192.168.1.20:4533", "192.168.1.20", "navidrome", "0.58.0", "brandon_w's cans"]
        let all = BugDetails.settings(choices {
            $0.sound.correction = HeadphoneCorrection(name: "brandon_w's cans", source: "Den Server", preampDb: 0, filters: [])
        }, counts: BugDetailsCounts(librarySongs: 1, downloads: 2, savedSongs: 3))
        for field in all {
            #expect(!secret.contains(field.value ?? ""), "\(field.name)")
        }
    }

    /// Red when the launch shell's read of nothing gives any value.
    @Test func nothingOfTheAppReadLeavesEveryValueUnknown() {
        let fields = BugDetails.settings(nil, counts: BugDetailsCounts())
        #expect(fields.map(\.name) == BugDetails.settingsNames)
        #expect(fields.allSatisfy { $0.value == nil })
    }

    /// Red when a server with no family reads as unknown, an unread account as false, or Unmanaged as in a family.
    @Test func familyFollowsTheServerAndTheRole() {
        #expect(BugDetails.family(supported: false, roleName: "Owner") == false)
        #expect(BugDetails.family(supported: true, roleName: nil) == nil)
        #expect(BugDetails.family(supported: true, roleName: "Unmanaged") == false)
        #expect(BugDetails.family(supported: true, roleName: "Member") == true)
        #expect(BugDetails.family(supported: true, roleName: "NewerRole") == true)
    }

    // MARK: Needles

    /// Red when the needles miss a kept server's host, label or user, or hold anything else.
    @Test func theNeedlesComeFromEveryKeptServer() {
        let away = StoredServer(id: "b", label: "  ", address: URL(string: "https://den.example.net/octo")!, username: "kid", signedOut: true)
        let needles = BugDetails.needles(from: [server(), away], packageName: "app.winters.octo")
        #expect(needles.servers == ["music.example.com", "192.168.1.20", "Den Server", "den.example.net"])
        #expect(needles.users == ["brandon_w", "kid"])
        #expect(needles.packageName == "app.winters.octo")
        #expect(!(needles.servers + needles.users).contains { $0.contains("/") || $0.contains(":") || $0.contains("rest") })
    }

    // MARK: Waiting for a part

    /// Red when a part that never answers holds the report.
    @Test func aPartThatAnswersInTimeIsKeptAndALateOneIsLeftOut() async {
        let quick = await DetailsWait.first(within: 5) { 7 }
        #expect(quick == 7)
        let late = await DetailsWait.first(within: 0.05) { () -> Int in
            try? await Task.sleep(nanoseconds: 30_000_000_000)
            return 7
        }
        #expect(late == nil)
        let answeredNil = await DetailsWait.first(within: 5) { () -> Int? in nil }
        #expect(answeredNil == .some(nil))
    }
}

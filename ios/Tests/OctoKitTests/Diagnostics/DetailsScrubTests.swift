import Foundation
import Testing
@testable import OctoKit

@Suite struct DetailsScrubTests {
    private struct Profile {
        var mode = "app"
        var servers: [String] = []
        var users: [String] = []
        var folders: [String] = []
        var headings: Set<String> = []

        var config: ScrubConfig {
            ScrubConfig(needles: servers.map { "server:" + $0 } + users.map { "user:" + $0 }, folders: folders, headings: headings)
        }
    }

    private func readProfile(_ block: [String]) throws -> Profile {
        var profile = Profile()
        for line in block.dropFirst() {
            switch line.components(separatedBy: ": ").first ?? "" {
            case "server": profile.servers.append(try BugDetailsFiles.value(line, "server"))
            case "user": profile.users.append(try BugDetailsFiles.value(line, "user"))
            case "folder": profile.folders.append(try BugDetailsFiles.value(line, "folder"))
            case "heading": profile.headings.insert(try BugDetailsFiles.value(line, "heading"))
            case "mode": profile.mode = try BugDetailsFiles.value(line, "mode")
            default: throw BugDetailsFiles.Problem(description: "unknown profile line: \(line)")
            }
        }
        return profile
    }

    private func filterFailure(_ block: [String]) throws -> String? {
        func all(_ label: String) throws -> [String] {
            try block.filter { $0.hasPrefix(label + ": ") }.map { try BugDetailsFiles.value($0, label) }
        }
        let entries = NeedleFilter.needles(
            servers: try all("filter-server"), users: try all("filter-user"), devices: try all("filter-device"),
            computers: try all("filter-computer"), model: try all("filter-model").first ?? "", osReleaseId: try all("filter-os-id").first)
        let servers = entries.filter { $0.hasPrefix("server:") }.map { String($0.dropFirst("server:".count)) }
        let users = entries.filter { $0.hasPrefix("user:") }.map { String($0.dropFirst("user:".count)) }
        let ok = try servers == (all("keep-server")) && users == (all("keep-user"))
        return ok ? nil : "filter \(block)\n  got servers \(servers) users \(users)"
    }

    /// Red when any scrub step differs from the Rust and Kotlin ports for a shared case.
    @Test func everySharedAppCaseScrubsAsWritten() throws {
        var failures: [String] = []
        var profile = Profile()
        var ran = 0
        for block in try BugDetailsFiles.blocks("scrub-cases.txt") {
            let head = block[0].components(separatedBy: ": ").first ?? ""
            if head == "profile" {
                profile = try readProfile(block)
            } else if head.hasPrefix("filter-") {
                if let failure = try filterFailure(block) { failures.append(failure) }
                ran += 1
            } else if profile.mode != "app" || head.hasPrefix("keep-") {
                continue
            } else if head == "in" {
                #expect(block.count == 2, "a case is two lines: \(block)")
                let input = try BugDetailsFiles.value(block[0], "in")
                let want = try BugDetailsFiles.value(block[1], "out")
                let got = DetailsScrub.text(input, config: profile.config)
                if got != want { failures.append("in: \(input)\n  want: \(want)\n  got:  \(got)") }
                ran += 1
            } else if head == "in-lines" {
                #expect(block.count == 2, "a case is two lines: \(block)")
                let input = try BugDetailsFiles.decode(try BugDetailsFiles.value(block[0], "in-lines"))
                let want = try BugDetailsFiles.decode(try BugDetailsFiles.value(block[1], "out-lines"))
                let got = DetailsScrub.text(input, config: profile.config)
                if got != want { failures.append("in-lines: \(block[0])\n  want: \(want)\n  got:  \(got)") }
                ran += 1
            } else {
                throw BugDetailsFiles.Problem(description: "unknown block: \(block)")
            }
        }
        #expect(ran >= 100, "app cases run: \(ran)")
        #expect(failures.isEmpty, "\(failures.joined(separator: "\n"))")
    }

    /// Red when the case file gains a CR (the pin lives in the Kotlin test) or loses most of its cases.
    @Test func theSharedCaseFileIsLfOnlyAndComplete() throws {
        let raw = try Data(contentsOf: try BugDetailsFiles.url("scrub-cases.txt"))
        #expect(!raw.contains(0x0D))
        #expect(try BugDetailsFiles.blocks("scrub-cases.txt").count >= 100)
    }

    /// Red when a user name goes without known values, as the fixed sections run.
    @Test func noNeedlesLeaveKnownValuesAlone() {
        #expect(DetailsScrub.text("signed in as brandon_w") == "signed in as brandon_w")
        #expect(DetailsScrub.text("https://music.example.com/x as brandon_w") == "<address> as brandon_w")
    }

    /// Red when a known value equal to a mark's word breaks the mark.
    @Test func aKnownValueEqualToAMarkWordLeavesTheMarkAlone() {
        let needles = ScrubNeedles(servers: [], users: ["email"], packageName: "app.winters.octo")
        #expect(DetailsScrub.text("mail name@example.com and email", needles: needles) == "mail <email> and <user>")
    }

    /// Red when a changed set of known values waits past the next line.
    @Test func newNeedlesAreUsedAtOnce() {
        let first = ScrubNeedles(servers: ["music.example.com"], users: [], packageName: "app.winters.octo")
        let second = ScrubNeedles(servers: ["den.example.net"], users: [], packageName: "app.winters.octo")
        #expect(DetailsScrub.line("host music.example.com", needles: first) == "host <server>")
        #expect(DetailsScrub.line("host music.example.com", needles: second) == "host music.example.com")
        #expect(DetailsScrub.line("host den.example.net", needles: second) == "host <server>")
        #expect(DetailsScrub.line("host music.example.com", needles: first) == "host <server>")
    }

    /// Red when a part of the bundle id becomes a known value.
    @Test func aPackagePartIsNeverAKnownValue() {
        let needles = ScrubNeedles(servers: [], users: ["musicbox", "brandon_w"], packageName: "app.musicbox.octo")
        #expect(needles.entries == ["user:brandon_w"])
        #expect(DetailsScrub.text("app.musicbox.octo.Main by brandon_w", needles: needles) == "app.musicbox.octo.Main by <user>")
    }

    /// Red when the regex engine's own reading of \s and . takes the place of the port's at a
    /// no-break space and a form feed.
    @Test func onlyAsciiSpacesEndAnAddressAndAFormFeedStaysInAPath() {
        let noBreak = String(Character(Unicode.Scalar(0x00A0)!))
        let formFeed = String(Character(Unicode.Scalar(0x000C)!))
        #expect(DetailsScrub.line("https://music.example.com/a" + noBreak + "b next", needles: nil) == "<address> next")
        #expect(DetailsScrub.line("/var/mobile/a" + formFeed + "b", needles: nil) == "<path>")
    }

    /// Red when a line break kind other than LF keeps two lines joined.
    @Test func everyLineBreakKindEndsALineAndTheResultUsesLf() {
        #expect(DetailsScrub.text("a\r\nb\rc\u{85}d\u{2028}e\u{2029}f\ng") == "a\nb\nc\nd\ne\nf\ng")
        #expect(DetailsScrub.text("a\u{0C}b") == "a\u{0C}b")
    }

    /// Red when a long line of paths costs more than seconds.
    @Test func aVeryLongLineOfPathsFinishesInSeconds() {
        let line = String(repeating: "/home/a /home/b ", count: 4_000)
        let started = Date()
        let out = DetailsScrub.text(line)
        #expect(Date().timeIntervalSince(started) < 8)
        #expect(!out.isEmpty)
    }

    /// Red when a path rule searches again before the scan passes its kept match.
    @Test func eachPathRuleSearchesAgainOnlyAfterTheScanPassesItsMatch() {
        let line = String(repeating: "/home/a, ", count: 4_000) + "/mnt/storage/Music Library/x"
        let searches = DetailsScrub.pathScanSearches(line, config: ScrubConfig(folders: ["/mnt/storage/Music Library"]))
        #expect((4_001...4_100).contains(searches), "searched \(searches) times")
    }

    /// Red when the frame regex reads `$` or `.` differently from the Rust and Kotlin ports, so a
    /// frame line with a known value inside keeps it only where the case file says.
    @Test func aFrameLineKeepsAKnownValueInsideIt() {
        let needles = ScrubNeedles(servers: [], users: ["Mixer"], packageName: "app.winters.octo")
        #expect(DetailsScrub.text("at app.winters.octo.audio.Mixer.ring(Mixer.kt:12)", needles: needles) == "at app.winters.octo.audio.Mixer.ring(Mixer.kt:12)")
        #expect(DetailsScrub.text("Mixer is broken", needles: needles) == "<user> is broken")
    }
}

@Suite struct NeedleFilterTests {
    /// Red when the filter's order or drops differ from the shared filter blocks' (checked there)
    /// for a plain mix of values.
    @Test func serversComeFirstThenUsersDevicesAndComputers() {
        let out = NeedleFilter.needles(
            servers: ["music.example.com", "nas"], users: ["brandon_w"], devices: ["Brandon's Pixel"], computers: ["DESKTOP-4F2K"],
            model: "Pixel 8 Pro", osReleaseId: "fedora")
        #expect(out == ["server:music.example.com", "server:example.com", "server:nas", "user:brandon_w", "user:Brandon's Pixel", "user:DESKTOP-4F2K"])
    }

    /// Red when a short value, a code word, a generic device or the OS id becomes a known value.
    @Test func shortValuesCodeWordsGenericDevicesAndTheOsIdAreDropped() {
        let out = NeedleFilter.needles(
            servers: ["ab", "Octo"], users: ["Admin", "OWNER"], devices: ["iPhone", "Octo device", "Octo for Linux", "Pixel 8"],
            computers: ["fedora"], model: "Pixel 8 Pro", osReleaseId: "fedora")
        #expect(out.isEmpty)
    }

    /// Red when a folder without a root, or only a root, becomes a path prefix.
    @Test func aFolderNeedsARootAndALevelBelowIt() {
        #expect(NeedleFilter.cleanFolder(" /srv/media/ ") == "/srv/media")
        #expect(NeedleFilter.cleanFolder("C:\\Users\\Mary\\") == "C:\\Users\\Mary")
        #expect(NeedleFilter.cleanFolder("\\\\nas\\music") == "\\\\nas\\music")
        #expect(NeedleFilter.cleanFolder("/") == nil)
        #expect(NeedleFilter.cleanFolder("C:\\") == nil)
        #expect(NeedleFilter.cleanFolder("relative/path") == nil)
        #expect(NeedleFilter.cleanFolder("") == nil)
    }

    /// Red when the code-word comparison folds anything but ASCII letters.
    @Test func asciiEqualsFoldsOnlyAsciiLetters() {
        #expect(NeedleFilter.asciiEquals("ADMIN", "admin"))
        #expect(!NeedleFilter.asciiEquals("\u{212A}", "k"))
        #expect(!NeedleFilter.usable("ab"))
        #expect(!NeedleFilter.usable("  Server "))
        #expect(NeedleFilter.usable("brandon_w"))
    }
}

@Suite struct BugDetailsHeadingTests {
    private func input(_ leftOut: Set<BugDetailsSection> = []) -> BugDetailsInput {
        BugDetailsInput(
            version: "1.14.0", build: "1140", system: "iPhone 17, iOS 26", upMinutes: 12, memoryNow: [DetailField("private", "412")],
            settings: [], launches: [LaunchFacts(time: "2026-12-03T14:50:01", kind: "foreground", phase: "active", minutes: 60, footprintMb: 300, current: true)],
            exits: [ExitCount(side: "back", kind: "crash", count: 1)], logLines: ["2026-12-03T14:59:40 private=412"],
            crash: "Exception Type: EXC_BAD_ACCESS", needles: ScrubNeedles(servers: [], users: [], packageName: "app.winters.octo"),
            leftOut: leftOut)
    }

    /// Red when a heading line is not the one the table lists.
    @Test func everyHeadingIsTheTablesLine() {
        #expect(DetailsHeading.allCases.count == 7)
        #expect(DetailsHeading.lines.contains("Last crash (raw):"))
        #expect(DetailsHeading.lines.contains("Memory log (newest last):"))
        #expect(DetailsHeading.lines.count == 7)
    }

    /// Red when a heading-shaped line of a built text is outside the heading set.
    @Test func everyHeadingShapedLineOfABuiltTextIsAHeading() {
        let shaped = DetailsHeading.shaped(BugDetails.text(input()))
        #expect(!shaped.isEmpty)
        for line in shaped { #expect(DetailsHeading.lines.contains(line), "\(line)") }
    }

    /// Red when the shaped-line rule drifts from line 1 and the lines after a blank.
    @Test func shapedLinesAreLineOneAndLinesAfterABlank() {
        #expect(DetailsHeading.shaped("A:\nb:\n\nC:\nd") == ["A:", "C:"])
        #expect(DetailsHeading.shaped("x\ny:").isEmpty)
    }

    /// Red when a section left out still writes its heading or line, or drops another.
    @Test func aSectionLeftOutIsNotWrittenItsHeadingIncluded() {
        let sections: [(BugDetailsSection, String)] = [
            (.upTime, "Up for"), (.memoryNow, "Memory now:"), (.settings, "Settings:"), (.launches, DetailsHeading.launches.line),
            (.exits, DetailsHeading.exits.line), (.memoryLog, DetailsHeading.memoryLog.line), (.crash, DetailsHeading.lastCrash.line),
        ]
        let whole = BugDetails.text(input())
        for (_, words) in sections { #expect(whole.contains(words), "\(words)") }
        for (section, words) in sections {
            let out = BugDetails.text(input([section]))
            #expect(!out.contains(words), "\(section) left out still writes \(words)")
            for (other, otherWords) in sections where other != section { #expect(out.contains(otherWords), "\(other) missing without \(section)") }
        }
    }

    /// Red when a builder writes a heading as a string literal instead of through the enum.
    @Test func theBuilderWritesAHeadingOnlyThroughTheEnum() throws {
        var root = try BugDetailsFiles.url("scrub-cases.txt")
        for _ in 0..<7 { root.deleteLastPathComponent() }
        let source = try String(contentsOf: root.appendingPathComponent("ios/Sources/OctoKit/Diagnostics/BugDetails.swift"), encoding: .utf8)
        for heading in DetailsHeading.lines { #expect(!source.contains("\"\(heading)\""), "\(heading)") }
    }
}

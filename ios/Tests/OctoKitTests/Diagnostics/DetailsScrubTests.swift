import Foundation
import Testing
@testable import OctoKit

@Suite struct DetailsScrubTests {
    /// The first block of scrub-cases.txt: the known values every case uses.
    private func needles(_ block: [String]) throws -> ScrubNeedles {
        var servers: [String] = []
        var users: [String] = []
        var packageName: String?
        for line in block {
            switch line.components(separatedBy: ": ").first ?? "" {
            case "server": servers.append(try BugDetailsFiles.value(line, "server"))
            case "user": users.append(try BugDetailsFiles.value(line, "user"))
            case "package": packageName = try BugDetailsFiles.value(line, "package")
            default: throw BugDetailsFiles.Problem(description: "unknown needle line: \(line)")
            }
        }
        return ScrubNeedles(servers: servers, users: users, packageName: try BugDetailsFiles.need(packageName, "package"))
    }

    /// Red when any scrub step differs from the Android scrub's for a shared case.
    @Test func everySharedCaseScrubsAsWritten() throws {
        let blocks = try BugDetailsFiles.blocks("scrub-cases.txt")
        let needles = try needles(try #require(blocks.first))
        let cases = Array(blocks.dropFirst())
        #expect(cases.count >= 30, "cases: \(cases.count)")
        var failures: [String] = []
        for scrubCase in cases {
            #expect(scrubCase.count == 2, "a case is two lines: \(scrubCase)")
            guard scrubCase.count == 2 else { continue }
            let input = try BugDetailsFiles.value(scrubCase[0], "in")
            let expected = try BugDetailsFiles.value(scrubCase[1], "out")
            let actual = DetailsScrub.line(input, needles: needles)
            if actual != expected { failures.append("in: \(input)\n  want: \(expected)\n  got:  \(actual)") }
        }
        #expect(failures.isEmpty, "\(failures.joined(separator: "\n"))")
    }

    /// Red when a user name goes without known values, as the fixed sections run.
    @Test func noNeedlesLeaveKnownValuesAlone() {
        #expect(DetailsScrub.line("signed in as brandon_w", needles: nil) == "signed in as brandon_w")
        #expect(DetailsScrub.line("https://music.example.com/x as brandon_w", needles: nil) == "<address> as brandon_w")
    }

    /// Red when a known value equal to a mark's word breaks the mark.
    @Test func aKnownValueEqualToAMarkWordLeavesTheMarkAlone() {
        let needles = ScrubNeedles(servers: [], users: ["email"], packageName: "app.winters.octo")
        #expect(DetailsScrub.line("mail name@example.com and email", needles: needles) == "mail <email> and <user>")
    }

    /// Red when a changed set of known values waits past the next line.
    @Test func newNeedlesAreUsedAtOnce() {
        let first = ScrubNeedles(servers: ["music.example.com"], users: [], packageName: "app.winters.octo")
        let second = ScrubNeedles(servers: ["den.example.net"], users: [], packageName: "app.winters.octo")
        #expect(DetailsScrub.line("host music.example.com", needles: first) == "host <server>")
        #expect(DetailsScrub.line("host music.example.com", needles: second) == "host music.example.com")
        #expect(DetailsScrub.line("host den.example.net", needles: second) == "host <server>")
    }

    /// Red when the regex engine's own reading of \s and . takes the place of the Android scrub's
    /// at a no-break space and a form feed.
    @Test func onlyAsciiSpacesEndAnAddressAndAFormFeedStaysInAPath() {
        let noBreak = String(Character(Unicode.Scalar(0x00A0)!))
        let formFeed = String(Character(Unicode.Scalar(0x000C)!))
        #expect(DetailsScrub.line("https://music.example.com/a" + noBreak + "b next", needles: nil) == "<address> next")
        #expect(DetailsScrub.line("/var/mobile/a" + formFeed + "b", needles: nil) == "<path>")
    }
}

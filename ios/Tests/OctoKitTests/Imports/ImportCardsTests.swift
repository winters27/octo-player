import Foundation
import Testing
@testable import OctoKit

/// The cards at the top of Bring your music: Keep copies here in every case, Play them now, and
/// the result of an import, which never promises a song is ready to play.
@Suite struct ImportCardsTests {
    let member = ImportFamily(owner: "Sam", addToLibrary: .request)

    func overview(_ totals: ImportTotals, perHour: Int = 20, state: String = "running", lists: [ImportListSummary]? = nil,
                  approval: ImportApproval? = nil) -> ImportOverview {
        ImportOverview(lists: lists ?? [ImportListSummary(id: "a", name: "Gym", total: 5_661, have: 88, missing: 5_573, streamWithoutDownloading: true)],
                       trickle: TrickleStatus(state: state, perHour: perHour), approval: approval, totals: totals)
    }

    func card(_ overview: ImportOverview, mode: OutsideMusic = .streamAndSave, family: ImportFamily? = nil,
              _ locale: OctoLocale = .en) -> KeepCard? {
        OctoStrings.$taskLocale.withValue(locale) { keepCard(overview, mode: mode, family: family, streams: true) }
    }

    func english<T>(_ body: () throws -> T) rethrows -> T {
        try OctoStrings.$taskLocale.withValue(.en, operation: body)
    }

    @Test func readyShowsWhereCopiesGoHowLongAndKeepAll() throws {
        let own = try #require(card(overview(ImportTotals(keepable: 5_533, etaHoursIfAll: 278, spaceUsedBytes: 3_100_000_000,
                                                         spaceLimitBytes: 50_000_000_000, roomFor: 1_900))))
        #expect(own.stage == .ready)
        #expect(own.title == "Keep copies here")
        #expect(own.lines == ["They go into your space (\(formatSize(3_100_000_000, locale: .en)) of \(formatSize(50_000_000_000, locale: .en)) used), which has room for about 1,900 more. Octo stops when it’s full.",
                              "Octo keeps up to 20 an hour, so this takes at least 12 days. You can listen meanwhile."])
        #expect(own.buttons == [KeepButton(.keepAll, "Keep all 5,533"), KeepButton(.pickLists, "Pick lists instead")])
        let shared = try #require(card(overview(ImportTotals(keepable: 3, destination: "shared"))))
        #expect(shared.lines == ["They go into the family library, so everyone in the family can play them."])
        let open = try #require(card(overview(ImportTotals(keepable: 3))))
        #expect(open.lines == ["They go into your space."])
        let russian = try #require(card(overview(ImportTotals(keepable: 5_533)), .ru))
        #expect(russian.buttons.first?.label == "Хранить все (5\u{00A0}533)")
    }

    @Test func progressSaysWhatIsLeftAndOffersStopAndPause() throws {
        let running = try #require(card(overview(ImportTotals(saving: 40, keepable: 10, etaHoursLeft: 30))))
        #expect(running.stage == .progress)
        #expect(running.lines == ["40 still to keep · at least 30 hours left"])
        #expect(running.buttons.map(\.action) == [.pause, .stop])
        let paused = try #require(card(overview(ImportTotals(saving: 40, etaHoursLeft: 30), state: "paused")))
        #expect(paused.lines == ["40 still to keep"])
        #expect(paused.buttons.map(\.action) == [.resume, .stop])
    }

    @Test func aMemberAsksTheApproverOnceAndSeesWhenTheyAsked() throws {
        let asking = try #require(card(overview(ImportTotals(keepable: 8), approval: ImportApproval(needed: true, by: "Sam")), family: member))
        #expect(asking.stage == .approval)
        #expect(asking.lines == ["Sam approves keeping copies first. Ask, and Octo starts as soon as they say yes."])
        #expect(asking.buttons == [KeepButton(.ask, "Ask Sam")])
        let asked = try #require(card(overview(ImportTotals(keepable: 8), approval: ImportApproval(needed: true, by: "Sam", askedUtc: "2026-12-16T10:00:00Z")),
                                      family: member))
        #expect(asked.stage == .asked)
        let day = formatDay(Date(timeIntervalSince1970: Double(epochMs("2026-12-16T10:00:00Z") ?? 0) / 1_000), locale: .en)
        #expect(asked.lines == ["Asked Sam on \(day). Octo starts once they say yes."])
        #expect(asked.buttons.map(\.action) == [.stop])
        let nobody = try #require(card(overview(ImportTotals(keepable: 8), approval: ImportApproval(needed: true)), family: member))
        #expect(nobody.buttons.first?.label == english { OctoStrings.t("imports.keep.ask_unnamed") })
    }

    @Test func doneCountsWhatIsHereAndWhatHasNoCopy() throws {
        let keeping = [ImportListSummary(id: "a", total: 100, have: 88, notFound: 12, getMissing: true)]
        let some = try #require(card(overview(ImportTotals(onServer: 88, noCopy: 12), lists: keeping)))
        #expect(some.stage == .done)
        #expect(some.lines == ["Done: 88 on this server, 12 with no copy found."])
        #expect(some.buttons.isEmpty)
        let all = try #require(card(overview(ImportTotals(onServer: 100), lists: keeping)))
        #expect(all.lines == ["Done: 100 on this server."])
        #expect(card(overview(ImportTotals(onServer: 100))) == nil)
    }

    @Test func keepingOffAndAFullSpaceSaySoWithNoButton() throws {
        let off = try #require(card(overview(ImportTotals(keepable: 8), perHour: 0), family: member))
        #expect(off.stage == .off)
        #expect(off.lines == ["Keeping copies is off on this server, so songs play from the web only.", "Ask Sam to turn it on."])
        #expect(off.buttons.isEmpty)
        let ownerHere = try #require(card(overview(ImportTotals(keepable: 8), perHour: 0)))
        #expect(ownerHere.lines == ["Keeping copies is off on this server, so songs play from the web only."])
        let kid = try #require(card(overview(ImportTotals(keepable: 8), perHour: 0), family: ImportFamily(cleanOnly: true, owner: "Sam")))
        #expect(kid.lines.first == "Keeping copies is off on this server.")
        let full = try #require(card(overview(ImportTotals(keepable: 8, spaceUsedBytes: 50_000_000_000, spaceLimitBytes: 50_000_000_000)), family: member))
        #expect(full.stage == .full)
        let size = formatSize(50_000_000_000, locale: .en)
        #expect(full.lines == ["Your space is full (\(size) of \(size)). Ask Sam for more room."])
        #expect(full.buttons.isEmpty)
    }

    @Test func whereTheCardStaysAway() {
        let some = overview(ImportTotals(keepable: 8))
        #expect(card(some, mode: .off)?.lines == ["Songs found online are off on this server."])
        #expect(card(some, family: ImportFamily(addToLibrary: .saveOnly)) == nil)
        #expect(keepCard(some, mode: .streamAndSave, family: nil, streams: false) == nil)
        #expect(keepCard(ImportOverview(), mode: .streamAndSave, family: nil, streams: true) == nil)
        let streamOnly = card(some, mode: .streamOnly)
        #expect(streamOnly?.stage == .streamOnly)
        #expect(streamOnly?.lines == ["This server plays songs from the web and doesn’t keep copies."])
        #expect(card(some, mode: .streamOnly, family: ImportFamily(cleanOnly: true)) == nil)
    }

    @Test func playThemNowShowsForListsThatDoNotPlayFromTheWebYet() throws {
        let old = ImportOverview(lists: [ImportListSummary(id: "a", total: 5_661, have: 88, missing: 5_573)], totals: ImportTotals(waiting: 5_573))
        let shown = try #require(english { webCard(old, mode: .streamAndSave, family: nil, streams: true) })
        #expect(shown.title == "5,573 songs aren’t on this server yet")
        #expect(shown.button == "Play them now")
        #expect(english { webCard(old, mode: .streamAndSave, family: ImportFamily(cleanOnly: true), streams: true) } == nil)
        #expect(english { webCard(old, mode: .off, family: nil, streams: true) } == nil)
        #expect(english { webCard(old, mode: .streamAndSave, family: nil, streams: false) } == nil)
        let streaming = ImportOverview(lists: [ImportListSummary(id: "a", total: 10, missing: 4, streamWithoutDownloading: true)], totals: ImportTotals(waiting: 0))
        #expect(english { webCard(streaming, mode: .streamAndSave, family: nil, streams: true) } == nil)
    }

    @Test func theResultSaysSongsAreInNeverReadyToPlay() throws {
        let lists = [ImportListSummary(id: "a", name: "Liked", total: 5_000, have: 80, missing: 4_920, streamWithoutDownloading: true, streamingPlaylistId: "oia"),
                     ImportListSummary(id: "b", name: "Gym", total: 661, have: 8, missing: 653, streamWithoutDownloading: true, streamingPlaylistId: "oib"),
                     ImportListSummary(id: "c", name: "Old", total: 50, have: 50)]
        let sent = ImportSent(words: ServerWords("Added 2 lists, 5,661 songs.", language: "en"), listIds: ["a", "b"])
        let result = english { importResult(sent, overview: ImportOverview(lists: lists), mode: .streamAndSave, family: nil, streams: true) }
        #expect(result.title == "Your 5,661 songs are in")
        #expect(result.line == "88 are on this server. The other 5,573 play from the web when you press play, at lower quality, until a copy is kept.")
        #expect(result.playList?.id == "a")
        #expect(result.notice == nil)
        #expect(!result.title.lowercased().contains("ready"))
        let russian = OctoStrings.$taskLocale.withValue(.ru) { importResult(sent, overview: ImportOverview(lists: lists), mode: .streamAndSave, family: nil, streams: true) }
        #expect(russian.title == "Ваш 5\u{00A0}661 трек уже здесь")
        let kid = english { importResult(sent, overview: ImportOverview(lists: lists), mode: .streamAndSave, family: ImportFamily(cleanOnly: true), streams: true) }
        #expect(kid.title == "Added 2 lists, 5,661 songs.")
        #expect(kid.playList == nil)
        OctoStrings.$taskLocale.withValue(.ru) {
            let oldServer = importResult(sent, overview: ImportOverview(lists: lists), mode: .streamAndSave, family: nil, streams: false)
            #expect(oldServer.title == OctoStrings.t("imports.sent"))
        }
        let waiting = english { importResult(sent, overview: ImportOverview(lists: lists, approval: ImportApproval(needed: true, by: "Sam")), mode: .streamAndSave,
                                   family: member, streams: true) }
        #expect(waiting.notice == "Your lists are in and play from the web now. Sam approves keeping copies.")
    }
}

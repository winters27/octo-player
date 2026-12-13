import Foundation
import Testing
@testable import OctoKit

/// An artist's albums filling in while their page is open: the same cases as the Kotlin ArtistAlbumsTest.
@Suite struct ArtistAlbumsTests {
    private struct Card: Equatable {
        let id: String
        let name: String

        init(_ id: String, _ name: String? = nil) {
            self.id = id
            self.name = name ?? id
        }
    }

    private typealias Shelf = (group: String, items: [Card])

    private struct Answer {
        let albums: Int
        let more: Bool
    }

    private func shelf(_ group: String, _ ids: String...) -> Shelf { (group, ids.map { Card($0) }) }

    private func text(_ shelves: [Shelf]) -> [String] { shelves.map { "\($0.group): \($0.items.map(\.id).joined(separator: " "))" } }

    private func join(_ shown: [Shelf], _ fresh: [Shelf], _ seen: ShelvesSeen<String>, mayJoinAbove: Int = 0) -> [Shelf] {
        joinShelves(shown: shown, fresh: fresh, seen: seen, id: \.id, name: \.name, mayJoinAbove: mayJoinAbove)
    }

    private func follow(more: Bool, _ answers: [Answer?]) async -> (waits: [Duration], shown: [Int]) {
        var left = answers
        var waits: [Duration] = []
        var shown: [Int] = []
        await followAlbums(Answer(albums: 1, more: more), moreComing: { $0.more }, wait: { waits.append($0) },
                           ask: { left.isEmpty ? Answer(albums: 1, more: true) : left.removeFirst() },
                           show: { shown.append($0.albums) })
        return (waits, shown)
    }

    @Test func theMarkIsReadAndMissingMeansTheListIsWhole() throws {
        func artist(_ more: String) throws -> Artist {
            try SubsonicClient.decode(Data(FakeServer.okBody(#""artist":{"id":"a","name":"A"\#(more)}"#).utf8), key: "artist")
        }
        #expect(try artist(#","octoAlbumsPending":true"#).octoAlbumsPending)
        #expect(try !artist("").octoAlbumsPending)
    }

    @Test func itAsksAgainUntilTheListIsWhole() async {
        let seen = await follow(more: true, [Answer(albums: 1, more: true), Answer(albums: 5, more: true), Answer(albums: 9, more: false)])
        #expect(seen.waits == [.milliseconds(1_500), .milliseconds(3_000), .milliseconds(4_500)])
        #expect(seen.shown == [1, 5, 9])
    }

    @Test func itAsksEightTimesAtMostAndNeverWithoutTheMark() async {
        #expect(await follow(more: true, []).waits.count == 8)
        #expect(await follow(more: false, []).waits.isEmpty)
    }

    @Test func noAnswerEndsTheAskingAndKeepsTheFirstList() async {
        let seen = await follow(more: true, [nil, Answer(albums: 9, more: false)])
        #expect(seen.waits.count == 1)
        #expect(seen.shown.isEmpty)
    }

    @Test func aPageThatClosesAsksNothing() async {
        var asks = 0
        await followAlbums(true, moreComing: { $0 }, wait: { _ in throw CancellationError() }, ask: { asks += 1; return true }, show: { _ in })
        #expect(asks == 0)
    }

    @Test func cardsOnScreenStayWhereTheyAreAndTheRestFollowInOrder() {
        let shown = [shelf("Albums", "a", "b", "c", "d")]
        let fresh = [shelf("Albums", "new", "a", "b", "mid", "c", "d", "old")]
        let joined = join(shown, fresh, ShelvesSeen(cards: ["Albums": 0..<2]))
        #expect(text(joined) == ["Albums: a b new mid c d old"])
        #expect(text(join(joined, fresh, ShelvesSeen())) == text(fresh))
    }

    @Test func scrollingOnPutsTheNewCardsWhereTheyBelong() {
        let fresh = [shelf("Albums", "new", "a", "b", "mid", "c", "d", "old")]
        let joined = [shelf("Albums", "a", "b", "new", "mid", "c", "d", "old")]
        #expect(text(join(joined, fresh, ShelvesSeen(cards: ["Albums": 4..<6], after: true))) == text(fresh))
        let middle = join([shelf("Albums", "a", "b", "c", "d")], fresh, ShelvesSeen(cards: ["Albums": 2..<4]))
        #expect(text(middle) == ["Albums: new a c d b mid old"])
        #expect(text(join(middle, fresh, ShelvesSeen(cards: ["Albums": 0..<2]))) == text(fresh))
    }

    @Test func aShelfWithSomethingOnScreenUnderItWaits() {
        let shown = [shelf("Albums", "a"), shelf("Live", "l")]
        let fresh = [shelf("Albums", "a", "b"), shelf("Singles", "s"), shelf("Live", "l", "m")]
        #expect(text(join(shown, fresh, ShelvesSeen(cards: ["Albums": 0..<1, "Live": 0..<1]))) == ["Albums: a", "Live: l m"])
        #expect(text(join(shown, fresh, ShelvesSeen(after: true))) == text(shown), "above the screen, they wait on the iPhone")
        #expect(text(join(shown, fresh, ShelvesSeen(cards: ["Albums": 0..<1, "Live": 0..<1], after: true, scrolls: false))) == text(fresh))
        #expect(text(join(shown, fresh, ShelvesSeen(before: false, after: true), mayJoinAbove: 3)) == text(fresh))
    }

    @Test func anotherEditionTakesThePlaceOfTheOneItReplaced() {
        let shown: [Shelf] = [("Albums", [Card("1", "At Folsom Prison"), Card("2"), Card("3", "Gone")])]
        let fresh: [Shelf] = [("Albums", [Card("9", "New"), Card("8", "At Folsom prison"), Card("2")])]
        #expect(text(join(shown, fresh, ShelvesSeen(cards: ["Albums": 0..<3]))) == ["Albums: 8 2 3 9"])
    }

    @Test func aGridSaysItsLastCardOnScreen() {
        func sight(_ top: Double, cards: Int = 10) -> ShelfSight {
            let rows = Double((cards + 1) / 2)
            return ShelfSight(top: top, bottom: top + rows * 200 + (rows - 1) * 20, screen: 0...800, cards: cards, columns: 2, spacing: 20, titleRoom: 60)
        }
        #expect(sight(900) == .below)
        #expect(sight(860) == .below)
        #expect(sight(850) == .seen(0..<0), "its title is on screen")
        #expect(sight(790) == .seen(0..<4))
        #expect(sight(300) == .seen(0..<8))
        #expect(sight(-400) == .seen(0..<10))
        #expect(sight(-700) == .seen(4..<10))
        #expect(sight(-1_080) == .above)
        #expect(sight(700, cards: 1) == .seen(0..<1))
    }

    /// Red when a page asks while it is covered or the app is in the background, keeps a list still coming as the whole
    /// one, or asks another server.
    @Test func thePagesFollowOnlyInFrontAndKeepOnlyWholeLists() throws {
        let follow = try SourceText.read("Octo/Discovery/AlbumsFollow.swift")
        #expect(follow.contains("open: awake && scenePhase != .background && answer.map(moreComing) == true"))
        let extras = try SourceText.read("Octo/Discovery/ArtistExtras.swift")
        #expect(extras.contains("if let kept, !kept.moreComing { return kept }"))
        #expect(extras.contains("if let last, last.server != server { return nil }"))
        for page in ["Octo/Screens/AlbumView.swift", "Octo/Discovery/OnlinePages.swift"] {
            #expect(try SourceText.read(page).contains("AlbumsFollow(answer: "), "\(page)")
        }
    }
}

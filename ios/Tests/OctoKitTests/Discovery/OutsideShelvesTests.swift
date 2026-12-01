import Foundation
import Testing
@testable import OctoKit

/// A library artist's releases outside the library, as their page lists them: read from the server's getArtist,
/// on shelves by kind, newest first, and kept across a missing answer only on the same server.
@Suite struct OutsideShelvesTests {
    private func artist(_ albums: String) throws -> Artist {
        try SubsonicClient.decode(Data(FakeServer.okBody(#""artist":{"id":"ar1","name":"Charli xcx","album":[\#(albums)]}"#).utf8), key: "artist")
    }

    @Test func outsideReleasesGoOnTheirShelvesNewestFirst() throws {
        let found = try artist(#"{"id":"lib","name":"Owned","isExternal":false,"releaseTypes":["album"],"year":2020},"#
            + #"{"id":"x1","name":"Brat","isExternal":true,"releaseTypes":["Album"],"year":2019,"ownedCount":2},"#
            + #"{"id":"x2","name":"Boys","isExternal":true,"releaseTypes":["Single"],"year":2024},"#
            + #"{"id":"x3","name":"Vroom Vroom","isExternal":true,"releaseTypes":"EP","year":2021}"#)
        let shelves = outsideAlbumShelves(found.album, sourceId: "server:music.example")
        #expect(shelves.map(\.group) == [.albums, .singlesAndEps])
        #expect(shelves[0].items.map(\.id) == ["x1"])
        #expect(shelves[0].items[0].ownedCount == 2)
        #expect(shelves[1].items.map(\.id) == ["x2", "x3"])
        #expect(outsideShelfTitle(.albums) == "Albums not in your library")
    }

    @Test func aServerThatMarksNothingOutsideHasNoShelves() throws {
        let found = try artist(#"{"id":"a","name":"One"},{"id":"b","name":"Two"}"#)
        #expect(outsideAlbumShelves(found.album, sourceId: "server:music.example").isEmpty)
    }

    /// The same data as the Kotlin test: newest first, no year last, a year's releases by title, then as given.
    @Test func newestFirstBreaksTiesByTitleThenOrder() {
        let items: [(id: String, title: String, year: Int?)] =
            [("c", "c", 2020), ("b", "b", nil), ("a", "a", 2020), ("d", "d", 2024), ("a2", "a", 2020)]
        #expect(newestFirst(items, year: \.year, name: \.title).map(\.id) == ["d", "a", "a2", "c", "b"])
    }

    private let shelf: [(group: ReleaseGroup, items: [OnlineAlbum])] = [(.albums, [])]

    @Test func anAnswerReplacesTheShelvesAndAMissingOneKeepsThemOnTheSameServer() {
        let shown: OutsideShelves = ("s1", shelf)
        #expect(outsideShown(current: nil, answer: ("s1", shelf), server: "s1")?.server == "s1")
        #expect(outsideShown(current: shown, answer: ("s1", []), server: "s1")?.shelves.isEmpty == true)
        #expect(outsideShown(current: shown, answer: nil, server: "s1")?.shelves.count == 1)
        #expect(outsideShown(current: shown, answer: nil, server: "s2") == nil, "another server's albums never stand in")
        #expect(outsideShown(current: shown, answer: nil, server: nil) == nil, "signed out")
        #expect(outsideShown(current: nil, answer: ("s1", shelf), server: "s2") == nil, "an answer from the server left behind")
        #expect(outsideShown(current: shown, answer: ("s1", shelf), server: nil) == nil, "an answer that lands after signing out")
    }
}

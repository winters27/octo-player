import Foundation
import Testing

/// What the catalog and a server last agreed on is read and written only through the catalog: the
/// app keeps none of it in UserDefaults but the waiting plays, the chosen music folder and the
/// synced ratings an older build reads. These read the app's sources (ios/Sources/Octo).
@Suite struct SyncMarksSourceTests {
    struct Missing: Error, CustomStringConvertible {
        let what: String
        var description: String { "\(what) not found" }
    }

    private static func appFiles() throws -> [ServerCallSourceTests.Source] {
        try ServerCallSourceTests.sources().filter { $0.path.hasPrefix("Octo/") }
    }

    private static func text(_ path: String) throws -> String {
        guard let file = try appFiles().first(where: { $0.path == path }) else { throw Missing(what: path) }
        return file.text
    }

    /// The text from `start` to the brace that closes the first block after it.
    private static func block(_ text: String, from start: String) throws -> String {
        guard let begin = text.range(of: start), let open = text[begin.upperBound...].firstIndex(of: "{") else {
            throw Missing(what: start)
        }
        var depth = 0
        var index = open
        while index < text.endIndex {
            if text[index] == "{" { depth += 1 }
            if text[index] == "}" {
                depth -= 1
                if depth == 0 { return String(text[begin.lowerBound...index]) }
            }
            index = text.index(after: index)
        }
        throw Missing(what: "the end of \(start)")
    }

    // Red when an app file keeps the favorites' agreement in UserDefaults.
    @Test func noAppFileKeepsTheFavoritesAgreementInUserDefaults() throws {
        for file in try Self.appFiles() where file.path != "Octo/App/LegacyMarksReader.swift" {
            #expect(!file.text.contains(#"Prefs("favourite_stars")"#), "\(file.path)")
        }
        let favorites = try Self.text("Octo/Data/FavoriteSync.swift")
        #expect(!favorites.contains("Prefs("))
        #expect(favorites.contains("updateMark("))
    }

    // Red when the listening store keeps the synced stars, ratings or sent plays in UserDefaults.
    @Test func theListeningStoreKeepsOnlyTheWaitingPlays() throws {
        for file in try Self.appFiles() where file.text.contains(#"Prefs("listening")"#) {
            #expect(file.path == "Octo/Data/ListeningSync.swift", "\(file.path)")
        }
        let listening = try Self.text("Octo/Data/ListeningSync.swift")
        for line in listening.components(separatedBy: "\n") where line.contains("prefs.") {
            #expect(line.contains(#""pending_plays""#) || line.contains("prefs.forgetAccount("), "\(line)")
        }
        let store = try Self.block(listening, from: "struct ListeningStore {")
        #expect(!store.contains("await"), "the waiting list's reads and writes stay in one main-actor turn")
        #expect(listening.contains("updateMark("))
        #expect(listening.contains("addSentPlay("))
    }

    // Red when server sync keeps a copy record in UserDefaults.
    @Test func serverSyncKeepsOnlyTheMusicFolderInUserDefaults() throws {
        for file in try Self.appFiles() where file.text.contains(#"Prefs("server_sync")"#) {
            #expect(file.path == "Octo/Data/ServerSync.swift", "\(file.path)")
        }
        let sync = try Self.text("Octo/Data/ServerSync.swift")
        for line in sync.components(separatedBy: "\n") where line.contains("prefs.") {
            #expect(line.contains(#""music_folder""#), "\(line)")
        }
        #expect(sync.contains("updateMark("))
    }

    // Red when the library keeps its own copy of the sent plays instead of reading them with the plays.
    @Test func theSentPlaysAreReadWithThePlays() throws {
        let library = try Self.text("Octo/Data/Library.swift")
        #expect(!library.contains("var sentPlays"))
        #expect(!library.contains("static func open("))
        for start in ["func playedTracks() async", "func mostPlayed(_ range: HistoryRange"] {
            let body = try Self.block(library, from: start)
            let read = try #require(body.range(of: "await read("))
            let sent = try #require(body.range(of: "store.sentPlays(owner:"))
            #expect(read.lowerBound < sent.lowerBound, "\(start) reads the sent plays inside its read")
        }
        for file in try Self.appFiles() {
            #expect(!file.text.contains("refreshSent"), "\(file.path)")
            #expect(!file.text.contains("setFolderAside"), "\(file.path)")
            #expect(!file.text.contains("listening.played("), "\(file.path)")
        }
    }

    // Red when the legacy reader is missing or reads keys by names of its own instead of the catalog's.
    @Test func theLegacyReaderGoesByTheCatalogsNames() throws {
        let reader = try Self.text("Octo/App/LegacyMarksReader.swift")
        for name in ["legacyMarkKey(", "ratingsHandedIn(", "legacyKeysToRemove(", "ratingsMirrorCompanion"] {
            #expect(reader.contains(name), "\(name)")
        }
        let settle = try Self.block(reader, from: "static func settle(after opened: OpenedCatalog, read: LegacyMarks)")
        let removal = try #require(settle.range(of: "legacyKeysToRemove("))
        let companion = try #require(settle.range(of: "companionKey(mark.owner)"))
        #expect(removal.lowerBound < companion.lowerBound, "the companion is set after the removal")
        #expect(settle.contains("startedOver: opened.told"))
    }

    // Red when the play is written in one task and sent from another, or the server is read after the
    // play's write.
    @Test func aPlayIsWrittenThenSentForTheServerReadFirst() throws {
        let stores = try Self.text("Octo/Data/Stores.swift")
        let record = try Self.block(stores, from: "func record(")
        let inUse = try #require(record.range(of: "listening.serverInUse"))
        let noting = try #require(record.range(of: "listening.noting(for:"))
        #expect(inUse.lowerBound < noting.lowerBound)
        if let task = record.range(of: "Task {") { #expect(inUse.lowerBound < task.lowerBound) }
        let work = try Self.block(record, from: "listening.noting(for:")
        let add = try #require(work.range(of: "addPlay("))
        let send = try #require(work.range(of: "listening.note(server:"))
        #expect(add.lowerBound < send.lowerBound)
        #expect(!work.contains("Task {"))
        let listening = try Self.text("Octo/Data/ListeningSync.swift")
        #expect(!listening.contains("func played("))
        let note = try Self.block(listening, from: "func note(server: ServerInUse?, trackId: String, startedAt: Int64) async")
        #expect(!note.contains("Task {"))
    }

    // Red when the automatic copy or the phone's music scan starts before the first active, or the
    // switch's forget calls do not wait for the catalog.
    @Test func automaticWorkWaitsForTheFirstActiveAndForgetsWaitForTheCatalog() throws {
        let data = try Self.text("Octo/Data/DataServices.swift")
        for line in data.components(separatedBy: "\n") where line.contains("device.start()") || line.contains("tellStartedOver()") {
            #expect(line.contains("whenFirstActive") || line.contains("private func tellStartedOver()"), "\(line)")
        }
        #expect(!data.contains("Library.open("))
        let sync = try Self.text("Octo/Data/ServerSync.swift")
        let arrived = try Self.block(sync, from: "private func arrived(")
        #expect(arrived.contains("if origin != .auto {\n            syncNow(origin: origin)"))
        let gated = try Self.block(arrived, from: "activity.whenFirstActive")
        #expect(gated.contains("self.syncNow(origin: .auto)"))
        #expect(arrived.components(separatedBy: "syncNow(").count == 3, "one copy at once, one gated")
        let switcher = try Self.text("Octo/Data/ServerSwitch.swift")
        #expect(switcher.contains("await listening.forget(id)"))
        #expect(switcher.contains("await favorites.forget(id)"))
        #expect(!switcher.contains("listening.store"))
    }

    // Red when the background transfer's events are not handed back, or handed back before the
    // delivered work.
    @Test func theTransfersEventsAreHandedBackAfterTheDeliveredWork() throws {
        let offline = try Self.text("Octo/Data/OfflineDownloads.swift")
        let events = try Self.block(offline, from: "func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession)")
        #expect(events.contains("await owner.eventsDelivered()"))
        let delivered = try Self.block(offline, from: "fileprivate func eventsDelivered() async")
        let wait = try #require(delivered.range(of: "await deliveries.noted()"))
        let finish = try #require(delivered.range(of: "Launch.shared.finishDownloadEvents()"))
        #expect(wait.lowerBound < finish.lowerBound)
        let finished = try Self.block(offline, from: "fileprivate func finished(")
        let work = try Self.block(finished, from: "deliveries.note(for:")
        #expect(work.contains("await arrive(job)"))
        // The next pump and a failure's handling run in tasks of their own, so the system is not
        // kept waiting on the network or a retry.
        for line in work.components(separatedBy: "\n") where line.contains("pump()") || line.contains("afterFailure(") {
            #expect(line.contains("Task {"), "\(line)")
        }
        #expect(offline.contains("sweepSetAside(catalogPath:"))
    }
}

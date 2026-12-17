import Foundation
import Testing
@testable import OctoKit

/// Octo's imports as the apps call them: the overview, one list, the actions, files and text,
/// and the loopback page that catches Spotify's answer on the device.
@Suite struct ImportsTests {
    let server = FakeServer()
    var client: SubsonicClient { server.client(username: "winters", password: "secret") }

    @Test func readsTheOverview() async throws {
        server.ok(#""imports":{"spotify":{"configured":true,"connected":true,"account":"Brandon","redirectUri":"http://127.0.0.1/callback","octoFinishes":false,"endsUtc":"2027-04-01T00:00:00Z"},"reading":{"busy":true,"step":"Reading your liked songs"},"lists":[{"id":"spotify-liked","name":"Liked Songs","source":"spotifyLiked","total":10,"have":6,"missing":2,"queued":1,"downloading":1,"keepPlaylist":false,"getMissing":true,"canRefresh":true,"newField":1}],"trickle":{"state":"waitingForSoulseek","perHour":20,"queued":1,"current":{"key":"spotify:a","title":"Angel","artist":"Massive Attack","state":"downloading","progress":0.4}},"libraryProblem":null}"#)
        let overview = try await client.imports()
        #expect(server.requests[0].path == "/rest/getImports")
        #expect(overview.spotify.connected)
        #expect(overview.reading.step == "Reading your liked songs")
        let liked = try #require(overview.lists.first)
        #expect(liked.origin == .spotifyLiked)
        #expect(abs(liked.fraction - 0.6) < 0.001)
        #expect(liked.coming == 2)
        #expect(overview.trickle.stage == .waitingForSoulseek)
        #expect(overview.trickle.current?.stage == .downloading)
        #expect(overview.moving)
        #expect(overview.totals == nil)
    }

    @Test func readsVersion3sTotalsListsAndSongIds() async throws {
        server.ok(#""imports":{"lists":[{"id":"oi-1","name":"Gym","source":"file","total":5661,"have":88,"missing":5573,"streamWithoutDownloading":true,"streamingPlaylistId":"oi1"}],"trickle":{"state":"savesOff"},"approval":{"needed":true,"by":"Sam","askedUtc":"2026-12-16T10:00:00Z"},"totals":{"onServer":88,"playsFromWeb":5573,"waiting":0,"saving":40,"keepable":5533,"noCopy":12,"etaHoursIfAll":278,"etaHoursLeft":null,"destination":"shared","spaceUsedBytes":3100000000,"spaceLimitBytes":0,"roomFor":null,"later":1}}"#)
        let overview = try await client.imports()
        let list = try #require(overview.lists.first)
        #expect(list.streamWithoutDownloading)
        #expect(list.streamingPlaylistId == "oi1")
        #expect(overview.trickle.stage == .savesOff)
        #expect(overview.approval == ImportApproval(needed: true, by: "Sam", askedUtc: "2026-12-16T10:00:00Z"))
        #expect(overview.totals == ImportTotals(onServer: 88, playsFromWeb: 5573, saving: 40, keepable: 5533, noCopy: 12, etaHoursIfAll: 278,
                                                destination: "shared", spaceUsedBytes: 3_100_000_000))
        #expect(overview.totals?.shared == true)
        #expect(TrickleStatus(state: "waitingForMusicFolder").stage == .waitingForMusicFolder)
        server.ok(#""import":{"list":{"id":"oi-1","name":"Gym","streamWithoutDownloading":true,"streamingPlaylistId":"oi1"},"tracks":[{"key":"s:1","title":"A","artist":"B","state":"missing","songId":"p-1"},{"key":"s:2","title":"C","artist":"D","state":"have","libraryId":"nd-2","songId":"nd-2"}]}"#)
        let detail = try await client.importList("oi-1")
        #expect(detail.tracks.map(\.songId) == ["p-1", "nd-2"])
    }

    @Test func readsOneListsSongs() async throws {
        server.ok(#""import":{"list":{"id":"file-1","name":"Gym","source":"file"},"tracks":[{"key":"song:a","title":"A","artist":"B","state":"notFound","detail":"No source had it"},{"key":"song:c","title":"C","artist":"D","state":"have","libraryId":"nd-1"},{"key":"song:e","title":"E","artist":"F","state":"brandNew"}]}"#)
        let detail = try await client.importList("file-1")
        #expect(server.requests[0].query["id"] == "file-1")
        #expect(detail.tracks.map(\.stage) == [.notFound, .have, .unknown])
        #expect(detail.tracks[0].stage.askable)
        #expect(!detail.tracks[1].stage.askable)
    }

    @Test func anActionSendsItsParametersAndEverySongKey() async throws {
        server.ok(#""importAction":{"ok":true,"message":"Queued 2 songs.","count":2,"listIds":["a","b"],"etaHours":3}"#)
        let result = try await client.importAction(ImportActions.songs, [("id", "file-1")], keys: ["song:a", "spotify:b"])
        let request = server.requests[0]
        #expect(request.path == "/rest/importAction")
        #expect(request.query["action"] == "songs")
        #expect(request.values("key") == ["song:a", "spotify:b"])
        #expect(result.ok)
        #expect(result.count == 2)
        #expect(result.listIds == ["a", "b"])
        #expect(result.etaHours == 3)
        server.ok(#""importAction":{"ok":false,"message":"Add your Spotify app's Client ID first."}"#)
        let refused = try await client.importAction(ImportActions.connect, [("redirect", "http://127.0.0.1:5000/callback")])
        #expect(!refused.ok)
        #expect(refused.url == nil)
        #expect(refused.listIds.isEmpty)
    }

    @Test func listsAndApprovalReadWhateverTheServerSends() async throws {
        server.ok(#""imports":{"lists":[{"id":"t1","name":"Gym","source":"textList"},{"id":"f1","name":"Road","source":"file"}]}"#)
        #expect(try await client.imports().lists.map(\.origin) == [.unknown, .file])
        server.ok(#""imports":{"lists":[],"approval":{"needed":true,"by":"Sam","later":1}}"#)
        #expect(try await client.imports().approval == ImportApproval(needed: true, by: "Sam"))
        server.ok(#""imports":{"lists":[],"approval":{"needed":true}}"#)
        #expect(try await client.imports().approval == ImportApproval(needed: true, by: nil))
        server.ok(#""imports":{"lists":[],"approval":null}"#)
        #expect(try await client.imports().approval == nil)
    }

    @Test func readsTheServices() async throws {
        server.ok(#""importServices":{"services":[{"id":"spotify","name":"Spotify","exportUrl":"https://www.tunemymusic.com/transfer/spotify-to-file","tile":"Spotify"},{"id":"apple-music","name":"Apple Music","exportUrl":"https://www.tunemymusic.com/transfer/apple-music-to-file","tile":"Apple Music","later":1}],"spotifyConnect":true}"#)
        let services = try await client.importServices()
        #expect(services.spotifyConnect)
        #expect(services.services.map(\.id) == ["spotify", "apple-music"])
        #expect(services.services[1].tile == "Apple Music")
        server.ok(#""other":{}"#)
        #expect(try await client.importServices() == ImportServices())
    }

    @Test func aFileIsSentAsAMultipartPost() async throws {
        server.ok(#""importAction":{"ok":true,"message":"Read 2 lists, 340 songs.","count":2}"#)
        let result = try await client.importFile(name: "My Spotify Library.csv", bytes: Data("Track name,Artist name\nAngel,Massive Attack\n".utf8))
        let request = server.requests[0]
        #expect(request.method == "POST")
        #expect(request.path == "/rest/importFile")
        #expect(request.query["name"] == "My Spotify Library.csv")
        #expect(request.query["u"] == "winters")
        #expect(request.headers["Content-Type"]?.hasPrefix("multipart/form-data") == true)
        #expect(request.text.contains(#"name="file"; filename="My Spotify Library.csv""#))
        #expect(request.text.contains("Content-Type: text/csv"))
        #expect(request.text.contains("Angel,Massive Attack"))
        #expect(result.ok)
        #expect(result.message == "Read 2 lists, 340 songs.")
        #expect(result.words == ServerWords("Read 2 lists, 340 songs.", language: "en"))
    }

    @Test func textIsSentInAFormBody() async throws {
        server.ok(#""importAction":{"ok":true,"message":"Read 1 list, 2 songs."}"#)
        _ = try await client.importText(name: "Pasted list", text: "Massive Attack - Angel\nMGMT - Kids")
        let request = server.requests[0]
        #expect(request.method == "POST")
        #expect(request.query["text"] == nil)
        var form: [String: String] = [:]
        for pair in request.text.split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1).map(String.init)
            form[parts[0]] = parts[1].removingPercentEncoding
        }
        #expect(form["name"] == "Pasted list")
        #expect(form["text"] == "Massive Attack - Angel\nMGMT - Kids")
    }

    @Test func theAnswersLanguageTravelsWithItsWords() async throws {
        server.route { request in
            guard request.endpoint == "importAction" else { return nil }
            return FakeServer.Reply(status: 200, body: Data(FakeServer.okBody(#""importAction":{"ok":true,"message":"Готово."}"#).utf8),
                                    headers: ["Content-Type": "application/json", "Content-Language": "ru-RU"])
        }
        let answer = try await client.importAction(ImportActions.read)
        #expect(answer.words == ServerWords("Готово.", language: "ru"))
        let said = Said.server(answer.words, fallback: "imports.done")
        OctoStrings.$taskLocale.withValue(.ru) { #expect(said.text() == "Готово.") }
        OctoStrings.$taskLocale.withValue(.en) { #expect(said.text() == OctoStrings.t("imports.done")) }
    }

    @Test func anOldServersEnglishIsNeverShownInRussian() async throws {
        server.ok(#""importAction":{"ok":true,"message":"Queued 2 songs."}"#)
        let answer = try await client.importAction(ImportActions.read)
        #expect(answer.language == "en")
        let said = Said.server(answer.words, fallback: "imports.done")
        var overview = ImportOverview()
        overview.libraryProblem = "Navidrome is not reachable."
        let track = ImportTrack(key: "k", title: "A", artist: "B", state: "notFound", detail: "No source had it")
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(said.text() == OctoStrings.t("imports.done"))
            #expect(said.text() != "Queued 2 songs.")
            #expect(overview.libraryProblemLine() == OctoStrings.t("imports.library_problem"))
            #expect(track.detailLine() == nil)
        }
        OctoStrings.$taskLocale.withValue(.en) {
            #expect(said.text() == "Queued 2 songs.")
            #expect(overview.libraryProblemLine() == "Navidrome is not reachable.")
            #expect(track.detailLine() == "No source had it")
        }
    }

    @Test func theFileTypeFollowsTheName() {
        #expect(importFileType("a.CSV") == "text/csv")
        #expect(importFileType("a.txt") == "text/plain")
        #expect(importFileType("export.zip") == "application/zip")
        #expect(importFileType("x.json") == "application/json")
        #expect(importFileType("noending") == "application/octet-stream")
    }

    @Test func onlyAPortlessLoopbackRedirectCanBeCaughtOnTheDevice() {
        #expect(LoopbackRules.usable("http://127.0.0.1/callback")?.path == "/callback")
        #expect(LoopbackRules.usable("http://[::1]/cb")?.path == "/cb")
        #expect(LoopbackRules.usable("http://127.0.0.1")?.path == "/")
        #expect(LoopbackRules.usable("http://127.0.0.1:8888/callback") == nil)
        #expect(LoopbackRules.usable("https://octo.example.com/imports/spotify/callback") == nil)
        #expect(LoopbackRules.usable("http://localhost/callback") == nil)
        #expect(LoopbackRules.usable("not a uri") == nil)
    }

    @Test func theBrowsersReturnIsCaughtAndAnyOtherAddressIsNot() {
        #expect(LoopbackRules.parse("/callback?error=access_denied&state=s1", path: "/callback") == LoopbackAnswer(code: nil, state: "s1", error: "access_denied"))
        #expect(LoopbackRules.parse("/callback?code=AQB%2Fx&state=s1", path: "/callback") == LoopbackAnswer(code: "AQB/x", state: "s1", error: nil))
        #expect(LoopbackRules.parse("/callback", path: "/callback") == nil)
        #expect(LoopbackRules.parse("/other?code=x", path: "/callback") == nil)
        let (answer, page) = LoopbackRules.respond(to: "GET /callback?code=c&state=s HTTP/1.1", path: "/callback")
        #expect(answer?.code == "c")
        #expect(String(decoding: page, as: UTF8.self).contains("go back to Octo"))
        let (none, missing) = LoopbackRules.respond(to: "GET /favicon.ico HTTP/1.1", path: "/callback")
        #expect(none == nil)
        #expect(String(decoding: missing, as: UTF8.self).hasPrefix("HTTP/1.1 404"))
    }
}

/// A catcher for tests that answers as the browser would.
final class FakeCatcher: LoopbackCatcher, @unchecked Sendable {
    let redirectUri = "http://127.0.0.1:5123/callback"
    let answer: LoopbackAnswer?
    init(_ answer: LoopbackAnswer?) { self.answer = answer }
    func await(timeoutMs: Int) async -> LoopbackAnswer? { answer }
    func close() {}
}

final class Opened: @unchecked Sendable {
    private let lock = NSLock()
    private var urls: [String] = []
    func add(_ url: String) { lock.withLock { urls.append(url) } }
    var all: [String] { lock.withLock { urls } }
}

/// A catcher that blocks until closed or cancelled, recording `close()` calls.
final class BlockingCatcher: LoopbackCatcher, @unchecked Sendable {
    let redirectUri = "http://127.0.0.1:5124/callback"
    private let lock = NSLock()
    private var waiter: CheckedContinuation<LoopbackAnswer?, Never>?
    private var startedWaiter: CheckedContinuation<Void, Never>?
    private var started = false
    private var _closedCount = 0
    private var answer: LoopbackAnswer?
    private var finished = false

    var closedCount: Int { lock.withLock { _closedCount } }

    func waitUntilAwaiting() async {
        await withCheckedContinuation { cont in
            let ready: Bool = lock.withLock {
                if started { return true }
                startedWaiter = cont
                return false
            }
            if ready { cont.resume() }
        }
    }

    func resolve(_ value: LoopbackAnswer?) {
        let cont: CheckedContinuation<LoopbackAnswer?, Never>? = lock.withLock {
            answer = value
            finished = true
            let taken = waiter
            waiter = nil
            return taken
        }
        cont?.resume(returning: value)
    }

    func await(timeoutMs: Int) async -> LoopbackAnswer? {
        await withTaskCancellationHandler {
            await withCheckedContinuation { cont in
                let (immediate, notifyStart): ((Bool, LoopbackAnswer?), CheckedContinuation<Void, Never>?) = lock.withLock {
                    started = true
                    let startCont = startedWaiter
                    startedWaiter = nil
                    if finished || Task.isCancelled {
                        return ((true, answer), startCont)
                    }
                    waiter = cont
                    return ((false, nil), startCont)
                }
                notifyStart?.resume()
                if immediate.0 { cont.resume(returning: immediate.1) }
            }
        } onCancel: {
            self.close()
        }
    }

    func close() {
        let cont: CheckedContinuation<LoopbackAnswer?, Never>? = lock.withLock {
            _closedCount += 1
            finished = true
            let taken = waiter
            waiter = nil
            return taken
        }
        cont?.resume(returning: nil)
    }
}

/// What every app says about an import, and the Spotify sign-in they share.
@Suite struct SpotifyImportTests {
    let server = FakeServer()
    var client: SubsonicClient { server.client() }
    @Test func aListSaysWhereItIsFromAndWhatIsOnThisServer() {
        let list = ImportListSummary(source: "spotifyPlaylist", by: "Spotify", total: 10, have: 6, missing: 2, queued: 1, downloading: 1, notFound: 1)
        #expect(list.originLine() == "Spotify · by Spotify")
        #expect(list.countsLine(web: false) == "6 of 10 on this server · 2 not here yet · 2 being kept · 1 no copy found")
        #expect(list.countsLine(web: true) == "6 on this server · 3 play from the web · 2 being kept")
        #expect(ImportListSummary(total: 120, have: 100, done: 20).countsLine(web: true) == "All 120 on this server")
        #expect(ImportListSummary(source: "file").originLine() == "File")
        #expect(trackStateLabel(.done, streaming: false) == "Kept on this server")
        #expect(trackStateLabel(.missing, streaming: true) == "Plays from the web")
        #expect(trackStateLabel(.missing, streaming: false) == "Not on this server yet")
        #expect(ImportListSummary(name: "Road trip").removeLine() == "Octo forgets Road trip. Songs already in your library stay.")
        #expect(ImportListSummary(name: "Road trip", getMissing: true, playlistId: "pl-1").removeLine()
            == "Octo forgets Road trip and stops keeping copies of its songs. Songs already in your library stay, and so does its playlist.")
    }

    @Test func theTrickleSaysWhatItWaitsFor() {
        let utc = TimeZone(identifier: "UTC")!
        let running = TrickleStatus(state: "running", nextUtc: "2026-10-04T14:05:00Z", perHour: 20, queued: 3, done: 2)
        #expect(running.title() == "Waiting for the next turn")
        #expect(running.line(zone: utc) == "Up to 20\u{00A0}songs an hour. Next song at 14:05. 3\u{00A0}waiting, 2\u{00A0}kept.")
        #expect(TrickleStatus(state: "waitingForSoulseek").title() == "Waiting for Soulseek")
        #expect(TrickleStatus(state: "waitingForMusicDatabase").title() == "Waiting for MusicBrainz")
        #expect(TrickleStatus(state: "waitingForMusicDatabase", perHour: 20, queued: 3).line(zone: utc)
            == "It goes on once MusicBrainz is back. Up to 20\u{00A0}songs an hour. 3\u{00A0}waiting.")
        #expect(TrickleStatus(state: "yielding", perHour: 20, queued: 1).line(zone: utc) == "Someone's own downloads come first. Up to 20\u{00A0}songs an hour. 1\u{00A0}waiting.")
        #expect(TrickleStatus(state: "off").line(zone: utc) == "Songs an hour is 0 on the server, so nothing starts.")
        #expect(TrickleStatus(state: "idle").title() == "Nothing to keep")
        #expect(TrickleStatus(state: "waitingForMusicFolder").title() == "Waiting for the music folder")
        #expect(TrickleStatus(state: "waitingForMusicFolder", perHour: 20).line(zone: utc) == "It goes on once the music folder is back. Up to 20\u{00A0}songs an hour.")
        #expect(TrickleStatus(state: "savesOff", perHour: 20, queued: 2).title() == "Waiting: this server doesn't save songs found online.")
        #expect(TrickleStatus(state: "savesOff", perHour: 20, queued: 2).line(zone: utc) == "2\u{00A0}waiting.")
    }

    @Test func theTrickleSaysItWaitsForMornye() {
        let utc = TimeZone(identifier: "UTC")!
        let check = TrickleStatus(state: "waitingForMornyeCheck", perHour: 20, queued: 3)
        #expect(check.stage == .waitingForMornyeCheck)
        #expect(check.title() == "Waiting for Mornye's check")
        #expect(check.line(zone: utc) == "It goes on when Mornye may try its check again, or once it is passed on the dashboard. Up to 20\u{00A0}songs an hour. 3\u{00A0}waiting.")
        let held = TrickleStatus(state: "waitingForMornye", perHour: 20, queued: 3)
        #expect(held.title() == "Waiting for Mornye")
        #expect(held.line(zone: utc) == "It goes on once Mornye can download. Up to 20\u{00A0}songs an hour. 3\u{00A0}waiting.")
    }

    @Test func aStateThisAppDoesNotKnowNeverSaysNothingToKeep() throws {
        #expect(TrickleStatus(state: "somethingNew", queued: 2).title() == "Working on it")
        #expect(TrickleStatus(state: "somethingNew").title() == "Nothing to keep")
        var labeled = TrickleStatus(state: "somethingNew", queued: 2)
        labeled.label = "Tidying up"
        #expect(labeled.title() == "Tidying up")
        OctoStrings.$taskLocale.withValue(.ru) { #expect(labeled.title() == OctoStrings.t("imports.trickle.working")) }
        labeled.label = " \n"
        #expect(labeled.title() == "Working on it")
        let read = try JSONDecoder().decode(TrickleStatus.self, from: Data(#"{"state":"brandNew","label":"Tidying up","downloading":1}"#.utf8))
        #expect(read.stage == .unknown)
        #expect(read.title() == "Tidying up")
        let one = try JSONDecoder().decode(TrickleStatus.self, from: Data(#"{"state":"running","perHour":1,"notFound":1}"#.utf8))
        #expect(one.line(zone: TimeZone(identifier: "UTC")!) == "Up to 1\u{00A0}song an hour. 1\u{00A0}no copy found.")
    }

    @Test func heldRowsLeaveTheHeadingsWordsOut() throws {
        let held = try JSONDecoder().decode(TrickleStatus.self, from: Data(#"{"state":"waitingForMusicDatabase","next":[{"key":"s:3","title":"Roads","artist":"Portishead","state":"queued","detail":"Waiting for MusicBrainz to answer"}]}"#.utf8))
        #expect(held.shownNext.map(\.detail) == [nil])
        let mixed = try JSONDecoder().decode(TrickleStatus.self, from: Data(#"{"state":"running","next":[{"key":"s:3","title":"Roads","artist":"Portishead","state":"queued","detail":"Waiting for MusicBrainz to answer"}]}"#.utf8))
        #expect(mixed.shownNext.map(\.detail) == ["Waiting for MusicBrainz to answer"])
    }

    @Test func theAccountLineSaysWhatToDoFirst() {
        #expect(SpotifyStatus().line().contains("Client ID"))
        #expect(SpotifyStatus(configured: true, connected: true, account: "Brandon").title() == "Connected as Brandon")
        #expect(SpotifyStatus(configured: true, connected: true, endsUtc: "2027-04-01T00:00:00Z").line(zone: TimeZone(identifier: "UTC")!).contains("2027"))
        #expect(SpotifyStatus(configured: true, problem: "Expired").title() == "Sign in again")
    }

    @Test func cancellingSignInToSpotifyThrowsCancellationErrorAndClosesCatcher() async {
        server.ok(#""imports":{"spotify":{"configured":true,"connected":false,"redirectUri":"http://127.0.0.1/callback","octoFinishes":false}}"#)
        server.ok(#""importAction":{"ok":true,"url":"https://accounts.spotify.com/authorize?state=1"}"#)
        let catcher = BlockingCatcher()
        let opened = Opened()
        let task = Task<ImportAnswer, Error> {
            try await signInToSpotify(client, open: { opened.add($0) }, catcher: { _, _ in catcher }, timeoutMs: 60_000)
        }
        await catcher.waitUntilAwaiting()
        task.cancel()
        do {
            _ = try await task.value
            Issue.record("expected CancellationError")
        } catch is CancellationError {
        } catch {
            Issue.record("unexpected error: \(error)")
        }
        #expect(catcher.closedCount >= 1)
        #expect(opened.all == ["https://accounts.spotify.com/authorize?state=1"])
    }

    @Test func theAppCatchesSpotifysAnswerOnTheDeviceAndTheServerFinishes() async throws {
        server.ok(#""imports":{"spotify":{"configured":true,"redirectUri":"http://127.0.0.1/callback"}}"#)
        server.ok(#""importAction":{"ok":true,"message":"Opened Spotify.","url":"https://accounts.spotify.com/authorize?x=1"}"#)
        server.ok(#""importAction":{"ok":true,"message":"Connected to Spotify as Brandon."}"#)
        let opened = Opened()
        let result = try await signInToSpotify(client, open: { opened.add($0) },
                                               catcher: { _, _ in FakeCatcher(LoopbackAnswer(code: "the-code", state: "s1", error: nil)) })
        #expect(opened.all == ["https://accounts.spotify.com/authorize?x=1"])
        #expect(result.ok)
        #expect(result.message == "Connected to Spotify as Brandon.")
        #expect(server.requests[1].query["redirect"] == "http://127.0.0.1:5123/callback")
        let finish = server.requests[2]
        #expect(finish.query["action"] == "finish")
        #expect(finish.query["code"] == "the-code")
        #expect(finish.query["state"] == "s1")
    }

    @Test func refusalsAndTimeoutsSaySo() async throws {
        for (answer, words) in [(LoopbackAnswer(code: nil, state: nil, error: "access_denied"), "Spotify says access was not allowed."),
                                (LoopbackAnswer(code: nil, state: nil, error: "boom"), "Spotify sent back an error: boom")] {
            server.ok(#""imports":{"spotify":{"configured":true,"redirectUri":"http://127.0.0.1/callback"}}"#)
            server.ok(#""importAction":{"ok":true,"url":"https://accounts.spotify.com/a"}"#)
            #expect(try await signInToSpotify(client, open: { _ in }, catcher: { _, _ in FakeCatcher(answer) }).message == words)
        }
        server.ok(#""imports":{"spotify":{"configured":true,"redirectUri":"http://127.0.0.1/callback"}}"#)
        server.ok(#""importAction":{"ok":true,"url":"https://accounts.spotify.com/a"}"#)
        #expect(try await signInToSpotify(client, open: { _ in }, catcher: { _, _ in FakeCatcher(nil) }).message
            == "Spotify did not answer. Connect again when you are ready.")
    }

    @Test func aServerWithoutAClientIdIsNotAskedToConnect() async throws {
        server.ok(#""imports":{"spotify":{"configured":false,"redirectUri":"http://127.0.0.1/callback"}}"#)
        let result = try await signInToSpotify(client, open: { _ in Issue.record("nothing to open") }, catcher: { _, _ in nil })
        #expect(!result.ok)
        #expect(result.message.contains("Client ID"))
        #expect(server.requestCount == 1)
    }

    @Test func aRedirectWithAPortCannotBeCaughtHere() async throws {
        server.ok(#""imports":{"spotify":{"configured":true,"redirectUri":"http://127.0.0.1:8888/callback"}}"#)
        let result = try await signInToSpotify(client, open: { _ in }, catcher: { _, _ in FakeCatcher(nil) })
        #expect(!result.ok)
        #expect(result.message.contains("http://127.0.0.1/callback"))
    }

    @Test func aServerOnHttpsFinishesItself() async throws {
        server.ok(#""imports":{"spotify":{"configured":true,"octoFinishes":true,"redirectUri":"https://octo.example.com/imports/spotify/callback"}}"#)
        server.ok(#""importAction":{"ok":true,"message":"Opened Spotify.","url":"https://accounts.spotify.com/authorize?y=2"}"#)
        let opened = Opened()
        let result = try await signInToSpotify(client, open: { opened.add($0) }, catcher: { _, _ in nil })
        #expect(result.ok)
        #expect(result.message == "Allow Octo in your browser. This page notices on its own when that is done.")
        #expect(opened.all == ["https://accounts.spotify.com/authorize?y=2"])
        #expect(server.requests[1].query["redirect"] == nil)
    }
}

/// Bring your music: which export pages open, the heads-up steps between a tile tapped and the
/// page opening, the way back from them, and what a member reads once their lists are in.
@MainActor
@Suite struct BringYourMusicTests {
    let spotify = ImportServiceLink(id: "spotify", name: "Spotify", exportUrl: "https://www.tunemymusic.com/transfer/spotify-to-file", tile: "Spotify")
    let apple = ImportServiceLink(id: "apple-music", name: "Apple Music", exportUrl: "https://www.tunemymusic.com/transfer/apple-music-to-file", tile: "Apple Music")

    @Test func onlyTuneMyMusicOverHttpsOpens() {
        #expect(tuneMyMusicUrl("https://www.tunemymusic.com/transfer/spotify-to-file") == "https://www.tunemymusic.com/transfer/spotify-to-file")
        #expect(tuneMyMusicUrl(" https://tunemymusic.com/transfer/tidal-to-file ") == "https://tunemymusic.com/transfer/tidal-to-file")
        #expect(tuneMyMusicUrl("HTTPS://WWW.TuneMyMusic.com") == "https://www.tunemymusic.com/")
        for refused in ["http://www.tunemymusic.com/transfer/spotify-to-file", "https://tunemymusic.com.evil.example/transfer",
                        "https://evil.example/tunemymusic.com", "https://app.tunemymusic.com/transfer", "https://tunemymusic.com@evil.example/",
                        "https://user:pass@tunemymusic.com/", "https://www.tunemymusic.com:8443/transfer", "javascript:alert(1)",
                        "intent://tunemymusic.com#Intent;end", "file:///sdcard/Download/x.csv", "", "not a link"] {
            #expect(tuneMyMusicUrl(refused) == nil, "\(refused)")
        }
    }

    @Test func theWaitSaysWhichTileToTap() {
        #expect(waitingLine(apple) == "Tap the Apple Music tile, sign in, choose your playlists or liked songs, then Export to file as CSV.")
        #expect(waitingTitle(apple) == "Waiting for your Apple Music file")
        #expect(waitingTitle(nil) == "Waiting for your file")
        #expect(isImportFileName("My Library.CSV"))
        #expect(isImportFileName("export.zip"))
        #expect(!isImportFileName("song.mp3"))
    }

    func octo(_ fake: FamilyFake, versions: String = "[1,2,3]", spotifyConnect: Bool = false, approval: String? = nil) {
        let spotify = spotify
        let apple = apple
        fake.answer("getOpenSubsonicExtensions") { _ in #""openSubsonicExtensions":[{"name":"octoImports","versions":\#(versions)}]"# }
        fake.answer("getImports") { _ in #""imports":{"lists":[],"trickle":{"state":"idle"}\#(approval.map { ",\"approval\":\($0)" } ?? "")}"# }
        fake.answer("getImportServices") { _ in
            #""importServices":{"services":[{"id":"spotify","name":"Spotify","exportUrl":"\#(spotify.exportUrl)","tile":"Spotify"},{"id":"apple-music","name":"Apple Music","exportUrl":"\#(apple.exportUrl)","tile":"Apple Music"},{"id":"bad","name":"Bad","exportUrl":"https://evil.example.com/transfer","tile":"Bad"}],"spotifyConnect":\#(spotifyConnect)}"#
        }
    }

    final class Pages: @unchecked Sendable { var urls: [String] = [] }

    func model(_ fake: FamilyFake, _ pages: Pages = Pages(), family: ImportFamily? = nil) -> ImportModel {
        let client = fake.client()
        let model = ImportModel(client: { client }, openUrl: { pages.urls.append($0) }, outside: { .streamAndSave }, family: { family },
                                busyPollMs: 30, idlePollMs: 30)
        model.watch()
        return model
    }

    func sent(_ model: ImportModel) async -> Bool {
        await until("sent") { if case .sent = model.step { true } else { false } }
    }

    @Test func aServerWithoutVersion2ShowsNoServices() async {
        let fake = FamilyFake()
        octo(fake, versions: "[1]")
        let model = model(fake)
        #expect(await until("overview") { model.overview != nil })
        await settle(150)
        #expect(model.services == nil)
        #expect(model.streamsKnown == false)
        #expect(fake.called("getImportServices").isEmpty)
        model.stop()
    }

    @Test func aTileShowsTheStepsFirstAndOpensNothing() async {
        let fake = FamilyFake()
        octo(fake)
        let pages = Pages()
        let model = model(fake, pages)
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        #expect(pages.urls.isEmpty)
        #expect(model.step == .headsUp(apple, from: .choose))
        #expect(model.step.service == nil)
        #expect(model.guide?.title == OctoStrings.t("imports.guide.title", ["service": "Apple Music"]))
        model.stop()
    }

    @Test func openTuneMyMusicOpensTheExportPageOnceAndWaits() async {
        let fake = FamilyFake()
        octo(fake)
        let pages = Pages()
        let model = model(fake, pages)
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        model.confirmOpen()
        #expect(pages.urls == [apple.exportUrl])
        #expect(model.step == .waiting(apple))
        #expect(model.waitingServiceId == "apple-music")
        model.confirmOpen()
        model.dismissHeadsUp()
        #expect(pages.urls.count == 1)
        #expect(model.step == .waiting(apple))
        model.stop()
    }

    @Test func notNowGoesBackToWhereTheSheetCameFrom() async {
        let fake = FamilyFake()
        octo(fake)
        fake.answer("importFile") { _ in #""importAction":{"ok":true,"message":"Read 1 list, 2 songs."}"# }
        let pages = Pages()
        let model = model(fake, pages)
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        model.dismissHeadsUp()
        #expect(model.step == .choose)
        model.choose(apple)
        model.confirmOpen()
        model.choose(spotify)
        #expect(model.step == .headsUp(spotify, from: .waiting(apple)))
        #expect(model.step.service == apple)
        model.dismissHeadsUp()
        #expect(model.step == .waiting(apple))
        model.showSteps(apple)
        #expect(model.step == .headsUp(apple, from: .waiting(apple)))
        model.dismissHeadsUp()
        model.sendFile(name: "Apple.csv", bytes: Data("Track name,Artist name\nAngel,Massive Attack\n".utf8))
        #expect(await sent(model))
        let done = model.step
        model.choose(apple)
        #expect(model.step == .headsUp(apple, from: done))
        model.dismissHeadsUp()
        #expect(model.step == done)
        #expect(pages.urls == [apple.exportUrl])
        model.stop()
    }

    @Test func aLinkThatIsNotTuneMyMusicIsRefusedAtTheTap() async {
        let fake = FamilyFake()
        octo(fake)
        let pages = Pages()
        let model = model(fake, pages)
        #expect(await until("services") { model.services != nil })
        if let bad = model.services?.services.last { model.choose(bad) }
        #expect(pages.urls.isEmpty)
        #expect(model.step == .choose)
        #expect(model.said == .key("imports.not_tunemymusic"))
        model.stop()
    }

    @Test func spotifyOffersTheSignInFirstWhenTheServerHasIt() async {
        let fake = FamilyFake()
        octo(fake, spotifyConnect: true)
        let pages = Pages()
        let model = model(fake, pages)
        #expect(await until("services") { model.services != nil })
        model.choose(spotify)
        #expect(model.step == .spotifyWays(spotify))
        #expect(pages.urls.isEmpty)
        model.showSteps(spotify)
        #expect(model.step == .headsUp(spotify, from: .spotifyWays(spotify)))
        #expect(pages.urls.isEmpty)
        model.dismissHeadsUp()
        #expect(model.step == .spotifyWays(spotify))
        model.showSteps(spotify)
        model.confirmOpen()
        #expect(model.step == .waiting(spotify))
        #expect(pages.urls == [spotify.exportUrl])
        model.stop()
    }

    @Test func aWaitComesBackAfterTheAppWasClosed() async {
        let fake = FamilyFake()
        octo(fake)
        let model = model(fake)
        model.restoreWaiting("apple-music")
        #expect(await until("waiting") { model.step == .waiting(apple) })
        #expect(model.waitingServiceId == "apple-music")
        model.forget()
        #expect(model.step == .choose)
        #expect(model.waitingServiceId == nil)
        let other = self.model(fake)
        other.restoreWaiting("gone-service")
        #expect(await until("services") { other.services != nil })
        await settle(50)
        #expect(other.step == .choose)
        other.stop()
    }

    @Test func aShareDuringTheStepsSendsWithTheServiceBelow() async {
        let fake = FamilyFake()
        octo(fake)
        fake.answer("importFile") { _ in #""importAction":{"ok":true,"message":"Read 2 lists, 340 songs.","listIds":["a"]}"# }
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        model.confirmOpen()
        model.choose(spotify)
        model.sendFile(name: "My Library.csv", bytes: Data("Track name,Artist name\nAngel,Massive Attack\n".utf8))
        #expect(model.step == .sending(apple, name: "My Library.csv"))
        #expect(model.step.headsUpService == nil)
        #expect(await sent(model))
        #expect(model.step == .sent(ImportSent(words: ServerWords("Read 2 lists, 340 songs.", language: "en"), listIds: ["a"])))
        #expect(fake.called("importFile").first?.method == "POST")
        model.stop()
    }

    @Test func aRefusedFileKeepsTheWaitOpenWithTheServersWords() async {
        let fake = FamilyFake()
        octo(fake)
        fake.answer("importFile") { _ in #""importAction":{"ok":false,"message":"No songs found. Each line should read Artist - Title."}"# }
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        model.confirmOpen()
        model.sendFile(name: "notes.txt", bytes: Data("hello".utf8))
        #expect(await until("said") { model.said != nil })
        #expect(model.said == .server(ServerWords("No songs found. Each line should read Artist - Title.", language: "en"), fallback: "imports.not_read_file"))
        #expect(model.step == .waiting(apple))
        model.stop()
    }

    @Test func aFileOctoCannotReadIsNotSent() async {
        let fake = FamilyFake()
        octo(fake)
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        model.useAFile()
        model.sendFile(name: "song.mp3", bytes: Data([1, 2, 3]))
        #expect(model.said == .key("imports.not_a_list_file"))
        model.sendFile(name: "empty.csv", bytes: Data())
        #expect(model.said == .key("imports.file_empty"))
        #expect(model.step == .waiting(nil))
        #expect(fake.called("importFile").isEmpty)
        model.stop()
    }

    @Test func aPastedListIsSentAsText() async {
        let fake = FamilyFake()
        octo(fake)
        fake.answer("importText") { _ in #""importAction":{"ok":true,"message":"Read 1 list, 2 songs."}"# }
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        model.sendText("Massive Attack - Angel\nMGMT - Kids")
        #expect(await sent(model))
        #expect(fake.called("importText").first?.text.contains("name=") == true)
        model.stop()
    }

    @Test func anotherServerStartsTheVisitOver() async {
        let fake = FamilyFake()
        octo(fake)
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        #expect(model.streamsKnown == true)
        model.choose(apple)
        model.forget()
        #expect(model.step == .choose)
        #expect(model.services == nil)
        #expect(model.streamsKnown == nil)
    }

    @Test func version3sCardsStayAwayOnAnOlderServer() async {
        let fake = FamilyFake()
        octo(fake, versions: "[1,2]")
        fake.answer("getImports") { _ in
            #""imports":{"lists":[{"id":"a","name":"Gym","total":10,"have":2,"missing":8}],"trickle":{"state":"idle","perHour":20},"totals":{"onServer":2,"waiting":8,"keepable":8}}"#
        }
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        #expect(model.streamsKnown == false)
        #expect(model.keepCard == nil)
        #expect(model.webCard == nil)
        model.stop()
    }

    @Test func aMemberWhoseCopiesWaitIsToldWhoApprovesThem() async {
        let fake = FamilyFake()
        octo(fake, approval: #"{"needed":true,"by":"Sam"}"#)
        fake.answer("importFile") { _ in #""importAction":{"ok":true,"message":"Read 1 list, 12 songs."}"# }
        let model = model(fake, family: ImportFamily(owner: "Sam", addToLibrary: .request))
        #expect(await until("services") { model.services != nil })
        model.choose(apple)
        model.confirmOpen()
        model.sendFile(name: "Apple.csv", bytes: Data("Track name,Artist name\nAngel,Massive Attack\n".utf8))
        #expect(await sent(model))
        #expect(model.result?.notice == OctoStrings.t("imports.keep.sent_no_web", ["approver": "Sam"]))
        #expect(fake.called("getFamily").isEmpty)
        model.stop()
    }

    @Test func theCardsButtonsAskTheServer() async {
        let fake = FamilyFake()
        octo(fake)
        fake.answer("importAction") { _ in #""importAction":{"ok":true,"message":"Done."}"# }
        let model = model(fake)
        #expect(await until("services") { model.services != nil })
        model.keepAll()
        #expect(await until("keep all") { fake.called("importAction").count == 1 })
        model.stopKeeping()
        #expect(await until("stop") { fake.called("importAction").count == 2 })
        model.playAllFromWeb()
        #expect(await until("stream all") { fake.called("importAction").count == 3 })
        model.playFromWeb("gym", on: true)
        #expect(await until("stream one") { fake.called("importAction").count == 4 })
        model.keepCopies("gym", on: false)
        #expect(await until("keep one") { fake.called("importAction").count == 5 })
        let asked = fake.called("importAction").map { [$0.query["action"] ?? "", $0.query["id"] ?? "", $0.query["on"] ?? ""] }
        #expect(asked == [["fetchAll", "", "true"], ["fetchAll", "", "false"], ["streamAll", "", ""], ["stream", "gym", "true"], ["fetch", "gym", "false"]])
        model.stop()
    }

    @Test func cancelSignInDoesNotFlashTimeoutOrClobberANewConnect() async {
        let fake = FamilyFake()
        fake.answer("getOpenSubsonicExtensions") { _ in #""openSubsonicExtensions":[{"name":"octoImports","versions":[1,2]}]"# }
        fake.answer("getImports") { _ in
            #""imports":{"spotify":{"configured":true,"connected":false,"redirectUri":"http://127.0.0.1/callback","octoFinishes":false},"lists":[],"trickle":{"state":"idle"}}"#
        }
        fake.answer("importAction") { _ in
            #""importAction":{"ok":true,"url":"https://accounts.spotify.com/authorize?state=1","message":"Connected"}"#
        }
        let first = BlockingCatcher()
        let second = BlockingCatcher()
        let lock = NSLock()
        nonisolated(unsafe) var nextIndex = 0
        let client = fake.client()
        let model = ImportModel(
            client: { client },
            openUrl: { _ in },
            catcher: { _, _ in
                let i = lock.withLock { defer { nextIndex += 1 }; return nextIndex }
                return i == 0 ? first : second
            },
            busyPollMs: 60_000,
            idlePollMs: 60_000
        )

        model.connect()
        #expect(model.signingIn)
        await first.waitUntilAwaiting()

        model.cancelSignIn()
        #expect(!model.signingIn)
        #expect(model.said == nil)

        model.connect()
        #expect(model.signingIn)
        await second.waitUntilAwaiting()
        await settle(50)
        #expect(model.signingIn)
        #expect(model.said == .key("imports.spotify.allow_in_browser"))

        second.resolve(LoopbackAnswer(code: "ok", state: "1", error: nil))
        #expect(await until("signed in done") { !model.signingIn })
        #expect(model.said == .server(ServerWords("Connected", language: "en"), fallback: "imports.spotify.connected_line"))
    }
}

@Suite struct ImportShareTests {
    @Test func sharedTextIsTheListItself() {
        #expect(sharedText("Massive Attack - Angel\nMGMT - Kids", subject: " Road trip ") == .text("Massive Attack - Angel\nMGMT - Kids", name: "Road trip"))
        #expect(sharedText("Massive Attack - Angel", subject: "  ") == .text("Massive Attack - Angel", name: nil))
        #expect(sharedText("   ", subject: nil) == nil)
        #expect(sharedText(nil, subject: nil) == nil)
    }

    @Test func aFileIsNamedSoTheServerKnowsHowToReadIt() {
        #expect(importFileName("My Spotify Library.csv", type: "text/plain") == "My Spotify Library.csv")
        #expect(importFileName("export.zip", type: nil) == "export.zip")
        #expect(importFileName("Liked", type: "text/csv") == "Liked.csv")
        #expect(importFileName("Liked", type: "text/comma-separated-values") == "Liked.csv")
        #expect(importFileName("notes.txt.txt", type: "text/plain") == "notes.txt.txt")
        #expect(importFileName(nil, type: "text/plain") == "Shared list.txt")
        #expect(importFileName("  ", type: "application/json") == "Shared list.json")
        #expect(importFileName("song.mp3", type: nil) == "song.mp3.txt")
    }

    @Test func thePickerOffersEveryKindTheServerReads() {
        #expect(importPickTypes == ["text/plain", "text/csv", "text/comma-separated-values", "application/zip", "application/json"])
    }
}

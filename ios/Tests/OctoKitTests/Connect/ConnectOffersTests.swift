// The Connect strip on the iPhone: every case in fixtures/connect/offers.json (the file the
// Android, desktop and web apps read too, pinned by its sha256), then the state behind it against
// a pretend server on virtual time: taps online and while connecting, a take-here a newer play
// drops, a lost device, dismissals, the per-account cache on disk, and the holds for automatic
// starts.
import Foundation
import Testing
@testable import OctoKit

private let pinnedOffersSha = "a5491b47c41fd6b622efa8c0868fdb333007e7968e1545c130357234a1db1870"

private struct Cases: Decodable {
    let version: Int
    let cases: [Case]
}

private struct Case: Decodable {
    let name: String
    let input: Input
    let expect: Expect
}

private struct LostRow: Decodable {
    let base: String?
    let deviceId: String
    let name: String
    let trackId: String?
    let title: String?
    let positionMs: Int64?
}

private struct Input: Decodable {
    let connect: String
    let hasPlaces: Bool
    let status: String
    let now: Int64
    let serverNow: Int64?
    let notOnlineSince: Int64?
    let selfBase: String?
    let live: [ConnectPlace]?
    let held: HeldPlaces?
    let cached: CachedPlaces?
    let selfPlaying: Bool?
    let controlling: Bool?
    let moving: MovingTo?
    let lost: LostRow?
    let saved: SavedQueueOffer?
    let dismissed: [String]?

    func offerInput() throws -> OfferInput {
        let on: Bool
        switch connect {
        case "on": on = true
        case "off": on = false
        default: throw CaseError.unknown("connect \(connect)")
        }
        let mapped: OfferStatus
        switch status {
        case "online": mapped = .online
        case "connecting": mapped = .connecting
        case "offline": mapped = .offline
        default: throw CaseError.unknown("status \(status)")
        }
        return OfferInput(connect: on, hasPlaces: hasPlaces, status: mapped, nowMs: now, serverNowMs: serverNow, notOnlineSinceMs: notOnlineSince,
                          selfBase: selfBase, live: live, held: held, cached: cached, selfPlaying: selfPlaying ?? false,
                          controlling: controlling ?? false, moving: moving,
                          lost: lost.map { RemoteLost(base: $0.base, deviceId: $0.deviceId, name: $0.name, trackId: $0.trackId, title: $0.title,
                                                      positionMs: $0.positionMs) },
                          saved: saved, dismissed: Set(dismissed ?? []))
    }
}

private enum CaseError: Error {
    case unknown(String)
}

private struct Expect: Decodable, Equatable {
    var kind: String
    var name: String?
    var base: String?
    var session: Int64?
    var ageMs: Int64?
    var changedMs: Int64?
    var playHere: Bool?

    init(_ kind: String, name: String? = nil, base: String? = nil, session: Int64? = nil, ageMs: Int64? = nil, changedMs: Int64? = nil,
         playHere: Bool? = nil) {
        self.kind = kind
        self.name = name
        self.base = base
        self.session = session
        self.ageMs = ageMs
        self.changedMs = changedMs
        self.playHere = playHere
    }
}

private func describe(_ offer: ConnectOffer) -> Expect {
    switch offer {
    case .none: Expect("none")
    case .moving(let name): Expect("moving", name: name)
    case .lost(let lost): Expect("lost", base: lost.base, playHere: lost.canPlayHere)
    case .playing(let place): Expect("playing", base: place.baseDeviceId, session: place.session)
    case .resume(let place, let live, let ageMs): Expect(live ? "paused" : "last_played", base: place.baseDeviceId, session: place.session, ageMs: ageMs)
    case .saved(let saved): Expect("saved", changedMs: saved.changedMs)
    }
}

private func fixtureFile(_ name: String, from file: String = #filePath) throws -> URL {
    var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
    while dir.path != "/" && !dir.path.isEmpty {
        let candidate = dir.appendingPathComponent("fixtures/connect/\(name)")
        if FileManager.default.fileExists(atPath: candidate.path) { return candidate }
        dir.deleteLastPathComponent()
    }
    throw CaseError.unknown("fixtures/connect/\(name) not found above \(file)")
}

@MainActor
@Suite struct ConnectOffersTests {
    @Test func everySharedCaseDerivesItsOffer() throws {
        let raw = try Data(contentsOf: try fixtureFile("offers.json"))
        let text = (String(data: raw, encoding: .utf8) ?? "").replacingOccurrences(of: "\r\n", with: "\n")
        let pin = (try String(contentsOf: try fixtureFile("offers.json.sha256"), encoding: .utf8))
            .trimmingCharacters(in: .whitespacesAndNewlines).split(separator: " ").first.map(String.init) ?? ""
        #expect(pin == pinnedOffersSha)
        #expect(Hashes.sha256Hex(Array(text.utf8)) == pin, "offers.json matches its pin (the other apps check the same hex)")
        let cases = try JSONDecoder().decode(Cases.self, from: Data(text.utf8))
        #expect(cases.version == 1)
        for shared in cases.cases {
            #expect(describe(deriveOffer(try shared.input.offerInput())) == shared.expect, "\(shared.name)")
        }
        #expect(Set(cases.cases.map(\.expect.kind)) == ["none", "moving", "lost", "playing", "paused", "last_played", "saved"],
                "every branch of deriveOffer has a case")
    }

    @Test func theStatusTheAppHasMapsToThreeStripStatesAndNoticesToTheirWords() {
        #expect(offerStatus(.online) == .online)
        #expect(offerStatus(.connecting) == .connecting)
        for status in [ConnectStatus.off, .offline, .stopped] { #expect(offerStatus(status) == .offline) }
        #expect(offerNoticeKey(ConnectErrorCode.noPlace) == "connect.err_no_place")
        #expect(offerNoticeKey(ConnectErrorCode.targetSlow) == "connect.err_target_slow_here")
        #expect(offerNoticeKey(offerCantReach) == "connect.cant_reach")
        #expect(offerNoticeKey("target_offline") == nil)
    }

    @Test func theStripSaysWhereWhenAndWhichPlaceInEnglishAndRussian() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        #expect(ConnectStripWords.place(65_000) == "1:05")
        #expect(ConnectStripWords.place(3_725_000) == "1:02:05")
        #expect(ConnectStripWords.age(30_000, en) == en.get("time.just_now"))
        #expect(ConnectStripWords.age(5 * 60_000, en) == en.get("time.min_ago", ["count": "5"]))
        #expect(ConnectStripWords.age(3 * 3_600_000, en) == en.get("time.hr_ago", ["count": "3"]))
        #expect(ConnectStripWords.age(30 * 3_600_000, en) == en.get("time.yesterday"))
        #expect(ConnectStripWords.age(4 * 86_400_000, en) == en.get("time.days_ago", ["count": "4"]))
        let gone = Self.pc(live: false, playing: false)
        let resume = ConnectStripWords.lines(.resume(gone, live: false, ageMs: 3_600_000), en)
        #expect(resume?.title == "Last played on Home PC · " + en.get("time.hr_ago", ["count": "1"]))
        #expect(resume?.detail == "Nightcall · 2:14 in")
        #expect(ConnectStripWords.lines(.resume(gone, live: true, ageMs: nil), en)?.title == "Paused on Home PC")
        #expect(ConnectStripWords.lines(.playing(Self.pc()), en)?.title == "Playing on Home PC")
        #expect(ConnectStripWords.lines(.playing(Self.pc()), ru)?.title == "Играет: Home PC")
        #expect(ConnectStripWords.lines(.moving(nil), en)?.title == "Moving playback here...")
        #expect(ConnectStripWords.lines(.none, en) == nil)
        let lost = RemoteLost(base: "x_pc", deviceId: "c_pc", name: "Home PC", trackId: "s1", title: "Nightcall", positionMs: 61_000)
        #expect(ConnectStripWords.lines(.lost(lost), en) == StripLines(title: "Home PC went offline", detail: "Nightcall · 1:01 in"))
        #expect(ConnectStripWords.notice(OfferNotice(offerCantReach, device: "Home PC"), en, here: "iPhone") == "Can't reach your server. Try again in a moment.")
        #expect(ConnectStripWords.notice(OfferNotice(ConnectErrorCode.noPlace, device: "Home PC"), en, here: "iPhone")
            == "The place on Home PC isn't saved anymore.")
        let earlier = ConnectStripWords.earlier(gone, serverNowMs: Self.base + 120_000, en)
        #expect(earlier.title == "Home PC")
        #expect(earlier.detail == "Nightcall · 2:14 in · " + en.get("time.min_ago", ["count": "2"]))
    }

    @Test func theDevicesPillIsLitOnlyWhileAnotherLiveDevicePlays() {
        let en = OctoStrings.shared.forLocale(.en)
        var pc = ConnectDevice("pc", name: "PC", playing: true, current: ConnectNowPlaying(trackId: "t"))
        func view(_ device: ConnectDevice) -> ConnectView { ConnectView(selfDeviceId: "me", activeDeviceId: device.deviceId, devices: [device]) }
        #expect(ConnectStripWords.pill(view(pc), controlled: nil, movingTo: nil, en) == PillLook(text: "Playing on PC", lit: true))
        pc.playing = false
        #expect(ConnectStripWords.pill(view(pc), controlled: nil, movingTo: nil, en) == PillLook(text: "Paused on PC", lit: false))
        pc.online = false
        #expect(ConnectStripWords.pill(view(pc), controlled: nil, movingTo: nil, en) == PillLook(text: "This device", lit: false))
        #expect(ConnectStripWords.pill(view(pc), controlled: nil, movingTo: "Kitchen", en) == PillLook(text: "Moving playback to Kitchen...", lit: false))
        #expect(ConnectStripWords.pill(view(pc), controlled: "PC", movingTo: nil, en) == PillLook(text: "PC", lit: true))
    }

    // MARK: The state behind the strip

    static let base: Int64 = 1_800_000_000_000
    static let session: Int64 = 1_799_990_000_000

    static func pc(live: Bool = true, playing: Bool = true, trackId: String = "s1", session: Int64 = session, positionMs: Int64 = 134_000,
                   playedAt: Int64 = base) -> ConnectPlace {
        ConnectPlace(baseDeviceId: "x_pc", deviceId: live ? "c_pc" : nil, name: "Home PC", platform: "windows", live: live, playing: playing,
                     session: session, playedAtServerMs: playedAt, positionMs: positionMs, positionAtServerMs: playedAt,
                     current: ConnectNowPlaying(trackId: trackId, title: "Nightcall"), queueCount: 52)
    }

    @MainActor
    final class Rig {
        let time = VirtualTime()
        let transport = FakeConnect()
        var controller: ConnectController!
        var offers: ConnectOffers!
        var started: [ConnectLoadTransfer] = []
        var taken: [SavedQueueOffer] = []
        var abandoned = 0
        var startsWith = ConnectResult.done

        init() {
            time.wallBase = ConnectOffersTests.base
            let transport = transport
            controller = ConnectController(transport: { transport }, onCommand: { _ in .done }, time: time, random: { 0.5 })
            offers = ConnectOffers(controller: controller, capabilities: { ConnectCapabilities(canReceivePlayback: true) })
            offers.startLocal = { [weak self] load in
                self?.started.append(load)
                return self?.startsWith ?? .failed("failed")
            }
            offers.takeSaved = { [weak self] saved in self?.taken.append(saved) }
            offers.abandonStart = { [weak self] in self?.abandoned += 1 }
            offers.setConnect(true, hasPlaces: true)
        }

        func snapshot(_ places: [ConnectPlace], serverNow: Int64 = ConnectOffersTests.base) -> ConnectEvent {
            .snapshot(ConnectDevices(serverNowMs: serverNow, selfDeviceId: "c_me", devices: [ConnectDevice("c_me", name: "iPhone")],
                                     selfBaseDeviceId: "x_me", places: places))
        }

        func online(_ places: [ConnectPlace]) async {
            controller.start()
            transport.send(snapshot(places))
            _ = await eventually { self.controller.status == .online }
        }

        /// Moves virtual time on in small steps until the check holds, at most `ms`.
        func until(within ms: Int64 = 9_000, _ check: @MainActor () -> Bool) async -> Bool {
            var spent: Int64 = 0
            await drainMain()
            while !check() && spent < ms {
                await time.advance(50)
                spent += 50
            }
            return check()
        }
    }

    @Test func aTapOnlineTakesTheShownSongHereAndAMovedAnswerEndsTheMove() async {
        let r = Rig()
        await r.online([Self.pc()])
        #expect(r.offers.offer == .playing(Self.pc()))
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 1 })
        #expect(r.transport.resumes.first?.base == "x_pc")
        #expect(r.transport.resumes.first?.expect == "s1")
        #expect(await r.until { r.offers.offer != .moving(nil) })
        #expect(!r.controller.selfMoveInFlight)
    }

    @Test func aLocalAnswerStartsThePlanHere() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local,
                                                      action: ConnectLoadTransfer(queueTrackIds: ["s1"], positionMs: 61_000))
        r.offers.tap()
        #expect(await r.until { r.started.count == 1 })
        #expect(r.started.first?.positionMs == 61_000)
    }

    @Test func aRefusalSaysWhyAndAChangedAnswerPlaysNothing() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.noPlace)
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        #expect(r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC"))
        r.offers.clearNotice()
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.changed)
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 2 && r.offers.offer != .moving(nil) })
        #expect(r.offers.notice == nil)
        #expect(r.started.isEmpty)
    }

    @Test func aNoticeStaysThroughSongChangesAndClearsWhenTheOfferChanges() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.noPlace)
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false, trackId: "s2")]))
        await drainMain()
        #expect(r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC"), "a new song in the same session keeps it")
        let tv = ConnectPlace(baseDeviceId: "x_tv", deviceId: "c_tv", name: "TV", platform: "android", live: true, playing: true, session: 5,
                              playedAtServerMs: Self.base, positionMs: 1_000, positionAtServerMs: Self.base,
                              current: ConnectNowPlaying(trackId: "s9", title: "Midnight City"), queueCount: 3)
        r.transport.send(r.snapshot([tv, Self.pc(live: false, playing: false)]))
        await drainMain()
        #expect(r.offers.offer.kind == "playing")
        #expect(r.offers.notice == nil, "another device's music clears it")
    }

    @Test func aCantReachNoticeClearsWhenConnectComesOnline() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        r.transport.fail(URLError(.notConnectedToInternet))
        r.offers.tap()
        #expect(await r.until(within: 1_000) { r.offers.notice?.code == offerCantReach })
        r.controller.reconnect()
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false)]))
        #expect(await r.until { r.controller.status == .online })
        #expect(r.offers.offer.kind == "last_played")
        #expect(r.offers.notice == nil)
    }

    @Test func aTapWhileConnectingTakesTheSameListeningSessionWithItsFreshSong() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        #expect(r.offers.offer.kind == "last_played")
        r.offers.tap()
        #expect(await r.until { r.controller.status == .connecting })
        #expect(r.offers.offer == .moving(nil))
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false, trackId: "s2")]))
        #expect(await r.until { r.transport.resumes.count == 1 })
        #expect(r.transport.resumes.first?.expect == "s2")
    }

    @Test func aTapWhileConnectingPlaysNothingWhenTheDeviceStartedOtherMusic() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        r.offers.tap()
        #expect(await r.until { r.controller.status == .connecting })
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false, trackId: "s7", session: Self.session + 1)]))
        #expect(await r.until { r.controller.status == .online })
        await r.time.advance(1_000)
        #expect(r.transport.resumes.isEmpty)
        #expect(r.offers.offer.place?.session == Self.session + 1)
    }

    @Test func aTapWhileConnectingThatCannotReachTheServerSaysSoAtOnceAndNeverPlaysLater() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        r.transport.fail(URLError(.notConnectedToInternet))
        r.offers.tap()
        #expect(await r.until(within: 1_000) { r.offers.notice != nil })
        #expect(r.offers.notice?.code == offerCantReach)
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false)]))
        await r.time.advance(20_000)
        #expect(r.transport.resumes.isEmpty)
    }

    @Test func aTapWhileConnectingGivesUpAfterFiveSeconds() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        r.offers.tap()
        #expect(await r.until(within: 4_900) { r.offers.notice != nil } == false)
        #expect(await r.until(within: 300) { r.offers.notice?.code == offerCantReach })
        r.transport.send(r.snapshot([Self.pc(live: false, playing: false)]))
        await r.time.advance(10_000)
        #expect(r.transport.resumes.isEmpty)
    }

    @Test func aPlayStartedHereDropsATakeHereInFlightAndItsLateAnswer() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 1 })
        #expect(r.controller.selfMoveInFlight)
        r.offers.personPlayed()
        #expect(!r.controller.selfMoveInFlight)
        gate.open()
        await r.time.advance(1_000)
        #expect(r.started.isEmpty)
    }

    @Test func nothingStartedIn8sSaysCantReach() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 1 })
        await r.time.advance(OfferRules.movingGiveUpMs + 100)
        #expect(r.offers.notice?.code == offerCantReach)
        #expect(ConnectStripWords.notice(r.offers.notice!, OctoStrings.shared.forLocale(.en), here: "iPhone")
            == "Can't reach your server. Try again in a moment.")
        #expect(!r.controller.selfMoveInFlight, "a late move from the take-here is refused")
        #expect(r.offers.offer != .moving(nil))
        gate.open()
    }

    @Test func startingWordsShowAfter3s() async {
        let r = Rig()
        let en = OctoStrings.shared.forLocale(.en)
        await r.online([Self.pc(live: false, playing: false)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.offers.tap()
        #expect(await r.until { r.offers.offer == .moving(nil) })
        await r.time.advance(OfferRules.startingWordsMs - 100)
        #expect(!r.offers.starting)
        #expect(ConnectStripWords.lines(r.offers.offer, en, starting: r.offers.starting)?.title == "Moving playback here...")
        await r.time.advance(150)
        #expect(r.offers.starting)
        #expect(ConnectStripWords.lines(r.offers.offer, en, starting: r.offers.starting)?.title == "Still starting here...")
        gate.open()
        #expect(await r.until { r.offers.offer != .moving(nil) })
        #expect(!r.offers.starting)

        r.offers.movingTo("Kitchen")
        await r.time.advance(OfferRules.startingWordsMs - 100)
        #expect(ConnectStripWords.lines(r.offers.offer, en, starting: r.offers.starting)?.title == "Moving playback to Kitchen...")
        await r.time.advance(150)
        #expect(ConnectStripWords.lines(r.offers.offer, en, starting: r.offers.starting)?.title == "Still starting on Kitchen...")
        #expect(ConnectStripWords.pill(ConnectView(), controlled: nil, movingTo: "Kitchen", starting: r.offers.starting, en)
            == PillLook(text: "Still starting on Kitchen...", lit: false))
        r.offers.movingTo(nil)
        #expect(!r.offers.starting)
    }

    @Test func stripGiveUpCancelledOnceALocalStartBegins() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        let gate = ConnectGate()
        let offers = r.offers!
        r.offers.startLocal = { _ in
            offers.startBegan(from: nil)
            await gate.wait()
            offers.startEnded(.done)
            return .done
        }
        r.offers.tap()
        #expect(await r.until { r.offers.offer == .moving(nil) && r.transport.resumes.count == 1 })
        await r.time.advance(OfferRules.movingGiveUpMs + 4_000)
        #expect(r.offers.notice == nil)
        #expect(r.offers.offer == .moving(nil), "a start that began is never given up by the strip")
        gate.open()
        #expect(await r.until { r.offers.offer != .moving(nil) })
        #expect(r.offers.notice == nil)
    }

    @Test func aFailedTakeHereStopsItsStartAndAStartAnswerSaysItsWords() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.noPlace)
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        #expect(r.abandoned == 0, "nothing began here, so nothing is stopped")
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.targetSlow)
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 2 })
        r.offers.startBegan(from: "c_tv")
        gate.open()
        #expect(await r.until { r.offers.notice != nil })
        #expect(r.abandoned == 0, "another device's move here is not this take-here's start")
        r.offers.startEnded(.failed(ConnectErrorCode.superseded))
        r.transport.resumeGate = nil
        r.offers.clearNotice()
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.targetSlow)
        let held = ConnectGate()
        r.transport.resumeGate = held
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 3 })
        r.offers.startBegan(from: "c_me")
        held.open()
        #expect(await r.until { r.offers.notice != nil })
        #expect(r.abandoned == 1, "a failure reply stops the start its take-here began")
        #expect(ConnectStripWords.notice(r.offers.notice!, OctoStrings.shared.forLocale(.en), here: "iPhone")
            == "This device took too long to start, so the music stayed where it was.")
        r.offers.startEnded(.failed(ConnectErrorCode.targetSlow))
        r.transport.resumeGate = nil
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        r.startsWith = .failed("not_playable", "This song can't play.")
        r.offers.tap()
        #expect(await r.until { r.offers.notice?.code == "not_playable" })
        #expect(ConnectStripWords.notice(r.offers.notice!, OctoStrings.shared.forLocale(.en), here: "iPhone") == "This song can't play.")
        r.startsWith = .failed(ConnectErrorCode.superseded)
        r.offers.tap()
        #expect(await r.until { r.started.count == 2 && r.offers.offer != .moving(nil) })
        #expect(r.offers.notice == nil, "a newer play says nothing")
    }

    @Test func aTakeHereThatCannotPlayNeverNamesTheSourceAndShowsItsOwnWords() async {
        let r = Rig()
        let en = OctoStrings.shared.forLocale(.en)
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: "not_playable")
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        let bare = ConnectStripWords.notice(r.offers.notice!, en, here: "Ann's iPhone")
        #expect(bare == "Playback couldn't move to Ann's iPhone.")
        #expect(!bare.contains("Home PC"))
        r.offers.clearNotice()
        var told = ConnectResumeReply(errorCode: "not_playable")
        told.message = "That song is not available right now."
        r.transport.resumeAnswer = told
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        #expect(ConnectStripWords.notice(r.offers.notice!, en, here: "Ann's iPhone") == "That song is not available right now.")
    }

    @Test func aNoticeFromAStartHereWithNoWordsNamesThisPhone() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        r.startsWith = .failed("not_playable")
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        #expect(r.offers.notice?.device == nil)
        let words = ConnectStripWords.notice(r.offers.notice!, OctoStrings.shared.forLocale(.en), here: "Ann's iPhone")
        #expect(words == "Playback couldn't move to Ann's iPhone.")
        #expect(!words.contains("Devices"))
    }

    @Test func anotherDevicesStartHereNeverCancelsThisStripsGiveUp() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.offers.tap()
        #expect(await r.until { r.transport.resumes.count == 1 })
        await r.time.advance(1_000)
        r.offers.startBegan(from: "c_tv")
        await r.time.advance(OfferRules.movingGiveUpMs)
        #expect(r.offers.notice?.code == offerCantReach, "nothing of this take-here started, so it gives up")
        #expect(!r.controller.selfMoveInFlight)
        r.offers.startEnded(.done)
        gate.open()
    }

    @Test func notNowHidesTheListeningSessionThroughSongChangesUntilANewSession() async {
        let r = Rig()
        await r.online([Self.pc()])
        r.offers.notNow()
        #expect(r.offers.offer == .none)
        r.transport.send(r.snapshot([Self.pc(trackId: "s2", positionMs: 3_000)]))
        await drainMain()
        #expect(r.offers.offer == .none)
        r.transport.send(r.snapshot([Self.pc(trackId: "s3", session: Self.session + 5)]))
        await drainMain()
        #expect(r.offers.offer.place?.session == Self.session + 5)
    }

    @Test func aLostDeviceIsClearedWhenItsInstallIsLiveAgain() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.offers.lost(RemoteLost(base: "x_pc", deviceId: "c_pc", name: "Home PC", trackId: "s1", title: "Nightcall", positionMs: 61_000))
        #expect(r.offers.offer.kind == "lost")
        r.transport.send(r.snapshot([Self.pc()]))
        await drainMain()
        #expect(r.offers.offer.kind == "playing")
    }

    @Test func anAccountSwitchForgetsTheLostDeviceTheHeldPlacesAndTheDismissals() async throws {
        let r = Rig()
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("offers-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        r.offers.setAccount(ConnectOfferFiles(folder: folder, server: "https://a", username: "ann"))
        await r.online([Self.pc()])
        r.offers.notNow()
        r.offers.lost(RemoteLost(base: "x_tv", deviceId: "c_tv", name: "TV"))
        r.offers.setAccount(ConnectOfferFiles(folder: folder, server: "https://b", username: "bob"))
        #expect(await eventually { r.offers.offer == .none })
        r.transport.send(r.snapshot([Self.pc()]))
        await drainMain()
        #expect(r.offers.offer.kind == "playing")
    }

    // MARK: The cache

    @Test func cachedRowsShowBeforeConnectAsNotLiveAndArePerAccount() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("offers-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        let first = Rig()
        let files = ConnectOfferFiles(folder: folder, server: "https://a", username: "ann")
        first.offers.setAccount(files)
        await first.online([Self.pc()])
        #expect(await eventually { files.readCache() != nil })
        #expect(files.cacheFile.lastPathComponent == "connect-places-\(placesFileKey(server: "https://a", username: "ann")).json")

        let cold = Rig()
        cold.time.wallBase = Self.base + 60_000
        cold.offers.setAccount(files)
        #expect(await eventually { cold.offers.offer != .none })
        guard case .resume(let place, let live, let age) = cold.offers.offer else {
            Issue.record("expected a resume offer, got \(cold.offers.offer)")
            return
        }
        #expect(place.baseDeviceId == "x_pc")
        #expect(!live)
        #expect(age == 60_000)

        let other = Rig()
        other.offers.setAccount(ConnectOfferFiles(folder: folder, server: "https://a", username: "bob"))
        await drainMain()
        #expect(other.offers.offer == .none)

        first.offers.forget(files)
        #expect(await eventually { !FileManager.default.fileExists(atPath: files.cacheFile.path) })
    }

    @Test func aServerWithoutPlacesDeletesTheCacheAndPlacesUnavailableKeepsIt() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("offers-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        let files = ConnectOfferFiles(folder: folder, server: "https://a", username: "ann")
        let r = Rig()
        r.offers.setAccount(files)
        await r.online([Self.pc()])
        #expect(await eventually { files.readCache() != nil })
        r.transport.send(.devices(ConnectDevices(serverNowMs: Self.base + 1_000, selfDeviceId: "c_me", devices: [ConnectDevice("c_me")],
                                                 placesUnavailable: true)))
        await drainMain()
        #expect(files.readCache() != nil)
        r.offers.setConnect(true, hasPlaces: false)
        #expect(await eventually { files.readCache() == nil })
    }

    final class HeldReadStore: ConnectOfferStore, @unchecked Sendable {
        let gate = DispatchSemaphore(value: 0)
        private let lock = NSLock()
        private var done = 0

        var reads: Int { lock.withLock { done } }

        func readCache() -> CachedPlaces? {
            gate.wait()
            return nil
        }

        func readDismissed() -> [String] {
            lock.withLock { done += 1 }
            return []
        }

        func writeCache(_ cache: CachedPlaces) {}
        func deleteCache() {}
        func writeDismissed(_ keys: [String]) {}
        func forget() {}
    }

    @Test func aCacheReadThatEndsAfterANewerViewKeepsTheNewerPlaces() async {
        let r = Rig()
        let store = HeldReadStore()
        r.offers.setAccount(store)
        await r.online([Self.pc()])
        #expect(r.offers.input().cached?.places == [Self.pc()])
        store.gate.signal()
        #expect(await eventually { store.reads == 1 })
        await drainMain()
        #expect(r.offers.input().cached?.places == [Self.pc()], "the late read of an empty file keeps the newer places")
    }

    @Test func theCacheIsNotRewrittenWhenOnlyLivePositionsChange() {
        let a = [Self.pc(positionMs: 1_000, playedAt: Self.base)]
        let b = [Self.pc(positionMs: 9_000, playedAt: Self.base + 8_000)]
        #expect(samePlaces(a, b))
        #expect(!samePlaces(a, [Self.pc(trackId: "s2")]))
        #expect(!samePlaces([Self.pc(live: false, playing: false)], [Self.pc(live: false, playing: false, positionMs: 1)]))
        #expect(placesFileKey(server: "", username: "") == "f90c4a3b")
    }

    // MARK: Automatic starts

    @Test func automaticStartsHoldOnFreshRowsOfMusicElsewhereAndNotOnStaleOnes() async {
        let r = Rig()
        await r.online([Self.pc()])
        #expect(r.offers.musicPlaysElsewhere())
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        #expect(r.offers.musicPlaysElsewhere())
        await r.time.advance(OfferRules.freshElsewhereMs)
        #expect(!r.offers.musicPlaysElsewhere())
    }

    @Test func carConnectWhileConnectingHoldsWhenCachedRowsShowMusicElsewhere() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("offers-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        let files = ConnectOfferFiles(folder: folder, server: "https://a", username: "ann")
        files.writeCache(CachedPlaces(serverNowMs: Self.base, deviceWallMs: Self.base, selfBase: "x_me", places: [Self.pc()]))
        let fresh = Rig()
        fresh.time.wallBase = Self.base + 20_000
        fresh.offers.setAccount(files)
        #expect(await eventually { fresh.offers.offer != .none })
        #expect(fresh.offers.musicPlaysElsewhere())
        let stale = Rig()
        stale.time.wallBase = Self.base + OfferRules.freshElsewhereMs
        stale.offers.setAccount(files)
        #expect(await eventually { stale.offers.offer != .none })
        #expect(!stale.offers.musicPlaysElsewhere())
    }

    @Test func aStriplessResumeTakesOnlyAPlaceThatIsNotLive() async {
        let live = Rig()
        await live.online([Self.pc()])
        #expect(await live.offers.systemResume() == SystemResume.none)
        #expect(live.transport.resumes.isEmpty)

        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        #expect(await r.offers.systemResume() == .taken)
        #expect(r.transport.resumes.first?.base == "x_pc")
        #expect(r.started.count == 1)
    }

    @Test func aStriplessResumeThatAPersonsPlayTookOverStartsNothingAndSaysSo() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        let offers = r.offers!
        let resume = Task { @MainActor in await offers.systemResume() }
        #expect(await r.until { r.transport.resumes.count == 1 })
        r.offers.personPlayed()
        gate.open()
        #expect(await resume.value == .superseded)
        #expect(r.started.isEmpty)
    }

    // MARK: Ticking

    @Test func theStripTicksOnlyWhileConnectIsOnAndNotOnlineAndStopsWhenItGoes() async {
        let r = Rig()
        #expect(r.offers.ticking)
        await r.online([Self.pc()])
        #expect(!r.offers.ticking)
        r.transport.end()
        #expect(await r.until { r.controller.status == .offline })
        #expect(r.offers.ticking)
        r.offers.setConnect(false, hasPlaces: true)
        #expect(!r.offers.ticking)

        let time = VirtualTime()
        let controller = ConnectController(transport: { nil }, onCommand: { _ in .done }, time: time, random: { 0.5 })
        var offers: ConnectOffers? = ConnectOffers(controller: controller, capabilities: { ConnectCapabilities() })
        await drainMain()
        let before = time.waiting
        offers?.setConnect(true, hasPlaces: true)
        await drainMain()
        #expect(time.waiting == before + 1)
        weak let gone = offers
        offers = nil
        await drainMain()
        #expect(gone == nil)
        #expect(time.waiting == before)
    }

    @Test func aFailureNoticeSurvivesStalePlaceRemovalAndClearsWhenPlaybackControlOrConnectChanges() async {
        let r = Rig()
        await r.online([Self.pc(live: false, playing: false)])
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.noPlace)
        r.offers.tap()
        #expect(await r.until { r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC") })

        r.transport.send(r.snapshot([]))
        await drainMain()
        #expect(r.offers.offer == .none)
        #expect(r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC"),
                "a stale place disappearing after no_place keeps the failure notice visible")

        r.offers.setControlling(true)
        #expect(r.offers.notice == nil)
        r.offers.setControlling(false)

        r.transport.send(r.snapshot([Self.pc(live: false, playing: false)]))
        await drainMain()
        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        r.offers.personPlayed()
        #expect(r.offers.notice == nil)

        r.offers.tap()
        #expect(await r.until { r.offers.notice != nil })
        r.offers.setConnect(false, hasPlaces: true)
        #expect(r.offers.notice == nil)

        // When already playing locally, a takeEarlier failure notice stays visible across subsequent snapshots.
        r.offers.setConnect(true, hasPlaces: true)
        let earlier = Self.pc(live: false, playing: false)
        r.transport.send(r.snapshot([earlier]))
        await drainMain()
        r.offers.setSelfPlaying(true)
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.noPlace)
        r.offers.takeEarlier(earlier)
        #expect(await r.until { r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC") })
        r.transport.send(r.snapshot([]))
        await drainMain()
        #expect(r.offers.notice == OfferNotice(ConnectErrorCode.noPlace, device: "Home PC"))
        r.offers.notNow()
        #expect(r.offers.notice == nil)
    }

    @Test func carPlayConnectRowCarriesOnlineAndRadioFlags() throws {
        let en = OctoStrings.shared.forLocale(.en)
        var outside = Self.pc()
        outside.current = ConnectNowPlaying(trackId: "yt:1", title: "Track", coverArtId: "ext-1", kind: ConnectTrackKind.outside)
        let row = try #require(CarPlayConnectRow.of(.playing(outside), words: en))
        #expect(row.isOnline)
        #expect(!row.isRadio)
        #expect(row.coverArtId == "ext-1")

        var radio = Self.pc()
        radio.current = ConnectNowPlaying(trackId: nil, title: "Live Jazz", coverArtId: "st-1", kind: ConnectTrackKind.radio)
        let radioRow = try #require(CarPlayConnectRow.of(.playing(radio), words: en))
        #expect(!radioRow.isOnline)
        #expect(radioRow.isRadio)

        let libraryRow = try #require(CarPlayConnectRow.of(.playing(Self.pc()), words: en))
        #expect(!libraryRow.isOnline)
        #expect(!libraryRow.isRadio)
    }
}

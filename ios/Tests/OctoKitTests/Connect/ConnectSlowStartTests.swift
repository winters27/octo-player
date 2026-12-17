// A slow first play here is waited on while it makes progress, on virtual time: a move with a
// give-up time keeps telling the server it is still starting and gives up only at that time, an
// idle player or the server's word ends it at once, the strip shows it starting with Cancel and
// says plainly why it stopped, a voice request and a car's row answer within 10 s with the start
// going on, and Connect stays on in the background until it ends.
import Foundation
import Testing
@testable import OctoKit

@MainActor
@Suite struct ConnectSlowStartTests {
    static let serverAt: Int64 = 50_000

    @MainActor
    final class Rig {
        let time = VirtualTime()
        let transport = FakeConnect()
        let player = FakeConnectPlayer()
        let volume = FakeConnectVolume()
        var prefs = ConnectPrefs()
        var said: [String] = []
        var leavings = 0
        var began: [String?] = []
        var ended: [ConnectResult] = []
        /// The answers reaching the server and the starts ending for the app, in the order they happened.
        var order: [String] = []
        var state: ConnectState!

        init() {
            state = ConnectState(player: player, volume: volume, prefs: { [weak self] in self?.prefs ?? ConnectPrefs(enabled: false) },
                                 hooks: ConnectHooks(say: { [weak self] line, _, _ in self?.said.append(line) }, defaultName: { "iPhone" },
                                                     leaving: { [weak self] in self?.leavings += 1 },
                                                     startBegan: { [weak self] id in self?.began.append(id) },
                                                     startEnded: { [weak self] result in
                                                         self?.ended.append(result)
                                                         self?.order.append("ended")
                                                     }),
                                 appVersion: "1.18.0", time: time, leaveGraceMs: 2_000, random: { 0.5 })
            state.strings = { OctoStrings.shared.forLocale(.en) }
            player.state = state
            player.clock = time
            player.time = time
            transport.clock = time
            transport.onAck = { [weak self] in self?.order.append("ack") }
        }

        func expired(_ id: String, move moveId: String) {
            transport.send(.command(ConnectCommand(id, from: nil, name: nil, serverNowMs: ConnectSlowStartTests.serverAt + time.monoMs(),
                                                   .pauseSystem(reason: ConnectState.reasonExpired, byDeviceName: nil, commandId: moveId))))
        }

        var offers: ConnectOffers { state.offers }

        func online(_ places: [ConnectPlace] = [], others: [ConnectDevice] = []) async {
            await state.follow(ConnectAccount(key: "a", supported: true, hasPlaces: true, transport: transport))
            transport.send(.snapshot(ConnectDevices(serverNowMs: ConnectSlowStartTests.serverAt, selfDeviceId: "me", activeRevision: 1,
                                                    devices: [ConnectDevice("me", name: "iPhone")] + others, selfBaseDeviceId: "x_me",
                                                    places: places)))
            _ = await eventually { self.state.status == .online }
        }

        func command(_ id: String, _ load: ConnectLoadTransfer, from: String = "pc") {
            transport.send(.command(ConnectCommand(id, from: from, name: "PC", serverNowMs: ConnectSlowStartTests.serverAt + time.monoMs(),
                                                   .loadTransfer(load))))
        }

        /// A move whose server gives up on it `ms` after now.
        func move(_ ids: [String] = ["s1"], giveUpIn ms: Int64? = 30_000, expiresIn: Int64 = 7_500) -> ConnectLoadTransfer {
            let now = ConnectSlowStartTests.serverAt + time.monoMs()
            return ConnectLoadTransfer(queueTrackIds: ids, play: true, expiresAtServerMs: now + expiresIn, giveUpAtServerMs: ms.map { now + $0 })
        }

        /// Moves virtual time on in 50 ms steps until the check holds, at most `ms`; the time spent.
        @discardableResult
        func until(within ms: Int64, _ check: @MainActor () -> Bool) async -> Int64 {
            var spent: Int64 = 0
            await drainMain()
            while !check() && spent < ms {
                await time.advance(50)
                spent += 50
            }
            return spent
        }

        func words(_ notice: OfferNotice?) -> String? {
            notice.map { ConnectStripWords.notice($0, OctoStrings.shared.forLocale(.en), here: "iPhone") }
        }
    }

    static func pc(live: Bool = false, playing: Bool = false) -> ConnectPlace {
        ConnectPlace(baseDeviceId: "x_pc", deviceId: live ? "pc" : nil, name: "Home PC", platform: "windows", live: live, playing: playing,
                     session: 7, playedAtServerMs: serverAt - 60_000, positionMs: 61_000, positionAtServerMs: serverAt - 60_000,
                     current: ConnectNowPlaying(trackId: "s1", title: "Nightcall"), queueCount: 3)
    }

    static let tookTooLongHere = "This device took too long to start, so the music stayed where it was."

    // MARK: The wait

    @Test func aSlowButProgressingStartIsNotGivenUp() async {
        let r = Rig()
        r.player.resolveMsPerSong = 12_000
        r.player.unresolved = ["s1"]
        await r.online()
        r.command("m", r.move())
        let spent = await r.until(within: 20_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        #expect(spent >= 12_000)
        #expect(r.said.isEmpty)
        #expect(r.offers.notice == nil)
        #expect(r.player.stops == 0)
    }

    @Test func anIdlePlayerFailsIn2s() async {
        let r = Rig()
        r.player.idles = true
        await r.online()
        r.command("m", r.move())
        let spent = await r.until(within: 10_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.code == "not_playable")
        #expect(spent >= ConnectState.idleFailMs && spent <= ConnectState.idleFailMs + 300)
        #expect(r.player.stops == 0, "the queue stays loaded")
        #expect(r.player.now.loaded && !r.player.now.playing)
    }

    @Test func aStartStillLoadingIsNotGivenUpAt29_9sAndIsAt30s() async {
        let r = Rig()
        r.player.sounds = false
        await r.online()
        let state = r.state!
        var end: StartEnd?
        Task { @MainActor in end = await state.startLoad(ConnectLoadTransfer(queueTrackIds: ["s1"], play: true), .local) }
        await r.until(within: 29_900) { end != nil }
        #expect(end == nil)
        #expect(r.player.stops == 0)
        await r.until(within: 200) { end != nil }
        #expect(end == .targetSlow)
        #expect(r.player.stops == 1)

        r.command("m", r.move())
        let spent = await r.until(within: 40_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.code == ConnectErrorCode.targetSlow)
        #expect(spent >= 30_000 - ConnectState.expirySlackMs - 50 && spent <= 30_000 - ConnectState.expirySlackMs + 100)
    }

    @Test func progressAcksEvery2sWhileWaiting() async {
        let r = Rig()
        r.player.sounds = false
        await r.online()
        r.command("m", r.move())
        await drainMain()
        await r.time.advance(7_000)
        #expect(r.transport.progresses.map(\.atMs) == [0, 2_000, 4_000, 6_000])
        #expect(r.transport.progresses.allSatisfy { $0.id == "m" && $0.from == "pc" })
        #expect(r.transport.acks.isEmpty, "progress never goes through the command answers")
        await r.until(within: 30_000) { !r.transport.acks.isEmpty }
        let sent = r.transport.progresses.count
        await r.time.advance(10_000)
        #expect(r.transport.progresses.count == sent, "no progress once the start ended")
    }

    @Test func aMoveWithoutGiveUpAtKeepsTheOldBound() async {
        let r = Rig()
        r.player.sounds = false
        await r.online()
        r.command("m", r.move(giveUpIn: nil))
        let spent = await r.until(within: 10_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.code == ConnectErrorCode.targetSlow)
        #expect(spent >= ConnectState.startWaitLoadMs - 50 && spent <= ConnectState.startWaitLoadMs + 100)
        #expect(r.transport.progresses.isEmpty)
    }

    // MARK: Whose play it is

    @Test func aStartFirstPlayingAfter8sIsNotAnExplicitPlay() async {
        let r = Rig()
        r.player.resolveMsPerSong = 9_000
        r.player.unresolved = ["s1"]
        await r.online()
        r.command("m", r.move())
        await r.until(within: 15_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        await r.time.advance(1_000)
        #expect(r.transport.reports.contains { $0.playing })
        #expect(r.transport.reports.allSatisfy { !$0.explicitPlay })
    }

    @Test func aPersonsPlayDuringASlowLookupIsReportedExplicit() async {
        let r = Rig()
        let gate = ConnectGate()
        r.player.lookupGate = gate
        r.player.now = LocalNow(loaded: true, queue: [LocalQueueItem("a")], index: 0)
        await r.online()
        r.command("m", r.move())
        await drainMain()
        await r.time.advance(1_000)
        r.state.personPlayed(newList: true)
        r.player.play()
        await r.time.advance(500)
        #expect(r.transport.reports.contains { $0.playing && $0.explicitPlay })
        gate.open()
    }

    // MARK: The strip

    @Test func aMoveArrivingHereShowsStartingAndOffersNoMoveHere() async {
        let r = Rig()
        let gate = ConnectGate()
        r.player.lookupGate = gate
        await r.online([Self.pc(live: true, playing: true)], others: [ConnectDevice("pc", name: "Home PC", playing: true)])
        #expect(r.offers.offer.kind == "playing")
        r.command("m", r.move())
        await drainMain()
        #expect(r.offers.offer == .moving(nil))
        #expect(r.began == ["m"])
        await r.time.advance(OfferRules.startingWordsMs + 100)
        #expect(r.offers.starting)
        #expect(ConnectStripWords.lines(r.offers.offer, OctoStrings.shared.forLocale(.en), starting: r.offers.starting)?.title
            == "Still starting here...")
        gate.open()
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        #expect(r.offers.offer != .moving(nil))
        #expect(r.offers.offer.kind != "playing", "this device plays it now")
        #expect(r.ended == [.done])
    }

    @Test func aCappedMoveHereSaysThisDeviceTookTooLongInLocalMode() async {
        let r = Rig()
        r.player.sounds = false
        await r.online([Self.pc()])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local,
                                                      action: ConnectLoadTransfer(queueTrackIds: ["s1"], positionMs: 61_000))
        r.offers.tap()
        await r.until(within: 1_000) { r.offers.offer == .moving(nil) && !r.player.played.isEmpty }
        await r.until(within: 29_000) { r.offers.notice != nil }
        #expect(r.offers.notice == nil, "not given up before 30 s")
        await r.until(within: 2_000) { r.offers.notice != nil }
        #expect(r.words(r.offers.notice) == Self.tookTooLongHere)
        #expect(r.player.stops == 1)
        #expect(r.said.isEmpty)
    }

    @Test func aCappedMoveHereSaysThisDeviceTookTooLongInMovedMode() async {
        let r = Rig()
        r.player.sounds = false
        await r.online([Self.pc(live: true, playing: true)], others: [ConnectDevice("pc", name: "Home PC", playing: true)])
        let gate = ConnectGate()
        r.transport.resumeGate = gate
        r.offers.tap()
        await r.until(within: 1_000) { r.transport.resumes.count == 1 }
        r.command("m", r.move(), from: "me")
        await r.until(within: 31_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.code == ConnectErrorCode.targetSlow)
        r.transport.resumeAnswer = ConnectResumeReply(errorCode: ConnectErrorCode.targetSlow)
        gate.open()
        await r.until(within: 1_000) { r.offers.offer != .moving(nil) }
        #expect(r.words(r.offers.notice) == Self.tookTooLongHere)
        #expect(!(r.words(r.offers.notice) ?? "").contains("Home PC"))
        #expect(r.player.stops == 1)
    }

    @Test func cancelStopsTheStartQuietly() async {
        let r = Rig()
        r.player.sounds = false
        await r.online([Self.pc()])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        r.offers.tap()
        await r.until(within: 1_000) { !r.player.played.isEmpty }
        await r.time.advance(5_000)
        #expect(r.offers.offer == .moving(nil))
        r.offers.cancel()
        await r.until(within: 500) { !r.ended.isEmpty }
        #expect(r.ended == [.failed(ConnectErrorCode.superseded)])
        #expect(r.player.stops == 1)
        #expect(!r.player.now.playing)
        #expect(r.offers.notice == nil)
        #expect(r.offers.offer.kind == "last_played")
        await r.time.advance(30_000)
        #expect(r.said.isEmpty)
        #expect(r.offers.notice == nil)
    }

    @Test func cancelOnAControllerDrivenMoveStopsItQuietly() async {
        let r = Rig()
        r.player.sounds = false
        await r.online()
        r.command("m", r.move())
        await drainMain()
        await r.time.advance(5_000)
        #expect(r.offers.offer == .moving(nil))
        r.offers.cancel()
        let spent = await r.until(within: 1_000) { !r.transport.acks.isEmpty }
        #expect(spent <= 100)
        #expect(r.transport.acks.first?.code == ConnectErrorCode.superseded)
        #expect(r.player.stops == 1)
        #expect(r.said.isEmpty)
        #expect(r.offers.notice == nil)
    }

    @Test func aControllersMoveEndingSupersededOrChangedSaysNothing() async {
        let r = Rig()
        await r.online(others: [ConnectDevice("pc", name: "Home PC")])
        for code in [ConnectErrorCode.superseded, ConnectErrorCode.changed] {
            r.transport.transferAnswer = ConnectTransferResult(ok: false, errorCode: code)
            r.state.moveTo("pc")
            await r.until(within: 1_000) { r.state.moving == nil }
        }
        #expect(r.said.isEmpty)
        r.transport.transferAnswer = ConnectTransferResult(ok: false, errorCode: "target_unresponsive")
        r.state.moveTo("pc")
        await r.until(within: 1_000) { r.state.moving == nil }
        #expect(r.said.count == 1)
    }

    // MARK: The server's word on a start

    @Test func aProgressReplyThatTheMoveIsOverStopsTheStartAndOthersChangeNothing() async {
        let r = Rig()
        r.player.sounds = false
        r.transport.progressAnswer = ConnectAckReply(ok: false, errorCode: ConnectErrorCode.unknownCommand)
        await r.online()
        r.command("m", r.move())
        await drainMain()
        await r.time.advance(5_000)
        #expect(r.player.stops == 0)
        #expect(r.transport.acks.isEmpty)
        r.transport.progressAnswer = ConnectAckReply(ok: false, errorCode: ConnectErrorCode.transferExpired)
        let spent = await r.until(within: 3_000) { !r.transport.acks.isEmpty }
        #expect(spent <= 2_100)
        #expect(r.player.stops == 1)
    }

    @Test func aProgressReplyAfterSoundStopsNothing() async {
        let r = Rig()
        let gate = ConnectGate()
        r.transport.progressGate = gate
        r.transport.progressAnswer = ConnectAckReply(ok: false, errorCode: ConnectErrorCode.transferExpired)
        await r.online()
        r.command("m", r.move())
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        #expect(r.transport.progresses.count == 1)
        gate.open()
        await r.time.advance(500)
        #expect(r.player.stops == 0)
        #expect(r.player.quietPauses == 0)
        #expect(r.player.now.playing)
    }

    @Test func aLateExpiryAfterSoundPausesHere() async {
        let r = Rig()
        await r.online()
        r.command("m", r.move())
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        r.expired("h1", move: "m9")
        await r.time.advance(200)
        #expect(r.player.quietPauses == 0, "an expiry for another move pauses nothing")
        #expect(r.player.now.playing)
        r.expired("h2", move: "m")
        await r.time.advance(200)
        #expect(r.player.quietPauses == 1)
        #expect(!r.player.now.playing)
        #expect(r.said.isEmpty)
        r.player.play()
        r.expired("h3", move: "m")
        await r.time.advance(200)
        #expect(r.player.quietPauses == 1, "the same expiry pauses once")
    }

    @Test func aLateExpiryAfterThePersonsOwnPlayPausesNothing() async {
        let r = Rig()
        await r.online()
        r.command("m", r.move())
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        r.state.personPlayed(newList: false)
        r.expired("h1", move: "m")
        await r.time.advance(200)
        #expect(r.player.quietPauses == 0)
        #expect(r.player.now.playing)
    }

    @Test func aPersonsPauseDuringAStartIsAQuietSuperseded() async {
        let r = Rig()
        r.player.sounds = false
        await r.online()
        r.command("m", r.move())
        await drainMain()
        await r.time.advance(4_000)
        #expect(r.offers.offer == .moving(nil))
        r.state.personPaused()
        let spent = await r.until(within: 1_000) { !r.transport.acks.isEmpty }
        #expect(spent <= 100)
        #expect(r.transport.acks.first?.code == ConnectErrorCode.superseded)
        #expect(r.player.stops == 1, "the start's queue goes")
        #expect(!r.player.now.playing)
        #expect(r.offers.offer != .moving(nil))
        await r.time.advance(30_000)
        #expect(r.said.isEmpty)
        #expect(r.offers.notice == nil)
        #expect(r.transport.acks.count == 1)

        r.player.now = LocalNow(loaded: true, playing: true, queue: [LocalQueueItem("a")], index: 0)
        r.state.personPaused()
        await r.time.advance(500)
        #expect(r.player.stops == 1, "a pause with no start in flight stops nothing")
    }

    @Test func cancelWhileTheLookupIsOutPlaysNothing() async {
        for station in [false, true] {
            let r = Rig()
            let gate = ConnectGate()
            r.player.lookupGate = gate
            await r.online()
            var load = r.move()
            if station {
                load.queueTrackIds = []
                load.current = ConnectNowPlaying(kind: ConnectTrackKind.radio, stationId: "st1")
            }
            r.command("m", load)
            await drainMain()
            await r.time.advance(1_000)
            #expect(r.offers.offer == .moving(nil))
            r.offers.cancel()
            let spent = await r.until(within: 1_000) { !r.transport.acks.isEmpty }
            #expect(spent <= 100, "station \(station)")
            #expect(r.transport.acks.first?.code == ConnectErrorCode.superseded, "station \(station)")
            gate.open()
            await r.time.advance(5_000)
            #expect(r.player.played.isEmpty, "station \(station)")
            #expect(!r.player.calls.contains { $0.hasPrefix("station") }, "station \(station)")
            #expect(r.player.now.queue.isEmpty && !r.player.now.loaded, "station \(station)")
            #expect(!r.player.now.playing, "station \(station)")
            #expect(r.player.stops == 0, "station \(station)")
            #expect(r.said.isEmpty, "station \(station)")
        }
    }

    @Test func aMovesStartEndsForTheAppOnlyAfterItsAnswerIsSent() async {
        let r = Rig()
        await r.online()
        r.command("m", r.move())
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        await drainMain()
        #expect(r.order == ["ack", "ended"])

        let slow = Rig()
        slow.player.sounds = false
        await slow.online()
        slow.command("m", slow.move())
        await slow.until(within: 31_000) { !slow.transport.acks.isEmpty }
        await drainMain()
        #expect(slow.order == ["ack", "ended"])
        #expect(slow.ended.first?.errorCode == ConnectErrorCode.targetSlow)
    }

    @Test func aLoadThatDoesNotPlayShowsNoStartAndSendsNoProgress() async {
        let r = Rig()
        await r.online()
        var load = r.move()
        load.play = false
        r.command("m", load)
        await r.until(within: 2_000) { !r.transport.acks.isEmpty }
        #expect(r.transport.acks.first?.ok == true)
        #expect(r.began.isEmpty)
        #expect(r.ended.isEmpty)
        #expect(r.transport.progresses.isEmpty)
        #expect(r.offers.offer != .moving(nil))
        #expect(r.player.played.first?.play == false)
    }

    @Test func aControllersFailedMoveSaysTheTargetsOwnWordsAndWhichDeviceTookTooLong() async {
        let r = Rig()
        await r.online(others: [ConnectDevice("pc", name: "Home PC")])
        var told = ConnectTransferResult(ok: false, errorCode: "not_playable")
        told.message = "That song is not available right now."
        r.transport.transferAnswer = told
        r.state.moveTo("pc")
        await r.until(within: 1_000) { r.state.moving == nil }
        r.transport.transferAnswer = ConnectTransferResult(ok: false, errorCode: "not_playable")
        r.state.moveTo("pc")
        await r.until(within: 1_000) { r.state.moving == nil }
        r.transport.transferAnswer = ConnectTransferResult(ok: false, errorCode: ConnectErrorCode.targetSlow)
        r.state.moveTo("pc")
        await r.until(within: 1_000) { r.state.moving == nil }
        #expect(r.said == ["That song is not available right now.", "Playback couldn't move to Home PC.",
                           "Home PC took too long to start, so the music stayed where it was."])
    }

    // MARK: Away from the screen

    @Test func aStartInFlightKeepsConnectOnInTheBackground() async {
        let r = Rig()
        let gate = ConnectGate()
        r.player.lookupGate = gate
        await r.online()
        let state = r.state!
        Task { @MainActor in _ = await state.startLoad(ConnectLoadTransfer(queueTrackIds: ["s1"], play: true), .local) }
        await drainMain()
        #expect(r.began == [nil])
        r.state.scene(.background)
        await r.time.advance(10_000)
        #expect(r.transport.left == 0)
        #expect(r.state.status == .online)
        await r.time.advance(21_000)
        #expect(r.ended.first?.errorCode == ConnectErrorCode.targetSlow)
        await r.time.advance(3_000)
        #expect(r.transport.left == 1)
        gate.open()
    }

    @Test func aVoiceResumeAnswersTakenAt10sWithTheStartStillRunning() async {
        let r = Rig()
        r.player.sounds = false
        await r.online([Self.pc()])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        let state = r.state!
        var answer: SystemResume?
        Task { @MainActor in answer = await state.systemResume(waitingAtMost: OfferRules.systemWaitCapMs) }
        await r.until(within: OfferRules.systemWaitCapMs - 100) { answer != nil }
        #expect(answer == nil)
        let spent = await r.until(within: 1_000) { answer != nil }
        #expect(answer == .taken)
        #expect(spent <= 200)
        #expect(r.offers.offer == .moving(nil), "the start is still running")
        #expect(r.player.stops == 0)
        await r.until(within: 25_000) { r.offers.notice != nil }
        #expect(r.words(r.offers.notice) == Self.tookTooLongHere, "the strip carries the later failure")
    }

    @Test func aCarRowTapAnswersAt10sWithTheStartStillRunning() async {
        let r = Rig()
        r.player.sounds = false
        await r.online([Self.pc()])
        r.transport.resumeAnswer = ConnectResumeReply(ok: true, mode: ConnectResumeReply.local, action: ConnectLoadTransfer(queueTrackIds: ["s1"]))
        let offers = r.offers
        var done = false
        Task { @MainActor in
            await offers.tap(waitingAtMost: OfferRules.systemWaitCapMs)
            done = true
        }
        await r.until(within: OfferRules.systemWaitCapMs - 100) { done }
        #expect(!done)
        let spent = await r.until(within: 1_000) { done }
        #expect(done)
        #expect(spent <= 200)
        #expect(r.offers.offer == .moving(nil), "the start is still running")
        #expect(r.offers.notice == nil)
        #expect(r.player.stops == 0)
    }
}

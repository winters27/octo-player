// The Connect engine against a pretend server on virtual time, as ConnectControllerTest has it
// for the other apps: the stream's life, sent commands and their answers, commands carried out
// here, steering another device, the choice each row offers, what this device reports, and the
// Connect words in English and Russian.
import Foundation
import Testing
@testable import OctoKit

@MainActor
@Suite struct ConnectEngineTests {
    let pc = ConnectDevice(
        "pc", name: "PC", revision: 5, updatedAtServerMs: 1_000, playing: true, positionMs: 10_000,
        current: ConnectNowPlaying(trackId: "t350", title: "Now", durationMs: 200_000), queueIndex: 350, queueCount: 600, queueRevision: 9,
        queueWindowOffset: 300, queueTrackIds: (300..<700).map { "t\($0)" },
        queueTracks: [ConnectQueueRow(349, "t349"), ConnectQueueRow(350, "t350"), ConnectQueueRow(351, "t351")])

    func snapshot(_ devices: ConnectDevice..., active: String? = "pc", revision: Int64 = 1, serverNow: Int64 = 1_000) -> ConnectEvent {
        .snapshot(ConnectDevices(serverNowMs: serverNow, selfDeviceId: "me", activeDeviceId: active, activeRevision: revision,
                                 devices: [ConnectDevice("me", name: "This")] + devices))
    }

    @MainActor
    final class Rig {
        let time = VirtualTime()
        let transport = FakeConnect()
        var handled: [ConnectCommand] = []
        var controller: ConnectController!

        @MainActor
        init(_ onCommand: @escaping @MainActor (ConnectCommand) async -> ConnectResult = { _ in .done }) {
            let transport = transport
            controller = ConnectController(transport: { transport }, onCommand: { _ in .done }, time: time, random: { 0.5 })
            controller.onCommand = { [weak self] command in
                self?.handled.append(command)
                return await onCommand(command)
            }
        }

        @MainActor
        func remote(_ changes: Box<[RemoteChange]> = Box([]), _ failures: Box<[RemoteFailure]> = Box([])) -> ConnectRemote {
            ConnectRemote(controller: controller, onChange: { changes.value.append($0) }, onFailed: { failures.value.append($0) })
        }
    }

    @MainActor
    final class Box<T> {
        var value: T
        init(_ value: T) { self.value = value }
    }

    @Test func theStreamComesOnlineOnItsSnapshotAndAnUpdateKeepsAQueueItLeftOut() async {
        let r = Rig()
        r.controller.start()
        await drainMain()
        #expect(r.controller.status == .connecting)
        r.transport.send(snapshot(pc))
        await drainMain()
        #expect(r.controller.status == .online)
        #expect(r.controller.view.selfDeviceId == "me")
        var update = pc
        update.queueTrackIds = nil
        update.queueTracks = nil
        update.playing = false
        r.transport.send(.devices(ConnectDevices(serverNowMs: 2_000, activeDeviceId: "pc", activeRevision: 1, devices: [update])))
        await drainMain()
        let kept = r.controller.view.device("pc")
        #expect(kept?.queueTrackIds?.count == 400)
        #expect(kept?.playing == false)
        #expect(r.controller.view.selfDeviceId == "me")
    }

    @Test func rowsThatArriveUnderAnUnchangedQueueRevisionAreTakenAndKeptThroughLaterUpdates() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let remote = r.remote()
        remote.control("pc")
        #expect(remote.snapshot()?.rows.map(\.index) == [349, 350, 351])

        var moved = pc
        moved.queueIndex = 352
        moved.current = ConnectNowPlaying(trackId: "t352", title: "Later", durationMs: 200_000)
        moved.queueTracks = [ConnectQueueRow(351, "t351"), ConnectQueueRow(352, "t352"), ConnectQueueRow(353, "t353")]
        #expect(moved.queueRevision == pc.queueRevision)
        r.transport.send(.devices(ConnectDevices(serverNowMs: 2_000, activeDeviceId: "pc", activeRevision: 1, devices: [moved])))
        await drainMain()
        let taken = remote.snapshot()
        #expect(taken?.rows.map(\.index) == [351, 352, 353])
        #expect(taken.map { $0.rows[$0.rowIndex].trackId } == "t352")

        var stripped = moved
        stripped.queueTrackIds = nil
        stripped.localTrackOffsets = nil
        stripped.queueTracks = nil
        r.transport.send(.devices(ConnectDevices(serverNowMs: 3_000, activeDeviceId: "pc", activeRevision: 1, devices: [stripped])))
        await drainMain()
        #expect(remote.snapshot()?.rows.map(\.index) == [351, 352, 353])
    }

    @Test func aDroppedStreamGoesOfflineFirstThenRetriesWithBackoffAndARefusedSignInStopsForGood() async {
        let r = Rig()
        let seen = Box<[(ConnectStatus, Int)]>([])
        let controller = r.controller!
        controller.addViewListener { seen.value.append((controller.status, $0.devices.count)) }
        controller.start()
        r.transport.send(snapshot(pc))
        r.transport.end()
        await drainMain()
        #expect(controller.status == .offline)
        #expect(seen.value.last.map { $0.0 == .offline && $0.1 == 0 } == true)
        #expect(r.transport.opened == 1)
        await r.time.advance(1_300)
        #expect(r.transport.opened == 2)
        r.transport.fail(OctoError.wrongCredentials("no"))
        await drainMain()
        #expect(controller.status == .stopped)
        #expect(controller.stopReason == .signedOut)
        controller.resume()
        await r.time.advance(60_000)
        #expect(r.transport.opened == 2)
    }

    @Test func aGatewayRefusingTheSignInStopsAsSignedOutAndNeverReconnects() async {
        for status in [401, 403] {
            let r = Rig()
            r.controller.start()
            r.transport.fail(OctoError.http(status))
            await drainMain()
            #expect(r.controller.status == .stopped)
            #expect(r.controller.stopReason == .signedOut)
            #expect(ConnectChoice.listState(r.controller.view, enabled: true, status: r.controller.status, stopReason: r.controller.stopReason)
                == .offline(connecting: false, stopReason: .signedOut))
            await r.time.advance(120_000)
            #expect(r.transport.opened == 1)
        }
    }

    @Test func aRevokedDeviceStopsAndNeverReconnects() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        r.transport.send(.revoked("session_revoked"))
        await drainMain()
        #expect(r.controller.stopReason == .revoked)
        await r.time.advance(120_000)
        #expect(r.transport.opened == 1)
    }

    @Test func aCommandWaitsForItsAnswerGivesUpAfterFourSecondsAndSaysWhyARefusalHappened() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let answered = Task { await r.controller.command("pc", .next) }
        await drainMain()
        let id = r.transport.commands.first?.id ?? ""
        r.transport.send(.commandAck(ConnectCommandAck(id, target: "pc", ok: true)))
        let first = await answered.value
        #expect(first.ok)
        #expect(first.commandId == id)

        let silent = Task { await r.controller.command("pc", .next) }
        await r.time.advance(ConnectController.ackTimeoutMs + 1)
        #expect(await silent.value.errorCode == "timeout")

        r.transport.accept = false
        #expect(await r.controller.command("pc", .next).errorCode == "target_offline")
        r.controller.stop()
        #expect(await r.controller.command("pc", .next).errorCode == "not_connected")
    }

    @Test func commandsHereRunOnceInOrderAreAnsweredToTheirSenderAndASystemPauseIsNotAnswered() async {
        let gate = ConnectGate()
        let order = Box<[String]>([])
        let r = Rig { command in
            if case .playNext = command.action { await gate.wait() }
            order.value.append(command.action.type)
            return .done
        }
        r.controller.start()
        r.transport.send(snapshot(pc))
        func cmd(_ id: String, _ action: ConnectAction) -> ConnectEvent { .command(ConnectCommand(id, from: "phone", name: "Phone", action)) }
        r.transport.send(cmd("a", .playNext(["z"])))
        r.transport.send(cmd("b", .next))
        r.transport.send(cmd("b", .next))
        r.transport.send(cmd("s", .pauseSystem(reason: "transferred", byDeviceName: "PC")))
        await drainMain()
        #expect(order.value == ["pauseSystem"])
        gate.open()
        #expect(await eventually { order.value.count == 3 })
        #expect(order.value == ["pauseSystem", "playNext", "next"])
        #expect(await eventually { r.transport.acks.count == 2 })
        #expect(r.transport.acks.map(\.id) == ["a", "b"])
        #expect(r.transport.acks.allSatisfy { $0.from == "phone" && $0.ok && $0.code == nil })
    }

    @Test func theSeenListForgetsOnlyAfterSixtyFourAndASwitchedAccountForgetsAll() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        for n in 0..<65 { r.transport.send(.command(ConnectCommand("c\(n)", from: "pc", name: "PC", .next))) }
        r.transport.send(.command(ConnectCommand("c1", from: "pc", name: "PC", .next)))
        r.transport.send(.command(ConnectCommand("c0", from: "pc", name: "PC", .next)))
        #expect(await eventually { r.handled.count == 66 })
        await drainMain()
        #expect(r.handled.count == 66)
        await r.controller.switchAccount()
        #expect(r.transport.left == 1)
        #expect(r.controller.status == .off)
    }

    @Test func progressRunsOnThisDevicesClockAndAServerClockThatJumpsNeverMovesTheBar() {
        let anchor = ConnectClock.anchor(pc, serverNowMs: 3_000, monoMs: 100)
        #expect(anchor.positionMs == 12_000)
        #expect(ConnectClock.position(pc, anchor, monoMs: 5_100) == 17_000)
        var skewed = pc
        skewed.updatedAtServerMs = 9_999_999
        #expect(ConnectClock.anchor(skewed, serverNowMs: 3_000, monoMs: 100).positionMs == 10_000)
        #expect(ConnectClock.position(pc, anchor, monoMs: 10_000_000) == 200_000)
        var paused = pc
        paused.playing = false
        #expect(ConnectClock.position(paused, anchor, monoMs: 9_000) == 12_000)
        var gone = pc
        gone.online = false
        #expect(ConnectClock.position(gone, anchor, monoMs: 9_000) == 12_000)
        var fast = pc
        fast.playbackRate = 2
        #expect(ConnectClock.position(fast, ConnectAnchor(12_000, 0), monoMs: 4_750) == 21_500)
    }

    @Test func aSeekShowsAtOnceHoldsUntilTheDeviceCatchesUpAndBatchesToOneCommandPerEightyMs() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let remote = r.remote()
        remote.control("pc")
        for s in 1...10 { remote.seek(Int64(s) * 5_000) }
        #expect(remote.snapshot()?.positionMs == 50_000)
        await r.time.advance(1_000)
        #expect(r.transport.commands.map(\.action) == [.seek(positionMs: 5_000), .seek(positionMs: 50_000)])
        #expect(remote.snapshot()?.positionMs == 51_000)
        await r.time.advance(ConnectClock.seekSettleMs)
        #expect(remote.snapshot()?.positionMs != 52_500)
    }

    @Test func aFailedCommandUndoesItsGuessAndRetriesUnderTheSameIdOrAsThePlayMeant() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let failures = Box<[RemoteFailure]>([])
        let remote = r.remote(Box([]), failures)
        remote.control("pc")
        let pending = Task { await remote.togglePlay() }
        await drainMain()
        #expect(remote.snapshot()?.device.playing == false)
        await r.time.advance(ConnectController.ackTimeoutMs + 1)
        #expect(await pending.value.errorCode == "timeout")
        #expect(remote.snapshot()?.device.playing == true)
        _ = Task { await failures.value.first?.retry?() }
        await drainMain()
        #expect(r.transport.commands.last?.action == .pause)

        r.transport.commands.removeAll()
        let late = Task { await remote.next() }
        await r.time.advance(ConnectController.ackTimeoutMs + 1)
        _ = await late.value
        _ = Task { await failures.value.last?.retry?() }
        await drainMain()
        #expect(r.transport.commands.count == 2)
        #expect(r.transport.commands.first?.id == r.transport.commands.last?.id)
    }

    @Test func controlHoldsThroughThisDevicesOwnDropAndEndsWhenTheDeviceIsGoneAfterReconnecting() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let changes = Box<[RemoteChange]>([])
        let remote = r.remote(changes)
        remote.control("pc")
        _ = remote.snapshot()
        r.transport.end()
        await drainMain()
        #expect(remote.target == "pc")
        let frozen = remote.snapshot()
        #expect(frozen?.reconnecting == true)
        await r.time.advance(1_100)
        #expect(changes.value.last == .reconnecting)
        #expect((remote.snapshot()?.positionMs ?? frozen?.positionMs) == frozen?.positionMs)
        r.transport.send(snapshot())
        await drainMain()
        #expect(remote.target == "pc")
        await r.time.advance(ConnectRemote.lostAfterMs)
        #expect(remote.target == nil)
        #expect(changes.value.last == .lost(RemoteLost(base: nil, deviceId: "pc", name: "PC")))
    }

    @Test func controlIsHandedBackAfterTenMinutesPausedOrFiveAwayWhilePaused() async {
        let r = Rig()
        r.controller.start()
        var paused = pc
        paused.playing = false
        r.transport.send(snapshot(paused))
        await drainMain()
        let changes = Box<[RemoteChange]>([])
        let remote = r.remote(changes)
        remote.control("pc")
        await r.time.advance(ConnectRemote.idleUnlatchMs - 60_000)
        #expect(remote.target == "pc")
        await r.time.advance(120_000)
        #expect(remote.target == nil)
        #expect(changes.value.last == .handedBack("pc", "PC"))

        remote.control("pc")
        remote.setAway(true)
        await r.time.advance(ConnectRemote.awayUnlatchMs + ConnectRemote.unlatchCheckMs)
        #expect(remote.target == nil)
    }

    @Test func aLongListPlaysOnTheOtherDeviceFromTheTappedSong() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let remote = r.remote()
        remote.control("pc")
        _ = Task { await remote.playTracks((0..<1_000).map { "s\($0)" }, start: 450) }
        await drainMain()
        guard case .playTracks(let ids, let start, _, _, _)? = r.transport.commands.first?.action else {
            Issue.record("no playTracks sent")
            return
        }
        #expect(ids.count == 400)
        #expect(ids[start] == "s450")
        #expect(remote.upcomingIds() == ["t351"] + (352..<700).map { "t\($0)" })
    }

    @Test func eachRowOffersTheRightTap() {
        func choice(_ d: ConnectDevice, selfPlaying: Bool = false, selfLoaded: Bool? = nil, target: String? = nil, active: String? = nil) -> ConnectTap {
            ConnectChoice.forRow(d, selfId: "me", activeId: active, selfPlaying: selfPlaying, selfLoaded: selfLoaded ?? selfPlaying, targetId: target).tap
        }
        var paused = pc
        paused.playing = false
        var empty = paused
        empty.current = nil
        var gone = pc
        gone.online = false
        #expect(choice(pc) == .control)
        #expect(choice(paused) == .control)
        #expect(choice(pc, selfPlaying: true) == .choose)
        #expect(choice(pc, selfPlaying: false, selfLoaded: true) == .control)
        #expect(choice(paused, selfPlaying: true) == .control)
        #expect(choice(paused, selfLoaded: true) == .control)
        #expect(choice(pc, selfPlaying: true, target: "tv") == .control)
        #expect(choice(empty, selfLoaded: true) == .moveThere)
        #expect(choice(gone) == ConnectTap.none)
        #expect(choice(pc, target: "pc") == ConnectTap.none)
        #expect(choice(ConnectDevice("me"), active: "pc") == .moveHere)
        #expect(choice(ConnectDevice("me"), selfPlaying: true, active: "me") == ConnectTap.none)
        let view = ConnectView(selfDeviceId: "me", activeDeviceId: "pc")
        #expect(ConnectChoice.moveSource(view, targetId: nil, selfPlaying: true, selfLoaded: true) == "me")
        #expect(ConnectChoice.moveSource(view, targetId: nil, selfPlaying: false, selfLoaded: false) == "pc")
        #expect(ConnectChoice.moveSource(view, targetId: "tv", selfPlaying: true, selfLoaded: true) == "tv")
    }

    @Test func reportsCarryTheQueueOnlyWhenItChangedAndSayWhenPlayWasPressedHere() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let box = Box(LocalPlayback(queue: (0..<3).map { LocalQueueItem("a\($0)", kind: $0 == 2 ? "local" : "library") }, index: 0))
        let publisher = ConnectPublisher(
            controller: r.controller, snapshot: { box.value }, about: { DeviceAbout(name: "Phone", platform: "ios", appVersion: "1.18") },
            capabilities: { ConnectCapabilities(canReceivePlayback: true) }, enabled: { true }, pauseWhenElsewhere: { true },
            onPausedElsewhere: { _ in })
        var snap = box.value
        func change() {
            box.value = snap
            publisher.changed(snap)
        }
        snap.playing = true
        change()
        await drainMain()
        let first = r.transport.reports.last
        #expect(first?.explicitPlay == true)
        #expect(first?.queueTrackIds == ["a0", "a1", "a2"])
        #expect(first?.localTrackOffsets == [2])
        #expect(first?.queueTracks?[2].playableRemotely == false)
        snap.volume = 0.4
        change()
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == 2)
        #expect(r.transport.reports.last?.queueTrackIds == nil)
        publisher.markRemoteStart()
        snap.playing = false
        change()
        snap.playing = true
        change()
        await drainMain()
        #expect(r.transport.reports.last?.explicitPlay == false)
        r.time.wallBase = 5_000
        snap.queue.reverse()
        change()
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect((r.transport.reports.last?.queueRevision ?? 0) >= 5_000)
    }

    private func publisher(_ r: Rig, _ box: Box<LocalPlayback>, capabilities: Box<ConnectCapabilities> = Box(ConnectCapabilities())) -> ConnectPublisher {
        ConnectPublisher(
            controller: r.controller, snapshot: { box.value }, about: { DeviceAbout(name: "Phone", platform: "ios", appVersion: "1.18") },
            capabilities: { capabilities.value }, enabled: { true }, pauseWhenElsewhere: { true }, onPausedElsewhere: { _ in })
    }

    @Test func aQueueReportThatFailedToSendIsCarriedAgainByTheNextReport() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let box = Box(LocalPlayback(queue: [LocalQueueItem("a0"), LocalQueueItem("a1")], index: 0))
        let publisher = publisher(r, box)
        r.transport.reportFailures = 1
        box.value.playing = true
        publisher.changed(box.value)
        await drainMain()
        #expect(r.transport.failedReports.first?.queueTrackIds == ["a0", "a1"])
        #expect(r.transport.reports.isEmpty)
        box.value.volume = 0.3
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == 1)
        #expect(r.transport.reports.last?.queueTrackIds == ["a0", "a1"])
        box.value.volume = 0.4
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == 2)
        #expect(r.transport.reports.last?.queueTrackIds == nil)
    }

    @Test func aChangeInWhatThisDeviceCanDoIsReported() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let box = Box(LocalPlayback())
        let can = Box(ConnectCapabilities(canReceivePlayback: true, canControlVolume: true))
        let publisher = publisher(r, box, capabilities: can)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.last?.capabilities?.canControlVolume == true)
        let before = r.transport.reports.count
        can.value.canControlVolume = false
        publisher.changed()
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == before + 1)
        #expect(r.transport.reports.last?.capabilities?.canControlVolume == false)
    }

    @Test func aSongsLengthBecomingKnownIsReportedOnceAndAWobbleInItIsNot() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc))
        await drainMain()
        let box = Box(LocalPlayback(queue: [LocalQueueItem("x1")], index: 0))
        box.value.current = ConnectNowPlaying(trackId: "x1", title: "Outside")
        let publisher = publisher(r, box)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.last?.current?.durationMs == 0)
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        let settled = r.transport.reports.count
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == settled)
        box.value.current?.durationMs = 213_000
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.last?.current?.durationMs == 213_000)
        let sent = r.transport.reports.count
        box.value.current?.durationMs = 213_400
        publisher.changed(box.value)
        await r.time.advance(ConnectPublisher.debounceMs + 1)
        #expect(r.transport.reports.count == sent)
    }

    @Test func afterADropADeviceThatTookOverPausesThisOneUnlessPlayWasPressedHereOffline() async {
        let r = Rig()
        r.controller.start()
        let paused = Box<[String]>([])
        let publisher = ConnectPublisher(
            controller: r.controller, snapshot: { LocalPlayback(playing: true) }, about: { DeviceAbout(name: "Phone", platform: "ios", appVersion: "1") },
            capabilities: { ConnectCapabilities() }, enabled: { true }, pauseWhenElsewhere: { true }, onPausedElsewhere: { paused.value.append($0) })
        r.transport.send(snapshot(pc, active: "me", revision: 4))
        r.transport.send(.devices(ConnectDevices(serverNowMs: 0, activeDeviceId: "pc", activeRevision: 5, devices: [pc])))
        await drainMain()
        #expect(paused.value.isEmpty)
        r.transport.send(snapshot(pc, active: "pc", revision: 6))
        await drainMain()
        #expect(paused.value == ["PC"])
        publisher.stop()
    }

    @Test func songsLeftBehindReadRightInEnglishAndRussian() {
        let en = OctoStrings.shared.forLocale(.en)
        let ru = OctoStrings.shared.forLocale(.ru)
        #expect(en.plural("connect.songs_stayed", count: 1, ["device": "PC"]) == "1 song stayed on PC.")
        #expect(en.plural("connect.songs_stayed", count: 3, ["device": "PC"]) == "3 songs stayed on PC.")
        #expect(ru.plural("connect.songs_stayed", count: 1, ["device": "PC"]) == "1 песня осталась на устройстве «PC».")
        #expect(ru.plural("connect.songs_stayed", count: 3, ["device": "PC"]) == "3 песни остались на устройстве «PC».")
        #expect(ru.plural("connect.songs_stayed", count: 5, ["device": "PC"]) == "5 песен остались на устройстве «PC».")
        #expect(ru.plural("connect.songs_stayed", count: 21, ["device": "PC"]) == "21 песня осталась на устройстве «PC».")
        #expect(en.get("connect.controlling_device", ["device": "PC"]) == "Controlling PC")
    }

    @Test func playSeparatelyNeverSendsExplicitPlayOrClaimsPlayback() async {
        let r = Rig()
        r.controller.start()
        r.transport.send(snapshot(pc, active: "pc", revision: 4))
        await drainMain()
        let box = Box(LocalPlayback(queue: [LocalQueueItem("a0")], index: 0))
        let pauseElsewhere = Box(false)
        let paused = Box<[String]>([])
        let publisher = ConnectPublisher(
            controller: r.controller, snapshot: { box.value }, about: { DeviceAbout(name: "Phone", platform: "ios", appVersion: "1.18") },
            capabilities: { ConnectCapabilities(canReceivePlayback: true) }, enabled: { true }, pauseWhenElsewhere: { pauseElsewhere.value },
            onPausedElsewhere: { paused.value.append($0) })

        box.value.playing = true
        publisher.changed(box.value)
        await drainMain()
        #expect(r.transport.reports.last?.playing == true)
        #expect(r.transport.reports.last?.explicitPlay == false)

        publisher.claimPlayback()
        await drainMain()
        #expect(r.transport.reports.allSatisfy { !$0.explicitPlay })

        // Playing while offline then reconnecting with Play separately on never sends explicitPlay.
        r.transport.end()
        await drainMain()
        #expect(!r.controller.isOnline)
        box.value.playing = false
        publisher.changed(box.value)
        box.value.playing = true
        publisher.changed(box.value)
        await r.time.advance(1_100)
        r.transport.send(snapshot(pc, active: "pc", revision: 5))
        await drainMain()
        #expect(r.controller.isOnline)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.last?.playing == true)
        #expect(r.transport.reports.allSatisfy { !$0.explicitPlay })

        // A pending claim set before turning Play separately on is cleared rather than sent.
        pauseElsewhere.value = true
        r.transport.end()
        await drainMain()
        #expect(!r.controller.isOnline)
        publisher.claimPlayback()
        pauseElsewhere.value = false
        await r.time.advance(1_100)
        r.transport.send(snapshot(pc, active: "pc", revision: 6))
        await drainMain()
        #expect(r.controller.isOnline)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.allSatisfy { !$0.explicitPlay })

        // Turning Play separately off restores explicitPlay on the next play press.
        pauseElsewhere.value = true
        box.value.playing = false
        publisher.changed(box.value)
        box.value.playing = true
        publisher.changed(box.value)
        await drainMain()
        #expect(r.transport.reports.last?.explicitPlay == true)
        #expect(paused.value.isEmpty)
        publisher.stop()
    }

    @Test func playSeparatelyAdvancesRevisionOnDeltaSoTurningOffLaterNeverCausesPhantomPause() async {
        let r = Rig()
        r.controller.start()
        let pauseElsewhere = Box(true)
        let paused = Box<[String]>([])
        let publisher = ConnectPublisher(
            controller: r.controller, snapshot: { LocalPlayback(playing: true) }, about: { DeviceAbout(name: "Phone", platform: "ios", appVersion: "1.18") },
            capabilities: { ConnectCapabilities() }, enabled: { true }, pauseWhenElsewhere: { pauseElsewhere.value },
            onPausedElsewhere: { paused.value.append($0) })

        // Active here at rev 5 while Play separately is off.
        r.transport.send(snapshot(pc, active: "me", revision: 5))
        await drainMain()
        #expect(paused.value.isEmpty)

        // Turn Play separately on; PC takes over on a delta frame (rev 6).
        pauseElsewhere.value = false
        r.transport.send(.devices(ConnectDevices(serverNowMs: 2_000, activeDeviceId: "pc", activeRevision: 6, devices: [pc])))
        await drainMain()
        #expect(paused.value.isEmpty)

        // Turn Play separately back off and reconnect with a full snapshot still at rev 6: no phantom pause.
        pauseElsewhere.value = true
        r.transport.send(snapshot(pc, active: "pc", revision: 6))
        await drainMain()
        #expect(paused.value.isEmpty)
        publisher.stop()
    }

    @Test func pillShowsPlayingSeparatelyWhileLocalPlaysWithOtherDeviceActive() {
        let en = OctoStrings.shared.forLocale(.en)
        let view = ConnectView(selfDeviceId: "me", activeDeviceId: "pc", devices: [ConnectDevice("me"), pc])
        let separateWithPc = ConnectStripWords.pill(view, controlled: nil, movingTo: nil, localPlaying: true, playSeparately: true, en)
        #expect(separateWithPc == PillLook(text: "Playing separately", lit: true))
        let normalWithPc = ConnectStripWords.pill(view, controlled: nil, movingTo: nil, localPlaying: true, playSeparately: false, en)
        #expect(normalWithPc == PillLook(text: "This device", lit: false))
        let idleWithPc = ConnectStripWords.pill(view, controlled: nil, movingTo: nil, localPlaying: false, playSeparately: true, en)
        #expect(idleWithPc == PillLook(text: "Playing on PC", lit: true))

        // Another device playing separately keeps activeDeviceId on self; pill still detects it.
        let pcSeparate = ConnectView(selfDeviceId: "me", activeDeviceId: "me", devices: [ConnectDevice("me"), pc])
        let idlePeerSeparate = ConnectStripWords.pill(pcSeparate, controlled: nil, movingTo: nil, localPlaying: false, playSeparately: false, en)
        #expect(idlePeerSeparate == PillLook(text: "Playing on PC", lit: true))
        let bothSeparate = ConnectStripWords.pill(pcSeparate, controlled: nil, movingTo: nil, localPlaying: true, playSeparately: true, en)
        #expect(bothSeparate == PillLook(text: "Playing separately", lit: true))
    }

    @Test func theVolumeKeepsMuteApartFromItsLevel() {
        let muted = VolumeLevel(0.6).set(0)
        #expect(muted.muted && muted.comeBackTo == 0.6)
        #expect(muted.step(-0.05) == muted)
        let back = muted.step(0.05)
        #expect(!back.muted && back.level == 0.15)
        #expect(VolumeLevel(0.1).set(0).step(0.05).level == 0.1)
    }
}

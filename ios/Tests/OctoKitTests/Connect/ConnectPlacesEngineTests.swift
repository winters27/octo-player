// octoConnect 2 in the iPhone engine against a pretend server on virtual time: places on the
// wire, the stale frame that reconnects at once, a late move to this device refused while a move
// asked from here still moves, a move the server forgot claiming the music, reports that beat 20 s
// playing and a minute paused with the list's start and music played offline, and a lost
// controlled device keeping its place.
import Foundation
import Testing
@testable import OctoKit

@MainActor
@Suite struct ConnectPlacesEngineTests {
    @MainActor
    final class Rig {
        let time = VirtualTime()
        let transport = FakeConnect()
        var controller: ConnectController!
        var handled: [ConnectCommand] = []

        init() {
            let transport = transport
            controller = ConnectController(transport: { transport }, onCommand: { _ in .done }, time: time, random: { 0.5 })
            controller.onCommand = { [weak self] command in
                self?.handled.append(command)
                return .done
            }
        }

        func snapshot(_ devices: [ConnectDevice] = [], places: [ConnectPlace]? = nil, serverNow: Int64 = 1_000) -> ConnectEvent {
            .snapshot(ConnectDevices(serverNowMs: serverNow, selfDeviceId: "me", activeDeviceId: nil, activeRevision: 1,
                                     devices: [ConnectDevice("me", name: "iPhone", baseDeviceId: "x_me")] + devices, selfBaseDeviceId: "x_me",
                                     places: places))
        }

        func online(_ devices: [ConnectDevice] = [], places: [ConnectPlace]? = nil) async {
            controller.start()
            transport.send(snapshot(devices, places: places))
            _ = await eventually { self.controller.status == .online }
        }
    }

    final class Box<T>: @unchecked Sendable {
        var value: T
        init(_ value: T) { self.value = value }
    }

    // MARK: Wire

    @Test func placesAbsentIsNilEmptyIsEmptyAndABadRowIsSkipped() throws {
        func read(_ json: String) throws -> ConnectDevices { try JSONDecoder().decode(ConnectDevices.self, from: Data(json.utf8)) }
        #expect(try read(#"{"devices":[]}"#).places == nil)
        #expect(try read(#"{"places":[]}"#).places == [])
        let mixed = try read(#"""
        {"selfBaseDeviceId":"x_me","placesUnavailable":false,"devices":[{"deviceId":"c1","baseDeviceId":"x_pc"}],"places":[
          {"baseDeviceId":"x_pc","deviceId":"c1","name":"PC","live":true,"playing":true,"session":5,"playedAtServerMs":9,
           "positionMs":1200,"positionAtServerMs":8,"current":{"trackId":"s1","title":"One"},"queueCount":3},
          {"baseDeviceId":"","current":{"trackId":"s2"}},
          {"baseDeviceId":"x_tv"},
          "not a row"
        ]}
        """#)
        #expect(mixed.selfBaseDeviceId == "x_me")
        #expect(mixed.devices.first?.baseDeviceId == "x_pc")
        #expect(mixed.places?.count == 1)
        #expect(mixed.places?.first?.trackId == "s1")
        #expect(mixed.places?.first?.positionAtServerMs == 8)
        #expect(try read(#"{"placesUnavailable":true}"#).placesUnavailable)
    }

    @Test func theNewFieldsGoOutAndComeInAsTheContractNamesThem() throws {
        var report = ConnectReport(name: "iPhone", playing: true)
        report.heartbeatMs = 20_000
        report.listSerial = 1_700_000_000_000
        report.playedOffline = true
        report.playedOfflineAtServerMs = 1_234
        let text = String(data: try JSONEncoder().encode(report), encoding: .utf8) ?? ""
        #expect(text.contains(#""heartbeatMs":20000"#))
        #expect(text.contains(#""listSerial":1700000000000"#))
        #expect(text.contains(#""playedOffline":true"#))
        #expect(text.contains(#""playedOfflineAtServerMs":1234"#))
        let quiet = String(data: try JSONEncoder().encode(ConnectReport(name: "iPhone")), encoding: .utf8) ?? ""
        #expect(!quiet.contains("playedOffline"))
        #expect(!quiet.contains("listSerial"))

        let frame = #"{"commandId":"k1","fromDeviceId":"me","serverNowMs":5,"action":{"type":"loadTransfer","queueTrackIds":["a"],"positionMs":10,"positionAtServerMs":4}}"#
        guard case .command(let command)? = ConnectEvent.parse(name: "command", data: frame), case .loadTransfer(let load) = command.action else {
            Issue.record("no loadTransfer read")
            return
        }
        #expect(load.positionAtServerMs == 4)
        let pause = #"{"commandId":"k2","action":{"type":"pauseSystem","reason":"transfer_expired","commandId":"k1"}}"#
        guard case .command(let stop)? = ConnectEvent.parse(name: "command", data: pause) else {
            Issue.record("no pauseSystem read")
            return
        }
        #expect(stop.action == .pauseSystem(reason: "transfer_expired", byDeviceName: nil, commandId: "k1"))
        #expect(ConnectEvent.parse(name: "stale", data: #"{"reason":"stale"}"#) == .stale("stale"))

        let local = try JSONDecoder().decode(ConnectResumeReply.self, from: Data(#"""
        {"ok":true,"mode":"local","action":{"type":"loadTransfer","queueTrackIds":["s1","s2"],"startIndex":1,"positionMs":61000,"positionAtServerMs":null}}
        """#.utf8))
        #expect(local.mode == ConnectResumeReply.local)
        #expect(local.action?.queueTrackIds == ["s1", "s2"])
        #expect(local.action?.positionAtServerMs == nil)
        #expect(listsConnect(["octoConnect:1", "octoConnect:2"], version: 2))
        #expect(!listsConnect(["octoConnect:1"], version: 2))
    }

    // MARK: Controller

    @Test func aStaleFrameReconnectsWithin300ms() async {
        let r = Rig()
        await r.online()
        #expect(r.transport.opened == 1)
        r.transport.send(.stale("stale"))
        await r.time.advance(300)
        #expect(await eventually { r.transport.opened == 2 })
    }

    @Test func aLateMoveToThisDeviceAfterItsRequestWasCancelledIsRefused() async {
        let r = Rig()
        await r.online()
        let load = ConnectAction.loadTransfer(ConnectLoadTransfer(queueTrackIds: ["s1"]))
        r.transport.send(.command(ConnectCommand("late", from: "me", name: "iPhone", load)))
        #expect(await eventually { r.transport.acks.count == 1 })
        #expect(r.transport.acks.first?.code == ConnectErrorCode.superseded)
        #expect(r.handled.isEmpty)
    }

    @Test func moveHereFromTheControllingStripStillMoves() async {
        let r = Rig()
        await r.online([ConnectDevice("pc", name: "PC", playing: true)])
        let gate = ConnectGate()
        r.transport.transferGate = gate
        let reply = Task { await r.controller.transfer(to: "me", from: "pc") }
        await drainMain()
        #expect(r.controller.selfMoveInFlight)
        r.transport.send(.command(ConnectCommand("move", from: "me", name: "iPhone", .loadTransfer(ConnectLoadTransfer(queueTrackIds: ["s1"])))))
        #expect(await eventually { r.handled.count == 1 })
        #expect(r.transport.acks.first?.ok == true)
        gate.open()
        _ = await reply.value
        #expect(!r.controller.selfMoveInFlight)
    }

    @Test func aMoveTheServerForgotClaimsTheMusicUntilAPlayingReport() async {
        let r = Rig()
        await r.online()
        let playing = Box(LocalPlayback(playing: true))
        let publisher = ConnectPublisher(
            controller: r.controller, snapshot: { playing.value }, about: { DeviceAbout(name: "iPhone", platform: "ios", appVersion: "1") },
            capabilities: { ConnectCapabilities() }, enabled: { true }, pauseWhenElsewhere: { true }, onPausedElsewhere: { _ in })
        r.transport.ackAnswer = ConnectAckReply(errorCode: ConnectErrorCode.unknownCommand)
        r.transport.send(.command(ConnectCommand("m", from: "pc", name: "PC", .loadTransfer(ConnectLoadTransfer(queueTrackIds: ["s1"])))))
        #expect(await eventually { r.transport.reports.contains { $0.explicitPlay } })
        let claimed = r.transport.reports.count
        publisher.ticked(LocalPlayback(playing: true))
        r.time.wallBase += 10_000
        publisher.ticked(LocalPlayback(playing: true))
        await drainMain()
        #expect(r.transport.reports.count > claimed)
        #expect(r.transport.reports.last?.explicitPlay == false)
        publisher.stop()
    }

    // MARK: Publisher

    func publisher(_ r: Rig, _ box: Box<LocalPlayback>) -> ConnectPublisher {
        ConnectPublisher(controller: r.controller, snapshot: { box.value }, about: { DeviceAbout(name: "iPhone", platform: "ios", appVersion: "1") },
                         capabilities: { ConnectCapabilities() }, enabled: { true }, pauseWhenElsewhere: { true }, onPausedElsewhere: { _ in })
    }

    @Test func reportsBeatEvery20sPlayingAndEveryMinutePausedSayingWhichAndWhenTheListBegan() async {
        let r = Rig()
        await r.online()
        let box = Box(LocalPlayback(playing: false))
        let publisher = publisher(r, box)
        publisher.listStarted()
        publisher.connected()
        await drainMain()
        let start = r.transport.reports.count
        #expect(r.transport.reports.last?.heartbeatMs == 60_000)
        #expect(r.transport.reports.last?.listSerial == r.time.wallMs())
        await r.time.advance(59_000)
        #expect(r.transport.reports.count == start)
        await r.time.advance(1_000)
        #expect(r.transport.reports.count == start + 1)
        box.value.playing = true
        publisher.changed(box.value)
        await drainMain()
        let playingFrom = r.transport.reports.count
        #expect(r.transport.reports.last?.heartbeatMs == 20_000)
        await r.time.advance(20_000)
        #expect(r.transport.reports.count == playingFrom + 1)
        await r.time.advance(20_000)
        #expect(r.transport.reports.count == playingFrom + 2)
        publisher.stop()
    }

    @Test func musicPlayedWhileNotConnectedIsReportedWithItsTimeOnTheServersClock() async {
        let r = Rig()
        await r.online()
        let box = Box(LocalPlayback(playing: false))
        let publisher = publisher(r, box)
        r.transport.end()
        #expect(await eventually { r.controller.status == .offline })
        box.value.playing = true
        publisher.changed(box.value)
        r.time.wallBase += 5_000
        publisher.ticked(box.value)
        let lastPlayedWall = r.time.wallMs()
        r.transport.send(r.snapshot(serverNow: 50_000))
        await r.time.advance(1_100)
        #expect(await eventually { r.controller.status == .online })
        let wallAtView = r.time.wallMs() - 100
        publisher.connected()
        await drainMain()
        let sent = r.transport.reports.first { $0.playedOffline }
        #expect(sent != nil)
        #expect(sent?.playedOfflineAtServerMs == lastPlayedWall + 50_000 - wallAtView)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.last?.playedOffline == false)
        publisher.stop()
    }

    @Test func aLocalStartClaimsPlaybackUntilAPlayingReportIsAccepted() async {
        let r = Rig()
        await r.online()
        let box = Box(LocalPlayback(playing: false))
        let publisher = publisher(r, box)
        publisher.claimPlayback()
        await drainMain()
        #expect(r.transport.reports.isEmpty)
        publisher.markRemoteStart()
        box.value.playing = true
        publisher.changed(box.value)
        await drainMain()
        #expect(r.transport.reports.last?.explicitPlay == true)
        publisher.connected()
        await drainMain()
        #expect(r.transport.reports.last?.explicitPlay == false)
        publisher.stop()
    }

    // MARK: Remote

    @Test func losingATargetOffersPlayHereAtItsRowPlace() async {
        let r = Rig()
        let pc = ConnectDevice("pc", name: "PC", playing: true, baseDeviceId: "x_pc")
        await r.online([pc])
        let changes = Box<[RemoteChange]>([])
        let remote = ConnectRemote(controller: r.controller, onChange: { changes.value.append($0) })
        remote.control("pc")
        let row = ConnectPlace(baseDeviceId: "x_pc", name: "PC", live: false, session: 4, playedAtServerMs: 900, positionMs: 61_000,
                               current: ConnectNowPlaying(trackId: "s1", title: "Nightcall"))
        r.transport.send(.devices(ConnectDevices(serverNowMs: 2_000, selfDeviceId: "me", devices: [ConnectDevice("me"), pc], places: [row])))
        await drainMain()
        #expect(remote.target == nil)
        #expect(changes.value.last == .lost(RemoteLost(base: "x_pc", deviceId: "pc", name: "PC", trackId: "s1", title: "Nightcall", positionMs: 61_000)))
    }

    @Test func aTargetMissingFiveSecondsWhileOnlineIsLostAndAPlaceLessOneOffersNoPlayHere() async {
        let r = Rig()
        let pc = ConnectDevice("pc", name: "PC", playing: true, baseDeviceId: "x_pc")
        await r.online([pc], places: [])
        let changes = Box<[RemoteChange]>([])
        let remote = ConnectRemote(controller: r.controller, onChange: { changes.value.append($0) })
        remote.control("pc")
        _ = remote.snapshot()
        r.transport.send(.devices(ConnectDevices(serverNowMs: 2_000, selfDeviceId: "me", devices: [ConnectDevice("me")])))
        await drainMain()
        await r.time.advance(4_900)
        #expect(remote.target == "pc")
        await r.time.advance(200)
        #expect(remote.target == nil)
        guard case .lost(let lost)? = changes.value.last else {
            Issue.record("not lost")
            return
        }
        #expect(!lost.canPlayHere)
        #expect(lost.name == "PC")
    }

    @Test func ownDropIsNotLost() async {
        let r = Rig()
        await r.online([ConnectDevice("pc", name: "PC", playing: true, baseDeviceId: "x_pc")])
        let changes = Box<[RemoteChange]>([])
        let remote = ConnectRemote(controller: r.controller, onChange: { changes.value.append($0) })
        remote.control("pc")
        r.transport.end()
        await r.time.advance(30_000)
        #expect(remote.target == "pc")
        #expect(!changes.value.contains { if case .lost = $0 { true } else { false } })
    }

    @Test func ownRevocationIsNotLost() async {
        let r = Rig()
        await r.online([ConnectDevice("pc", name: "PC", playing: true, baseDeviceId: "x_pc")])
        let changes = Box<[RemoteChange]>([])
        let remote = ConnectRemote(controller: r.controller, onChange: { changes.value.append($0) })
        remote.control("pc")
        r.transport.fail(OctoError.http(401))
        #expect(await eventually { r.controller.status == .stopped })
        await r.time.advance(10_000)
        #expect(remote.target == nil)
        #expect(!changes.value.contains { if case .lost = $0 { true } else { false } })
    }

    @Test func liveControlledPositionKeepsMovingWithoutEvents() async {
        let r = Rig()
        let pc = ConnectDevice("pc", name: "PC", updatedAtServerMs: 1_000, playing: true, positionMs: 10_000,
                               current: ConnectNowPlaying(trackId: "t", durationMs: 600_000))
        await r.online([pc])
        let remote = ConnectRemote(controller: r.controller)
        remote.control("pc")
        let first = remote.snapshot()?.positionMs ?? 0
        await r.time.advance(120_000)
        #expect((remote.snapshot()?.positionMs ?? 0) - first == 120_000)
    }
}

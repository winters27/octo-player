// Octo Connect on the iPhone, whole, with a pretend player and server on virtual time: a move
// taken over plays, carries its sleep timer, saves the queue once and says what stayed behind; a
// move that came too late never starts; the server's pauses are quiet where they must be; queue
// edits against an older queue are refused; volume follows the shared rules; a press of play here
// ends control; and signing out leaves at once.
import Foundation
import Testing
@testable import OctoKit

@MainActor
@Suite struct ConnectStateTests {
    @MainActor
    final class Rig {
        let time = VirtualTime()
        let transport = FakeConnect()
        let player = FakeConnectPlayer()
        let volume = FakeConnectVolume()
        var prefs = ConnectPrefs()
        var said: [String] = []
        var state: ConnectState!

        init() {
            state = ConnectState(player: player, volume: volume, prefs: { [weak self] in self?.prefs ?? ConnectPrefs(enabled: false) },
                                 hooks: ConnectHooks(say: { [weak self] line, _, _ in self?.said.append(line) }, defaultName: { "iPhone" }),
                                 appVersion: "1.18.0", time: time, leaveGraceMs: 2_000, random: { 0.5 })
            state.strings = { OctoStrings.shared.forLocale(.en) }
            player.state = state
        }

        func online(_ others: ConnectDevice..., active: String? = nil, serverNow: Int64 = 50_000) async {
            await state.follow(ConnectAccount(key: "a", supported: true, transport: transport))
            transport.send(.snapshot(ConnectDevices(serverNowMs: serverNow, selfDeviceId: "me", activeDeviceId: active, activeRevision: 1,
                                                    devices: [ConnectDevice("me", name: "iPhone")] + others)))
            _ = await eventually { self.state.status == .online }
        }

        func command(_ id: String, _ action: ConnectAction, serverNow: Int64 = 50_000) {
            transport.send(.command(ConnectCommand(id, from: "pc", name: "PC", serverNowMs: serverNow, action)))
        }
    }

    @Test func aMoveTakenOverPlaysCarriesItsTimerSavesTheQueueOnceAndSaysWhatStayedBehind() async {
        let r = Rig()
        await r.online()
        let load = ConnectLoadTransfer(queueTrackIds: ["s1", "s2", "s3"], queueTracks: [ConnectQueueRow(1, "s2", title: "Two")], startIndex: 1,
                                       positionMs: 64_000, play: true, repeatMode: ConnectRepeat.all,
                                       sleepTimer: ConnectSleepTimer(kind: ConnectSleepTimer.time, endsAtServerMs: 50_000 + 600_000),
                                       fromDeviceName: "PC", skippedLocalCount: 2, expiresAtServerMs: 52_500)
        r.command("m1", .loadTransfer(load))
        #expect(await eventually { r.transport.acks.count == 1 })
        #expect(r.transport.acks.first?.ok == true)
        #expect(r.transport.acks.first?.from == "pc")
        #expect(r.player.played.first?.start == 1)
        #expect(r.player.played.first?.positionMs == 64_000)
        #expect(r.player.played.first?.rows[1]?.title == "Two")
        #expect(r.player.saves == 1)
        #expect(r.player.sleepMs == 600_000)
        #expect(r.said.contains("2 songs stayed on PC."))
    }

    @Test func aMoveThatArrivesTooLateNeverStarts() async {
        let r = Rig()
        await r.online()
        r.command("late", .loadTransfer(ConnectLoadTransfer(queueTrackIds: ["s1"], expiresAtServerMs: 49_000)))
        #expect(await eventually { r.transport.acks.count == 1 })
        #expect(r.transport.acks.first?.ok == false)
        #expect(r.transport.acks.first?.code == "transfer_expired")
        #expect(r.player.played.isEmpty)
        #expect(r.player.saves == 0)
    }

    @Test func theServersPausesAreQuietSaveNoQueueAndFollowThePauseSetting() async {
        let r = Rig()
        await r.online()
        r.player.now.playing = true
        r.command("p1", .pauseSystem(reason: ConnectState.reasonExpired, byDeviceName: "PC"))
        #expect(await eventually { r.player.quietPauses == 1 })
        #expect(r.said.isEmpty)

        r.player.now.playing = true
        r.prefs.pauseWhenElsewhere = false
        r.command("p2", .pauseSystem(reason: ConnectState.reasonElsewhere, byDeviceName: "PC"))
        await r.time.advance(10)
        #expect(r.player.quietPauses == 1)
        #expect(r.player.now.playing)

        r.prefs.pauseWhenElsewhere = true
        r.command("p3", .pauseSystem(reason: ConnectState.reasonTransferred, byDeviceName: "PC"))
        #expect(await eventually { r.player.quietPauses == 2 })
        #expect(r.said == ["Playback moved to PC"])
        #expect(r.player.calls.contains("pause") == false)
        #expect(r.transport.acks.isEmpty)
    }

    @Test func commandsRunHereInOrderAndAQueueEditAgainstAnOlderQueueIsRefused() async {
        let r = Rig()
        r.player.now = LocalNow(loaded: true, queue: [LocalQueueItem("a"), LocalQueueItem("b"), LocalQueueItem("c")], index: 0)
        await r.online()
        r.command("c1", .next)
        r.command("c2", .seek(positionMs: 30_000))
        r.command("c3", .moveQueueItem(fromIndex: 2, toIndex: 1, expectedQueueRevision: 1))
        r.command("c4", .setRepeat(ConnectRepeat.one))
        #expect(await eventually { r.transport.acks.count == 4 })
        #expect(r.player.calls == ["next", "seek 30000", "repeat one"])
        #expect(r.transport.acks.map(\.code) == [nil, nil, "stale_revision", nil])
        let revision = r.state.publisher.currentQueueRevision
        r.command("c5", .removeQueueItem(index: 2, trackId: "c", expectedQueueRevision: revision))
        #expect(await eventually { r.transport.acks.count == 5 })
        #expect(r.transport.acks.last?.ok == true)
        #expect(r.player.calls.last == "remove 2")
    }

    @Test func remoteControlOffRefusesCommandsButStillHonorsTheServersPause() async {
        let r = Rig()
        await r.online()
        r.prefs.enabled = false
        let refused = await r.state.run(ConnectCommand("c1", from: "pc", name: "PC", .play))
        #expect(refused.errorCode == "remote_off")
        #expect(r.player.calls.isEmpty)
        r.player.now.playing = true
        _ = await r.state.run(ConnectCommand("p1", from: nil, name: nil, .pauseSystem(reason: ConnectState.reasonTransferred, byDeviceName: "PC")))
        #expect(r.player.quietPauses == 1)
        r.state.settingsChanged()
        #expect(await eventually { r.transport.left == 1 })
    }

    @Test func volumeCommandsFollowTheSharedRules() async {
        let r = Rig()
        await r.online()
        r.volume.level = 0.6
        r.command("v1", .setVolume(volume: 0.6, muted: true))
        r.command("v2", .stepVolume(delta: -0.05))
        #expect(await eventually { r.transport.acks.count == 2 })
        #expect(r.volume.muted)
        #expect(r.volume.level == 0.6)
        r.command("v3", .stepVolume(delta: 0.05))
        #expect(await eventually { r.transport.acks.count == 3 })
        #expect(!r.volume.muted)
        #expect(r.volume.level == 0.15)
    }

    @Test func pressingPlayHereWhileControllingEndsControlAndHeadphonesWaitWhileAnotherDevicePlays() async {
        let r = Rig()
        await r.online(ConnectDevice("pc", name: "PC", playing: true, current: ConnectNowPlaying(trackId: "t", title: "Song")), active: "pc")
        #expect(r.state.anotherDevicePlays())
        r.state.control("pc")
        #expect(r.state.routesControls)
        #expect(r.state.remoteNow?.device.name == "PC")
        r.player.play()
        #expect(!r.state.routesControls)
    }

    @Test func aMoveHereAsksTheServerAndAFailedOneSaysWhyWithRetry() async {
        let r = Rig()
        await r.online(ConnectDevice("pc", name: "PC", playing: true, current: ConnectNowPlaying(trackId: "t", title: "Song")), active: "pc")
        r.transport.transferAnswer = ConnectTransferResult(ok: false, errorCode: "target_unresponsive")
        r.state.moveHere()
        #expect(await eventually { r.state.moving == nil && !r.said.isEmpty })
        #expect(r.transport.transfers.first?.to == "me")
        #expect(r.transport.transfers.first?.from == "pc")
        #expect(r.said.last == "iPhone didn't respond. It may be asleep or offline.")
    }

    @Test func goingIdleInTheBackgroundLeavesAfterTheGraceAndComingBackReconnects() async {
        let r = Rig()
        await r.online()
        r.state.foreground(false)
        await r.time.advance(1_000)
        #expect(r.transport.left == 0)
        await r.time.advance(1_500)
        #expect(await eventually { r.transport.left == 1 })
        #expect(r.state.status == .off)
        r.state.foreground(true)
        #expect(await eventually { r.transport.opened == 2 })
    }

    @Test func signingOutLeavesAtOnceAndForgetsControl() async {
        let r = Rig()
        await r.online(ConnectDevice("pc", name: "PC", playing: true, current: ConnectNowPlaying(trackId: "t", title: "Song")), active: "pc")
        r.state.control("pc")
        await r.state.follow(nil)
        #expect(r.transport.left == 1)
        #expect(r.state.target == nil)
        #expect(r.state.status == .off)
    }
}

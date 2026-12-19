// The iPhone app's side of Octo Connect, pinned by its text (the app target has no test target):
// nothing another device asks of this phone runs the person-play hook, and the app goes through
// the OctoKit rules for its queue saves, its strip-less resume and a car's early Play.
import Foundation
import Testing

@Suite struct ConnectAppSourceTests {
    private static func code(_ path: String) throws -> String {
        try MemorySourceTests.code(path)
    }

    private static func names(_ pattern: String, in text: String) -> Set<String> {
        guard let expression = try? NSRegularExpression(pattern: pattern) else { return [] }
        return Set(expression.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { match in
            Range(match.range(at: 1), in: text).map { String(text[$0]) }
        })
    }

    /// Every body of `Player`'s functions named `name`, one-line ones too.
    private static func bodies(_ name: String, in player: String) -> [String] {
        var found: [String] = []
        var from = player.startIndex
        while let head = player.range(of: "\n    func \(name)(", range: from..<player.endIndex) {
            let lineEnd = player[head.upperBound...].firstIndex(of: "\n") ?? player.endIndex
            let line = String(player[head.lowerBound..<lineEnd])
            if line.hasSuffix("}") {
                found.append(line)
            } else if let tail = player.range(of: "\n    }\n", range: head.upperBound..<player.endIndex) {
                found.append(String(player[head.lowerBound..<tail.upperBound]))
            }
            from = head.upperBound
        }
        return found
    }

    /// Calls every function of the player Connect drives and asserts none of them can run the
    /// person-play hook: the hook only behind `byPerson`, which Connect passes as false, and no
    /// new list started through the person's own `load`.
    @Test func nothingAnotherDeviceAsksRunsThePersonPlayHook() throws {
        let bridge = try Self.code("Octo/Playback/ConnectBridge.swift")
        let phone = try SourceText.slice(bridge, from: "final class PhonePlayer: ConnectPlayer {", to: "\n}\n")
        let player = try Self.code("Octo/Player/Player.swift")
        let called = Self.names(#"\bplayer\.(\w+)\("#, in: phone)
        #expect(called.isSuperset(of: ["resume", "step", "jump", "playFromConnect", "fillFromConnect", "playStationFromConnect"]))
        for name in called.sorted() {
            let found = Self.bodies(name, in: player)
            #expect(!found.isEmpty, "Player.\(name) not found")
            for body in found {
                for line in body.components(separatedBy: "\n")
                where line.contains("ConnectBridge.personPlayed(") || line.contains("ConnectBridge.personPaused(") {
                    #expect(line.contains("if byPerson"), "Player.\(name) runs a person hook: \(line)")
                }
                #expect(!body.contains(" load("), "Player.\(name) starts a list as the person's")
                #expect(!body.contains("playStationsHere("), "Player.\(name) starts a station as the person's")
            }
        }
        for call in LaunchSourceTests.calls(of: "player.resume(", in: phone) + LaunchSourceTests.calls(of: "player.step(", in: phone)
            + LaunchSourceTests.calls(of: "player.jump(", in: phone) + LaunchSourceTests.calls(of: "player.pause(", in: phone) {
            #expect(call.contains("byPerson: false"), "\(call)")
        }
        for name in ["step", "jump"] {
            for body in Self.bodies(name, in: player) where body.contains("self.jump(") || body.contains(" jump(to:") {
                #expect(body.contains("byPerson: byPerson"), "Player.\(name) drops who asked")
            }
        }
        let station = try SourceText.slice(phone, from: "func playStation(", to: "\n    }\n")
        #expect(station.contains("return await player.playStationFromConnect("))
    }

    @Test func thePersonsPauseAndStopEndAStartHereAndConnectsOwnPausesDoNot() throws {
        let player = try Self.code("Octo/Player/Player.swift")
        let pause = try SourceText.slice(player, from: "    func pause(byPerson: Bool = true) {", to: "\n    }\n")
        #expect(pause.contains("if byPerson { ConnectBridge.personPaused() }"))
        let stop = try SourceText.slice(player, from: "    func stop() {", to: "\n    }\n")
        #expect(stop.contains("ConnectBridge.personPaused()"))
        let quiet = try SourceText.slice(player, from: "    func pauseQuietly() {", to: "\n    }\n")
        #expect(quiet.contains("pause(byPerson: false)"))
        let bridge = try Self.code("Octo/Playback/ConnectBridge.swift")
        let hook = try SourceText.slice(bridge, from: "    static func personPaused() {", to: "\n    }\n")
        #expect(hook.contains("shared?.state.personPaused()"))
        let phone = try SourceText.slice(bridge, from: "final class PhonePlayer: ConnectPlayer {", to: "\n}\n")
        #expect(phone.contains("func pause() { player.pause(byPerson: false) }"))
    }

    @Test func theStripsNoticeNamesThisPhoneAsWhereTheMusicWasToCome() throws {
        let views = try Self.code("Octo/Player/ConnectViews.swift")
        #expect(views.contains("ConnectStripWords.notice($0, words, here: connect.state.deviceName())"))
        let car = try Self.code("Octo/Playback/CarPlay.swift")
        #expect(car.contains("ConnectStripWords.notice(notice, OctoStrings.shared.current, here: ConnectBridge.shared?.state.deviceName() ?? \"\")"))
    }

    @Test func aJumpFromAPauseIsThePersonsPlayAndTheUnplayableSongIsTold() throws {
        let player = try Self.code("Octo/Player/Player.swift")
        let jump = try SourceText.slice(player, from: "    func jump(to position: Int, byPerson: Bool = true) {", to: "\n    }\n")
        #expect(jump.contains("if byPerson && !engine.playWhenReady { ConnectBridge.personPlayed(newList: false) }"))
        let skip = try SourceText.slice(player, from: "    private func skip(_ item: QueueItem, _ error: PlayError) {", to: "\n    }\n")
        #expect(skip.contains("if let entry = item.entryId { lastFailure = (entry, why) }"))
        let bridge = try Self.code("Octo/Playback/ConnectBridge.swift")
        let sounding = try SourceText.slice(bridge, from: "    var sounding: ConnectSound {", to: "\n    }\n")
        #expect(sounding.contains("problem: player.currentFailure)"))
    }

    @Test func queueSavesGoThroughTheGateAndATakenSavedQueueIsNotOfferedAgain() throws {
        let sync = try Self.code("Octo/Playback/ServerQueueSync.swift")
        let floor = try SourceText.slice(sync, from: "    func floorDue(playing: Bool) -> Bool {", to: "\n    }\n")
        #expect(floor.contains("gate.floorFires("))
        #expect(floor.contains("networkOnline: OnlineWatch.shared.online"))
        let owed = try SourceText.slice(sync, from: "    private func sendOwed() async {", to: "\n    }\n")
        #expect(owed.contains("gate.mayRetryOwed"))
        #expect(!owed.contains("pending"))
        let save = try SourceText.slice(sync, from: "    private func save(", to: "\n    }\n")
        #expect(save.contains("gate.began()"))
        #expect(save.contains("gate.ended(reachedServerAtMs:"))
        #expect(save.contains("self.owedSince = self.isPlaying() ? now : nil"))
        let take = try SourceText.slice(sync, from: "    func take(_ saved: SavedQueueOffer) async -> ResumeQueue? {", to: "\n    }\n")
        #expect(take.contains("offers?.setSaved(nil)"))
        let restored = try SourceText.slice(sync, from: "    func restored(_ snapshot: QueueSnapshot, items: [QueueItem]) {", to: "\n    }\n")
        #expect(restored.contains("self.lastSent = (server.account, queue)"))
        let player = try Self.code("Octo/Player/Player.swift")
        #expect(player.contains("serverQueue.isPlaying = { [weak self] in self?.engine.isPlaying ?? false }"))
    }

    @Test func siriAndTheCarWaitOnASlowStartAtMost10sAndAStartKeepsTheAppRunning() throws {
        let bridge = try Self.code("Octo/Playback/ConnectBridge.swift")
        let resume = try SourceText.slice(bridge, from: "    static func systemResume() async -> SystemResume {", to: "\n    }\n")
        #expect(resume.contains("state.systemResume(waitingAtMost: OfferRules.systemWaitCapMs)"))
        #expect(bridge.contains("startBegan: { _ in ConnectBridge.shared?.coverStart() }"))
        #expect(bridge.contains("startEnded: { _ in ConnectBridge.shared?.endStartTask() }"))
        let cover = try SourceText.slice(bridge, from: "    func coverStart() {", to: "\n    }\n")
        #expect(cover.contains("beginBackgroundTask(withName: \"octo-connect-start\")"))
        let car = try Self.code("Octo/Playback/CarPlay.swift")
        let row = try SourceText.slice(car, from: "    private func connectRow() -> CPListItem? {", to: "\n    }\n")
        #expect(row.contains("await offers.tap(waitingAtMost: OfferRules.systemWaitCapMs)"))
        #expect(!car.contains("offers.tap()?.value"))
        let player = try Self.code("Octo/Player/Player.swift")
        #expect(player.contains("return await ConnectBridge.systemResume() != SystemResume.none"))
    }

    @Test func theStripShowsAStartWithCancelAndItsStartingWords() throws {
        let views = SourceText.squashed(try Self.code("Octo/Player/ConnectViews.swift"))
        #expect(views.contains("case .moving(nil): FlowRow(spacing: 8) { chip(words.get(\"action.cancel\"), strong: false) { offers.cancel() } }"))
        #expect(views.contains("ConnectStripWords.lines(offer, words, savedAgeMs: savedAgeMs(), starting: offers.starting)"))
        #expect(views.components(separatedBy: "starting: connect.state.offers.starting").count == 3)
    }

    @Test func aStriplessResumeTakenOverStartsNothingElse() throws {
        let actions = SourceText.squashed(try Self.code("Octo/System/SystemActions.swift"))
        #expect(actions.contains("switch await ConnectBridge.systemResume() { case .taken: player.noteExternalPlayStarted() return nil case .superseded: return nil case .none: break }"))
    }

    @Test func connectCoversAndContinueFlowStaySynchronousAndVisible() throws {
        let session = try Self.code("Octo/App/Session.swift")
        let activate = try SourceText.slice(session, from: "private func activate(", to: "\n    }\n")
        #expect(try SourceText.at("syncCoverSource()", in: activate) < SourceText.at("bumpGeneration()", in: activate))
        let restore = try SourceText.slice(session, from: "private func restore() {", to: "\n    }\n")
        let restoreSignIn = try SourceText.slice(restore, from: "case .signIn:", to: "returnReads.sent")
        #expect(try SourceText.at("syncCoverSource()", in: restoreSignIn) < SourceText.at("bumpGeneration()", in: restoreSignIn))
        let leave = try SourceText.slice(session, from: "private func leaveSession() {", to: "\n    }\n")
        #expect(leave.contains("syncCoverSource()"))

        let covers = try Self.code("Octo/App/Covers.swift")
        let coverImage = try SourceText.slice(covers, from: "func image(_ reference: String,", to: "\n    }\n")
        #expect(coverImage.contains("let activeSource = signedInSource ?? Covers.signedInSource.withLock({ $0 })"))
        #expect(coverImage.contains("cover.source == activeSource"))
        #expect(covers.contains("guard let bare = bareCoverId(reference)"))

        let bridge = try Self.code("Octo/Playback/ConnectBridge.swift")
        #expect(bridge.contains("private(set) var localTakeSerial = 0"))
        #expect(bridge.contains("bareCoverId(item.artwork)"))
        let songs = try SourceText.slice(bridge, from: "private func songs(", to: "\n    }\n")
        #expect(songs.contains("$0.trackId == id"))
        #expect(songs.contains("place == start ? current : nil"))
        #expect(songs.contains("bareCoverId(now?.coverArtId)"))

        let car = try Self.code("Octo/Playback/CarPlay.swift")
        let row = try SourceText.slice(car, from: "private func connectRow() -> CPListItem? {", to: "\n    }\n")
        #expect(row.contains("Covers.shared.cached(coverId, size: px, online: isOnline, signedInSource: sourceId)"))
        #expect(row.contains("Covers.shared.image(coverId, size: px, client: session.client, online: isOnline,"))
        #expect(row.contains("self.player.isPlaying || self.player.wantsToPlay"))

        let shell = try Self.code("Octo/Shell/MainShell.swift")
        #expect(shell.contains("private var hasTrack: Bool { player.current != nil || connect.shown != nil }"))
        #expect(shell.contains("else if offer != .none || offerNotice != nil"))
        #expect(shell.contains(".onChange(of: connect.localTakeSerial) { _, _ in mode.player = true }"))
        #expect(shell.contains(".onChange(of: connect.shown?.device.deviceId) { _, id in if id != nil { mode.player = true } }"))

        let bar = try Self.code("Octo/Shell/OctoBar.swift")
        #expect(bar.contains("transport(player.liveOn ? .pause : .play, player.liveOn ? \"Pause\" : \"Play\", action: player.toggle)"))

        let sync = try Self.code("Octo/Playback/ServerQueueSync.swift")
        let take = try SourceText.slice(sync, from: "func take(_ saved: SavedQueueOffer) async -> ResumeQueue? {", to: "\n    }\n")
        #expect(try SourceText.at("guard let resume else { return nil }", in: take) < SourceText.at("offers?.setSaved(nil)", in: take))
    }

    @Test func playSeparatelyToggleAndStatusStayAlignedAcrossDevicesSheetAndSettings() throws {
        let views = try Self.code("Octo/Player/ConnectViews.swift")
        let sheet = try SourceText.slice(views, from: "struct DevicesSheet: View {", to: "private func chip(")
        #expect(sheet.contains("playSeparatelyRow(words)"))
        #expect(sheet.contains("words.get(\"connect.play_separately\")"))
        #expect(sheet.contains("words.get(\"connect.play_separately_note\")"))
        #expect(sheet.contains("words.get(\"connect.playing_separately\")"))
        #expect(sheet.contains("let separate = !settings.player.remotePauseElsewhere"))
        #expect(sheet.contains("settings.setRemotePauseElsewhere(!$0)"))
        #expect(!views.contains("PlaySeparatelyToggleStyle"))
        #expect(sheet.contains("let sounding = isMe ? connect.state.localPlaying : (device.online && device.playing)"))
        #expect(sheet.contains("let separateMoveHere = choice.tap == .moveHere && separatePlaying"))
        #expect(sheet.contains(".accessibilityRepresentation {\n            Toggle(isOn: binding) { label }\n        }"))

        let shell = try Self.code("Octo/Shell/MainShell.swift")
        #expect(shell.contains("PlayerHost(dismiss: closePlayer, devicesOpen: showsDevices, openDevices: { showsDevices = true })"))
        #expect(shell.contains(".sheet(isPresented: $showsDevices)"))
        #expect(shell.contains("DevicesSheet()"))

        let settings = try Self.code("Octo/Settings/PlaybackSettingsPage.swift")
        let group = try SourceText.slice(settings, from: "private func remoteControl(_ prefs: PlayerPrefs) -> some View {", to: "\n    }\n")
        #expect(group.contains("words.get(\"connect.play_separately\")"))
        #expect(group.contains("words.get(\"connect.play_separately_note\")"))
        #expect(group.contains("isOn: !prefs.remotePauseElsewhere"))
        #expect(group.contains("settings.setRemotePauseElsewhere(!$0)"))
    }
}

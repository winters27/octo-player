import Foundation
import OctoKit
import OctoSystem
import Testing

/// A count a main-actor closure can raise.
@MainActor
final class GateCount {
    var value = 0
}

@MainActor
@Suite struct AppActivityGateTests {
    @Test func theActiveDoorAloneRunsEachClosureOnce() {
        let gate = AppActivityGate()
        let first = GateCount(), second = GateCount()
        gate.whenFirstActive { first.value += 1 }
        gate.whenFirstActive { second.value += 1 }
        gate.becameActive()
        gate.becameActive()
        #expect(first.value == 1)
        #expect(second.value == 1)
        #expect(gate.isOpen)
    }

    @Test func theCarDoorAloneRunsEachClosureOnce() {
        let gate = AppActivityGate()
        let count = GateCount()
        gate.whenFirstActive { count.value += 1 }
        gate.carPlayConnected()
        gate.carPlayConnected()
        #expect(count.value == 1)
    }

    @Test func bothDoorsInEitherOrderRunEachClosureOnce() {
        for carFirst in [false, true] {
            let gate = AppActivityGate()
            let count = GateCount()
            gate.whenFirstActive { count.value += 1 }
            if carFirst {
                gate.carPlayConnected()
                gate.becameActive()
            } else {
                gate.becameActive()
                gate.carPlayConnected()
            }
            #expect(count.value == 1, "car first: \(carFirst)")
        }
    }

    @Test func aClosureAddedAfterTheGateOpenedRunsAtOnce() {
        let gate = AppActivityGate()
        gate.becameActive()
        let count = GateCount()
        gate.whenFirstActive { count.value += 1 }
        #expect(count.value == 1)
        gate.carPlayConnected()
        #expect(count.value == 1)
    }

    @Test func noDoorRunsNothing() {
        let gate = AppActivityGate()
        let count = GateCount()
        gate.whenFirstActive { count.value += 1 }
        #expect(count.value == 0)
        #expect(!gate.isOpen)
    }

    @Test func aClosureAddedWhileTheGateOpensRunsOnce() {
        let gate = AppActivityGate()
        let count = GateCount()
        gate.whenFirstActive {
            gate.whenFirstActive { count.value += 1 }
        }
        gate.becameActive()
        gate.becameActive()
        #expect(count.value == 1)
    }
}

/// A launch gate with every effect recorded: the probe's answers taken in order (the last one
/// repeats), opens and builds counted, and its waits run by a clock the test moves.
@MainActor
final class LaunchGateRig {
    final class Parts: Sendable {
        let id: Int
        init(id: Int) { self.id = id }
    }

    var answers: [UnlockAnswer] = [.unlocked]
    private(set) var probes: [Bool] = []
    private(set) var probeTimes: [Double] = []
    private(set) var opens = 0
    private(set) var builds: [HeldCommand.Kept?] = []
    private(set) var clock = 0.0
    private var timers: [(id: Int, at: Double, run: @MainActor () -> Void)] = []
    private var nextTimer = 0

    func gate(shell: LaunchLine? = nil) -> LaunchGate<Int, Parts> {
        LaunchGate(shell: shell, effects: LaunchGate<Int, Parts>.Effects(
            probe: { [unowned self] startedLocked in
                self.probes.append(startedLocked)
                self.probeTimes.append(self.clock)
                return self.answers.count > 1 ? self.answers.removeFirst() : self.answers[0]
            },
            open: { [unowned self] in self.opens += 1 },
            build: { [unowned self] opened, held in
                self.builds.append(held)
                return Parts(id: opened)
            },
            after: { [unowned self] seconds, run in
                let id = self.nextTimer
                self.nextTimer += 1
                self.timers.append((id: id, at: self.clock + seconds, run: run))
                return LaunchTimer { [weak self] in self?.timers.removeAll { $0.id == id } }
            },
            now: { [unowned self] in self.clock },
            changed: {}))
    }

    /// The waits asked for and still to run, as seconds from now, soonest first.
    var waits: [Double] { timers.map { $0.at - clock }.sorted() }

    /// Moves the clock to `time`, running each wait due by then, soonest first.
    func advance(to time: Double) {
        while let next = timers.filter({ $0.at <= time }).min(by: { $0.at < $1.at }) {
            timers.removeAll { $0.id == next.id }
            clock = next.at
            next.run()
        }
        clock = time
    }

    /// Lets the other main-actor tasks run until `done` holds.
    func until(_ done: () -> Bool) async {
        for _ in 0..<10_000 where !done() { await Task.yield() }
    }
}

@MainActor
@Suite struct LaunchGateTests {
    @Test func nothingOpensWhileLockedAndOneOpenRunsOnceUnlocked() {
        let rig = LaunchGateRig()
        rig.answers = [.locked, .locked, .unlocked]
        let gate = rig.gate()
        gate.start()
        // A door with the probe still locked, as the car's connect is: no door is an unlock.
        gate.door()
        #expect(rig.opens == 0)
        gate.door()
        #expect(rig.opens == 1)
        gate.door()
        gate.becameActive()
        #expect(rig.opens == 1)
        #expect(rig.probes.count == 3)
        #expect(rig.builds.isEmpty)
        #expect(gate.built == nil)
    }

    @Test func theOpenedCatalogBuildsThePartsOnceAndLaterDoorsDoNothing() async {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        gate.openAnswered(.opened(7))
        #expect(rig.builds.count == 1)
        #expect(gate.built?.id == 7)
        gate.door()
        gate.becameActive()
        gate.openAnswered(.opened(8))
        #expect(rig.builds.count == 1)
        #expect(rig.opens == 1)
        #expect(rig.probes.count == 1)
        #expect(await gate.parts()?.id == 7)
        #expect(gate.line == nil)
        #expect(gate.readiness == .ready)
    }

    @Test func anUnavailableCatalogIsTriedAgainOnAGrowingWaitAndAtOnceAtADoor() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        var waits: [Double] = []
        for _ in 0..<7 {
            gate.openAnswered(.unavailable(code: 14))
            let wait = rig.waits.first ?? -1
            waits.append(wait)
            rig.advance(to: rig.clock + max(wait, 0))
        }
        #expect(waits == [1, 2, 4, 8, 16, 30, 30])
        #expect(rig.opens == 8)
        gate.openAnswered(.unavailable(code: 14))
        #expect(rig.waits == [30])
        gate.door()
        #expect(rig.opens == 9)
        #expect(rig.waits.isEmpty)
        #expect(rig.probes.count == 9)
        #expect(rig.builds.isEmpty)
    }

    @Test func theCannotOpenLineWaitsForAnUnavailableAnswerAndTenSecondsActive() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        gate.becameActive()
        rig.advance(to: 9.9)
        #expect(gate.line == nil)
        rig.advance(to: 12)
        // An open still running after 10 s active is slow, not failing.
        #expect(gate.line == nil)
        gate.openAnswered(.unavailable(code: 14))
        #expect(gate.line == .cannotOpen)
        // The next try running keeps the latest answer's line.
        rig.advance(to: 13)
        #expect(rig.opens == 2)
        #expect(gate.line == .cannotOpen)
        gate.openAnswered(.unavailable(code: 13))
        #expect(gate.line == .outOfSpace)
        rig.advance(to: 15)
        gate.openAnswered(.unavailable(code: 14))
        #expect(gate.line == .cannotOpen)
        rig.advance(to: 19)
        gate.openAnswered(.opened(1))
        #expect(gate.line == nil)
        #expect(rig.builds.count == 1)
    }

    @Test func anUnavailableAnswerShowsItsLineOnlyOnceTenSecondsActiveHavePassed() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        gate.openAnswered(.unavailable(code: 14))
        #expect(gate.line == nil)
        gate.becameActive()
        #expect(rig.opens == 2)
        rig.advance(to: 9.9)
        #expect(gate.line == nil)
        rig.advance(to: 10)
        #expect(gate.line == .cannotOpen)
    }

    @Test func aLockedPhoneShowsNoLineAndProbesOnlyAtDoors() {
        let rig = LaunchGateRig()
        rig.answers = [.locked]
        let gate = rig.gate()
        gate.start()
        gate.becameActive()
        rig.advance(to: 100)
        #expect(gate.line == nil)
        #expect(rig.probes.count == 2)
        #expect(rig.waits.isEmpty)
        #expect(rig.opens == 0)
        #expect(gate.readiness == .waiting)
    }

    @Test func aNewerFileBuildsNothingTriesNothingMoreAndAnswersEveryWaiterNil() async {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        let waiter = Task { await gate.parts() }
        await rig.until { gate.waiting == 1 }
        #expect(gate.waiting == 1)
        gate.openAnswered(.newer)
        #expect(await waiter.value == nil)
        #expect(gate.line == .newer)
        #expect(rig.waits.isEmpty)
        gate.door()
        gate.becameActive()
        rig.advance(to: 60)
        #expect(rig.opens == 1)
        #expect(rig.probes.count == 1)
        #expect(rig.builds.isEmpty)
        #expect(await gate.parts() == nil)
        #expect(gate.line == .newer)
        #expect(gate.readiness == .newer)
    }

    @Test func aDebugShellStateProbesOpensAndBuildsNothing() async {
        for shell in LaunchLine.allCases {
            let rig = LaunchGateRig()
            let gate = rig.gate(shell: shell)
            gate.start()
            gate.door()
            gate.becameActive()
            rig.advance(to: 30)
            #expect(rig.probes.isEmpty, "\(shell)")
            #expect(rig.opens == 0, "\(shell)")
            #expect(rig.builds.isEmpty, "\(shell)")
            #expect(gate.line == shell)
            #expect(await gate.parts() == nil, "\(shell)")
            #expect(gate.remote(.play) == .noActionableNowPlayingItem, "\(shell)")
        }
    }

    @Test func aWaiterStartsTheOneOpenAndACancelledWaiterEndsOnlyItsOwnWait() async {
        let rig = LaunchGateRig()
        rig.answers = [.locked, .unlocked]
        let gate = rig.gate()
        gate.start()
        #expect(rig.opens == 0)
        let first = Task { await gate.parts() }
        await rig.until { gate.waiting == 1 }
        #expect(rig.opens == 1)
        let second = Task { await gate.parts() }
        await rig.until { gate.waiting == 2 }
        #expect(gate.waiting == 2)
        #expect(rig.opens == 1)
        first.cancel()
        #expect(await first.value == nil)
        await rig.until { gate.waiting == 1 }
        #expect(gate.waiting == 1)
        gate.openAnswered(.opened(3))
        #expect(await second.value?.id == 3)
        #expect(rig.opens == 1)
        #expect(rig.builds.count == 1)
    }

    @Test func notReadyOpensNothingProbesAgainWhileActiveAndShowsItsLineAfterTenSeconds() {
        let rig = LaunchGateRig()
        rig.answers = [UnlockAnswer.locked] + Array(repeating: UnlockAnswer.notReady, count: 8) + [UnlockAnswer.unlocked]
        let gate = rig.gate()
        gate.start()
        gate.becameActive()
        rig.advance(to: 9.9)
        #expect(gate.line == nil)
        rig.advance(to: 10)
        #expect(gate.line == .notReady)
        rig.advance(to: 31)
        #expect(Array(rig.probeTimes.dropFirst()) == [0, 1, 3, 7, 15, 31])
        #expect(rig.waits == [30])
        #expect(rig.opens == 0)
        // A door probes at once.
        rig.advance(to: 40)
        gate.door()
        #expect(rig.probeTimes.last == 40)
        // Away from the front, no timed probe runs.
        gate.resignedActive()
        #expect(rig.waits.isEmpty)
        rig.advance(to: 50)
        gate.becameActive()
        #expect(rig.probeTimes.last == 50)
        #expect(gate.line == .notReady)
        #expect(gate.readiness == .notReady)
        // A later unlocked answer takes the line away and starts one open.
        rig.advance(to: 55)
        gate.door()
        #expect(gate.line == nil)
        #expect(rig.opens == 1)
        #expect(gate.readiness == .waiting)
    }

    @Test func aCarAloneProbesAgainWhileConnectedAndShowsItsLineAtOnce() {
        let rig = LaunchGateRig()
        rig.answers = [UnlockAnswer.locked] + Array(repeating: UnlockAnswer.notReady, count: 8) + [UnlockAnswer.unlocked]
        let gate = rig.gate()
        gate.start()
        #expect(gate.carLine == nil)
        // The car connects, and the app is never active: the probes still run on their timer.
        gate.carConnected()
        #expect(gate.unlock == .notReady)
        #expect(gate.carLine == .notReady)
        #expect(gate.line == nil)
        rig.advance(to: 15)
        #expect(Array(rig.probeTimes.dropFirst()) == [0, 1, 3, 7, 15])
        #expect(rig.opens == 0)
        // The car goes: no timed probe runs.
        gate.carDisconnected()
        #expect(rig.waits.isEmpty)
        rig.advance(to: 60)
        #expect(rig.probeTimes.last == 15)
        // It comes back: a door, and the timer again; an unlocked answer opens once.
        gate.carConnected()
        #expect(rig.probeTimes.last == 60)
        #expect(!rig.waits.isEmpty)
        rig.advance(to: 200)
        #expect(rig.opens == 1)
        #expect(gate.carLine == nil)
        gate.openAnswered(.opened(4))
        #expect(gate.carLine == nil)
        #expect(gate.readiness == .ready)
    }

    @Test func theFirstProbeSetsWhetherTheProcessStartedLocked() {
        let rig = LaunchGateRig()
        rig.answers = [.locked, .unlocked]
        let gate = rig.gate()
        #expect(gate.startedLocked == nil)
        gate.start()
        #expect(rig.probes == [false])
        #expect(gate.startedLocked == true)
        gate.door()
        #expect(rig.probes == [false, true])
        #expect(gate.startedLocked == true)

        let other = LaunchGateRig()
        let read = other.gate()
        read.start()
        #expect(read.startedLocked == false)
        read.openAnswered(.unavailable(code: 14))
        read.door()
        #expect(other.probes == [false, false])
        #expect(read.startedLocked == false)
    }

    @Test func theReadinessIntentsSeeFollowsTheGate() {
        let rig = LaunchGateRig()
        rig.answers = [.locked, .notReady, .unlocked]
        let gate = rig.gate()
        gate.start()
        #expect(gate.readiness == .waiting)
        gate.door()
        #expect(gate.readiness == .notReady)
        gate.door()
        #expect(gate.readiness == .waiting)
        gate.openAnswered(.opened(1))
        #expect(gate.readiness == .ready)

        let newerRig = LaunchGateRig()
        let newer = newerRig.gate()
        newer.start()
        newer.openAnswered(.newer)
        #expect(newer.readiness == .newer)
        // The rig is used after the gate's last call, so the gate's unowned closures stay valid.
        #expect(newerRig.opens == 1)
    }

    @Test func aPressIsHeldWhileTheCatalogOpensAndTheLatestIsHandedOver() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        #expect(gate.remote(.play) == .success)
        rig.advance(to: 1)
        #expect(gate.remote(.next) == .success)
        rig.advance(to: 10.9)
        gate.openAnswered(.opened(1))
        #expect(rig.builds == [.next])
        // Once the parts exist the press is theirs.
        #expect(gate.remote(.pause) == .noActionableNowPlayingItem)
    }

    @Test func aPressOlderThanTenSecondsAtTheBuildIsDropped() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        #expect(gate.remote(.togglePlayPause) == .success)
        rig.advance(to: 10.1)
        gate.openAnswered(.opened(1))
        #expect(rig.builds == [nil])

        let fresh = LaunchGateRig()
        let kept = fresh.gate()
        kept.start()
        #expect(kept.remote(.togglePlayPause) == .success)
        fresh.advance(to: 9.9)
        kept.openAnswered(.opened(1))
        #expect(fresh.builds == [.resume])
    }

    @Test func aPressIsRefusedAndKeptNowhereWhileLockedNotReadyOrAfterANewerFile() {
        let locked = LaunchGateRig()
        locked.answers = [.locked]
        let lockedGate = locked.gate()
        lockedGate.start()
        #expect(lockedGate.remote(.play) == .noActionableNowPlayingItem)

        let notReady = LaunchGateRig()
        notReady.answers = [.locked, .notReady, .unlocked]
        let notReadyGate = notReady.gate()
        notReadyGate.start()
        notReadyGate.door()
        #expect(notReadyGate.remote(.play) == .noActionableNowPlayingItem)
        notReadyGate.door()
        notReadyGate.openAnswered(.opened(1))
        #expect(notReady.builds == [nil])

        let newer = LaunchGateRig()
        let newerGate = newer.gate()
        newerGate.start()
        newerGate.openAnswered(.newer)
        #expect(newerGate.remote(.play) == .noActionableNowPlayingItem)
    }

    @Test func aPressAfterAnUnavailableAnswerIsRefusedAndTheLaterOpenHandsNothingOver() {
        let rig = LaunchGateRig()
        let gate = rig.gate()
        gate.start()
        #expect(gate.remote(.play) == .success)
        gate.openAnswered(.unavailable(code: 14))
        #expect(gate.remote(.pause) == .noActionableNowPlayingItem)
        rig.advance(to: 1)
        #expect(gate.opening)
        #expect(gate.remote(.next) == .noActionableNowPlayingItem)
        gate.openAnswered(.opened(1))
        #expect(rig.builds == [nil])
    }
}

@Suite struct HeldCommandTests {
    @Test func theLatestPressWinsAndIsHandedOverOnce() {
        var held = HeldCommand()
        #expect(held.take(.play, at: 0, canAct: true) == .success)
        #expect(held.take(.next, at: 1, canAct: true) == .success)
        #expect(held.handOver(at: 2) == .next)
        #expect(held.handOver(at: 2) == nil)
    }

    @Test func playAndPlayOrPauseResumeAndNeverToggle() {
        #expect(HeldCommand.kept(.play) == .resume)
        #expect(HeldCommand.kept(.togglePlayPause) == .resume)
        #expect(HeldCommand.kept(.pause) == .pause)
        #expect(HeldCommand.kept(.next) == .next)
        #expect(HeldCommand.kept(.previous) == .previous)
    }

    @Test func aPressOlderThanTenSecondsIsDropped() {
        var old = HeldCommand()
        _ = old.take(.play, at: 0, canAct: true)
        #expect(old.handOver(at: 10.1) == nil)
        var young = HeldCommand()
        _ = young.take(.play, at: 0, canAct: true)
        #expect(young.handOver(at: 9.9) == .resume)
    }

    @Test func aRefusedPressKeepsNothing() {
        var held = HeldCommand()
        _ = held.take(.play, at: 0, canAct: true)
        #expect(held.take(.next, at: 1, canAct: false) == .noActionableNowPlayingItem)
        #expect(held.handOver(at: 2) == nil)
    }
}

@Suite struct ProtectedDataProbeTests {
    final class Steps {
        var list: [String] = []
    }

    /// The probe run with recording fakes: its answer and the steps it took, in order.
    static func run(_ read: UnlockFileRead, canary: Bool = false, make: Bool = true, rename: Bool = true,
                    startedLocked: Bool = false) -> (answer: UnlockAnswer, steps: [String]) {
        let steps = Steps()
        let answer = ProtectedDataProbe.unlocked(
            read: {
                steps.list.append("read")
                return read
            },
            make: {
                steps.list.append("make")
                return make
            },
            rename: {
                steps.list.append("rename")
                return rename
            },
            canary: UnlockCanary(
                read: {
                    steps.list.append("canary read")
                    return canary
                },
                write: { steps.list.append("canary write") }),
            startedLocked: startedLocked)
        return (answer, steps.list)
    }

    @Test func aReadFileWithItsCanaryIsUnlocked() {
        let probe = Self.run(.read, canary: true)
        #expect(probe.answer == .unlocked)
        #expect(probe.steps == ["read", "canary read"])
    }

    @Test func aLostCanaryIsWrittenAgainByAProcessThatReadTheFileFirst() {
        let probe = Self.run(.read, canary: false, startedLocked: false)
        #expect(probe.answer == .unlocked)
        #expect(probe.steps == ["read", "canary read", "canary write"])
    }

    @Test func aMissingCanaryInAProcessThatStartedLockedIsNotReady() {
        let probe = Self.run(.read, canary: false, startedLocked: true)
        #expect(probe.answer == .notReady)
        #expect(probe.steps == ["read", "canary read"])
    }

    @Test func aMissingFileIsMadeThenTheCanaryThenTheRename() {
        let probe = Self.run(.missing)
        #expect(probe.answer == .unlocked)
        #expect(probe.steps == ["read", "make", "canary write", "rename"])
    }

    @Test func aMissingFileInAProcessThatStartedLockedIsMadeAndNotReady() {
        let probe = Self.run(.missing, startedLocked: true)
        #expect(probe.answer == .notReady)
        #expect(probe.steps == ["read", "make", "canary write", "rename"])
    }

    @Test func aMakeThatFailsIsLockedAndNeverTouchesTheCanary() {
        let probe = Self.run(.missing, make: false)
        #expect(probe.answer == .locked)
        #expect(probe.steps == ["read", "make"])
    }

    @Test func aRenameThatFailsIsLocked() {
        let probe = Self.run(.missing, rename: false)
        #expect(probe.answer == .locked)
        #expect(probe.steps == ["read", "make", "canary write", "rename"])
    }

    @Test func anyOtherReadFailureIsLockedAndNeverTouchesTheCanary() {
        let probe = Self.run(.failed, canary: true)
        #expect(probe.answer == .locked)
        #expect(probe.steps == ["read"])
    }

    @Test func theLogWordsAreTheLinesOwn() {
        #expect(UnlockAnswer.unlocked.logWord == "yes")
        #expect(UnlockAnswer.locked.logWord == "no")
        #expect(UnlockAnswer.notReady.logWord == "notready")
    }
}

@Suite struct LaunchWordsTests {
    static let alone = "Octo couldn't read its library on this phone, so it started a new one."
    static let kept = "Octo couldn't read its library on this phone, so it started a new one. Your server's library will copy again."
    static let downloads = "Your downloaded songs went with the old library. Octo downloads your kept songs again as it copies; download any others again."

    @Test func theStartedOverNoticeHasThreeTexts() {
        #expect(LaunchWords.startedOver(keptServer: true, heldDownloads: false) == Self.kept)
        #expect(LaunchWords.startedOver(keptServer: true, heldDownloads: true) == Self.kept + " " + Self.downloads)
        #expect(LaunchWords.startedOver(keptServer: false, heldDownloads: false) == Self.alone)
        #expect(LaunchWords.startedOver(keptServer: false, heldDownloads: true) == Self.alone)
    }

    @Test func theShellLinesSayTheirWords() {
        #expect(LaunchLine.newer.words == "This library was saved by a newer version of Octo, so it can't be shown here. Install the newer version to see it again.")
        #expect(LaunchLine.cannotOpen.words == "Octo can't open its library right now. It will keep trying.")
        #expect(LaunchLine.outOfSpace.words == "This phone is out of space, so Octo can't open its library. Free up some space and it will keep trying.")
        #expect(LaunchLine.notReady.words == "Octo can't open its library yet. Close Octo and open it again.")
    }

    /// Red when a car word asks the person to do something, a line has no short form, or its longer
    /// form does not come first.
    @Test func theCarsWordsNameOnlyTheConditionLongestFirst() {
        #expect(LaunchLine.newer.carWords == ["This library was saved by a newer version of Octo.", "Newer library"])
        #expect(LaunchLine.cannotOpen.carWords == ["Octo can't open its library right now. It will keep trying.", "Library unavailable"])
        #expect(LaunchLine.outOfSpace.carWords == ["This phone is out of space, so Octo can't open its library.", "Phone out of space"])
        #expect(LaunchLine.notReady.carWords == ["Octo can't open its library yet.", "Library not ready"])
        // A sentence about the app or the phone opens with it; one asking for something opens with a verb.
        let subjects: Set<String> = ["Octo", "This", "It", "Library", "Newer", "Phone"]
        for line in LaunchLine.allCases {
            #expect(line.carWords.count >= 2, "\(line)")
            #expect(line.carWords.map(\.count) == line.carWords.map(\.count).sorted(by: >), "\(line)")
            #expect((line.carWords.last?.count ?? .max) <= 20, "\(line)")
            for words in line.carWords {
                let spoken = words.lowercased().split { !$0.isLetter && $0 != "'" }.map(String.init)
                for asked in ["close", "install", "free", "try", "update", "restart", "unlock", "please"] {
                    #expect(!spoken.contains(asked), "\(words)")
                }
                #expect(!words.lowercased().contains("open it again"), "\(words)")
                for sentence in words.components(separatedBy: ". ") {
                    #expect(subjects.contains(sentence.components(separatedBy: " ")[0]), "\(sentence)")
                }
            }
        }
    }

    @Test func theIntentsSayTheShellsWords() {
        #expect(AppReadiness.newerWords == LaunchWords.newerFile)
        #expect(AppReadiness.notReadyWords == LaunchWords.notReady)
        #expect(AppReadiness.waitingWords == "Octo isn't ready yet. Try again in a moment.")
        #expect(AppReadiness.newer.words == LaunchWords.newerFile)
        #expect(AppReadiness.notReady.words == LaunchWords.notReady)
        #expect(AppReadiness.waiting.words == AppReadiness.waitingWords)
        #expect(AppReadiness.ready.words == AppReadiness.waitingWords)
    }

    @Test func aDriveScriptsShellStepPicksTheShellState() {
        #expect(LaunchLine.driveShell("wait:2; shell:nospace;tab:home") == .outOfSpace)
        #expect(LaunchLine.driveShell("shell:newer") == .newer)
        #expect(LaunchLine.driveShell("shell:cannotopen") == .cannotOpen)
        #expect(LaunchLine.driveShell("shell:notready") == .notReady)
        #expect(LaunchLine.driveShell("shell:other;tab:home") == nil)
        #expect(LaunchLine.driveShell("tab:home") == nil)
    }
}

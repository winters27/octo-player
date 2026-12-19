import Dispatch
import Foundation
import Testing
@testable import OctoKit

/// Regression tests for offline queue waiting, lock-free stream cache reads on the shared
/// delegate queue, disk-full task cancellation, and audio engine reset recovery.
@Suite struct PlaybackReliabilityTests {
    @Test func offlineNetworkErrorsWaitInPlaceWhileSongSpecificErrorsSkip() {
        #expect(waitingForConnectionText == "Waiting for a connection")

        // Offline network drops wait in place instead of skipping the rest of the queue.
        #expect(playbackErrorAction(PlayError(.networkConnectionFailed, detail: "-1009"), online: false) == .waitOffline)
        #expect(playbackErrorAction(PlayError(.networkConnectionTimeout, detail: "-1001"), online: false) == .waitOffline)
        #expect(playbackErrorAction(PlayError(.timeout, detail: "timed out"), online: false) == .waitOffline)
        #expect(playbackErrorAction(PlayError(.ioUnspecified, detail: "No connection"), online: false) == .waitOffline)

        // While online, transient server reachability failures still follow the skip path.
        #expect(playbackErrorAction(PlayError(.networkConnectionFailed, detail: "-1004"), online: true) == .skipSong)
        #expect(playbackErrorAction(PlayError(.networkConnectionTimeout, detail: "-1001"), online: true) == .skipSong)
        #expect(playbackErrorAction(PlayError(.ioUnspecified, detail: "No connection"), online: true) == .skipSong)

        // Song-specific errors still skip even if the device also happens to be offline.
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 404), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 410), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.signInPage, httpStatus: 200), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.fileNotFound), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.parsingContainerUnsupported), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.decodingFailed), online: false) == .skipSong)
        #expect(playbackErrorAction(PlayError(.ioUnspecified, detail: "no room for the song"), online: false) == .skipSong)
    }

    @Test func playerWiresOfflineWaitAndOnlineResume() throws {
        let player = try MemorySourceTests.code("Octo/Player/Player.swift")
        let failed = try SourceText.slice(player, from: "    private func failed(_ item: QueueItem, _ error: PlayError) {", to: "\n    }\n")
        #expect(failed.contains("if playbackErrorAction(error, online: OnlineWatch.shared.online) == .waitOffline"))
        #expect(failed.contains("waitingForConnection = true"))
        #expect(failed.contains("announce(waitingForConnectionText)"))
        #expect(failed.contains("engine.pause()"))
        #expect(player.contains("OnlineWatch.shared.observe { [weak self] online in"))
        #expect(player.contains("guard let self, online, self.waitingForConnection else { return }"))
        let close = try SourceText.slice(player, from: "    func close() {", to: "\n    }\n")
        #expect(close.contains("waitingForConnection = false"))
        let stop = try SourceText.slice(player, from: "    func stop() {", to: "\n    }\n")
        #expect(stop.contains("waitingForConnection = false"))
        let gone = try SourceText.slice(player, from: "    deinit {", to: "\n    }\n")
        #expect(gone.contains("OnlineWatch.shared.removeObserver(id)"))
    }

    @Test func webWaitUsesDedicatedStateSoOnlineWatchNeverCutsItShort() throws {
        let player = try MemorySourceTests.code("Octo/Player/Player.swift")
        let waitWeb = try SourceText.slice(player, from: "    private func waitForWeb(_ item: QueueItem, seconds: Int) {", to: "\n    }\n")
        #expect(waitWeb.contains("waitingForWeb = true"))
        #expect(!waitWeb.contains("waitingForConnection = true"))
        #expect(!waitWeb.contains("try? await Task.sleep"))
        #expect(waitWeb.contains("try await Task.sleep(for: .seconds(seconds))"))
        #expect(waitWeb.contains("guard !Task.isCancelled, let self, self.waitingForWeb"))
        let gone = try SourceText.slice(player, from: "    deinit {", to: "\n    }\n")
        #expect(gone.contains("webWaitTask.withLock"))
    }

    @Test func releasingConditionDuringSlowCacheReadNeverBlocksSharedDelegateQueue() {
        final class StreamLock: @unchecked Sendable {
            let condition = NSCondition()
        }
        let lock = StreamLock()
        let cacheEntered = DispatchSemaphore(value: 0)
        let releaseCache = DispatchSemaphore(value: 0)
        let cacheDone = DispatchSemaphore(value: 0)
        let streamADelegateDone = DispatchSemaphore(value: 0)
        let streamBDelegateDone = DispatchSemaphore(value: 0)

        let sharedDelegateQueue = DispatchQueue(label: "test.octo.shared.delegate")

        // Stream A releases its condition lock around a slow cache read (matching ByteSource).
        DispatchQueue.global(qos: .userInitiated).async {
            lock.condition.lock()
            lock.condition.unlock()
            cacheEntered.signal()
            _ = releaseCache.wait(timeout: .now() + 5)
            lock.condition.lock()
            lock.condition.unlock()
            cacheDone.signal()
        }

        #expect(cacheEntered.wait(timeout: .now() + 2) == .success)

        // While Stream A's slow cache read is still parked, both Stream A's callback and Stream B's
        // callback on the shared serial delegate queue must complete without waiting on the cache.
        sharedDelegateQueue.async {
            lock.condition.lock()
            lock.condition.unlock()
            streamADelegateDone.signal()
        }
        sharedDelegateQueue.async {
            streamBDelegateDone.signal()
        }

        #expect(streamADelegateDone.wait(timeout: .now() + 1) == .success)
        #expect(streamBDelegateDone.wait(timeout: .now() + 1) == .success)

        releaseCache.signal()
        #expect(cacheDone.wait(timeout: .now() + 2) == .success)
    }

    @Test func byteSourceReleasesLockAroundCacheReadsAndCancelsOnWriteFailure() throws {
        let byteSource = try MemorySourceTests.code("Octo/Playback/ByteSource.swift")

        let lookAtSaved = try SourceText.slice(byteSource, from: "    private func lookAtSaved() {", to: "\n    }\n")
        #expect(try SourceText.at("condition.unlock()", in: lookAtSaved) < SourceText.at("StreamCache.shared.info(", in: lookAtSaved))
        #expect(try SourceText.at("StreamCache.shared.info(", in: lookAtSaved) < SourceText.at("condition.lock()", in: lookAtSaved))

        let lengthAskFrom = try SourceText.slice(byteSource, from: "    private func lengthAskFrom() -> Int64 {", to: "\n    }\n")
        #expect(try SourceText.at("condition.unlock()", in: lengthAskFrom) < SourceText.at("StreamCache.shared.savedRun(", in: lengthAskFrom))
        #expect(try SourceText.at("StreamCache.shared.savedRun(", in: lengthAskFrom) < SourceText.at("condition.lock()", in: lengthAskFrom))

        let readSaved = try SourceText.slice(byteSource, from: "    private func readSaved(", to: "\n    }\n")
        #expect(try SourceText.at("condition.unlock()", in: readSaved) < SourceText.at("StreamCache.shared.read(", in: readSaved))
        #expect(try SourceText.at("StreamCache.shared.read(", in: readSaved) < SourceText.at("condition.lock()", in: readSaved))

        // After readSaved releases and re-acquires condition, read() re-checks EOF and clamps end.
        let readMethod = try SourceText.slice(
            byteSource,
            from: "    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int {\n        condition.lock()",
            to: "\n    }\n")
        let afterReadSaved = try SourceText.slice(readMethod, from: "if let saved = readSaved(", to: "if let failure")
        #expect(afterReadSaved.contains("if let total, offset >= total { return 0 }"))
        #expect(afterReadSaved.contains("end = total.map { min(offset + Int64(count), $0) } ?? offset + Int64(count)"))

        // StreamCache.dropDetached uses dropIfPending (no double drop) and generation flushes pending drops.
        let cache = try MemorySourceTests.code("Octo/Data/StreamCache.swift")
        let dropDetached = try SourceText.slice(cache, from: "    nonisolated func dropDetached(", to: "\n    }\n")
        #expect(dropDetached.contains("await self.dropIfPending(key)"))
        #expect(!dropDetached.contains("await self.drop(key)"))
        let generation = try SourceText.slice(cache, from: "    func generation(_ key: String) -> Int {", to: "\n    }\n")
        #expect(generation.contains("dropIfGone(key)"))

        let handleResponse = try SourceText.slice(byteSource, from: "    func handleResponse(", to: "\n    }\n")
        #expect(handleResponse.contains("StreamCache.shared.dropDetached(savedKey)"))
        #expect(!handleResponse.contains("blocking {"))

        let handleData = try SourceText.slice(byteSource, from: "    func handleData(", to: "\n    }\n")
        #expect(handleData.contains("toCancel = task"))
        #expect(handleData.contains("task = nil"))
        #expect(handleData.contains("toCancel?.cancel()"))
    }

    @Test func deckOutputRebuildsEngineNodesAndObserverOnMediaServicesReset() throws {
        let output = try MemorySourceTests.code("Octo/Playback/DeckOutput.swift")
        let rebuild = try SourceText.slice(output, from: "    private func rebuildEngine() {", to: "\n    }\n")
        #expect(rebuild.contains("engine = AVAudioEngine()"))
        #expect(rebuild.contains("deck.rebuildNodes()"))
        #expect(rebuild.contains("wired = false"))
        #expect(rebuild.contains("observeConfigurationChange()"))

        let reset = try SourceText.slice(output, from: "forName: AVAudioSession.mediaServicesWereResetNotification", to: "})")
        #expect(reset.contains("guard let self else { return }"))
        #expect(reset.contains("self.rebuildEngine()"))
        #expect(reset.contains("if self.wanted { self.start() }"))
    }
}

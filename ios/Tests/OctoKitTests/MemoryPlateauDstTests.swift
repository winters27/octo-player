import AllocCount
import Foundation
import Testing
@testable import OctoKit

private struct SplitMix64 {
    var state: UInt64

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }

    mutating func nextInt(_ bound: Int) -> Int {
        Int(next() % UInt64(max(1, bound)))
    }
}

#if canImport(Glibc)
@_silgen_name("malloc_trim")
private func linuxMallocTrim(_ pad: Int) -> Int32
#endif

private struct ProcessSample {
    let rssBytes: Int64?
    let openFds: Int?

    static func current() -> ProcessSample {
        #if os(Linux)
        #if canImport(Glibc)
        _ = linuxMallocTrim(0)
        #endif
        var rssBytes: Int64?
        if let status = try? String(contentsOfFile: "/proc/self/status", encoding: .utf8) {
            for line in status.split(separator: "\n") where line.hasPrefix("VmRSS:") {
                let parts = line.split(whereSeparator: { $0 == " " || $0 == "\t" })
                if parts.count >= 2, let kb = Int64(parts[1]) {
                    rssBytes = kb * 1024
                }
                break
            }
        }
        let fds = (try? FileManager.default.contentsOfDirectory(atPath: "/proc/self/fd").count)
        return ProcessSample(rssBytes: rssBytes, openFds: fds)
        #else
        return ProcessSample(rssBytes: nil, openFds: nil)
        #endif
    }
}

private final class DstClock: @unchecked Sendable {
    private let lock = NSLock()
    private var nowMs: Int64 = 1_700_000_000_000

    var value: Int64 { lock.withLock { nowMs } }

    func advance(_ ms: Int64) { lock.withLock { nowMs += ms } }
}

private final class DstAcquisitionHost: AcquisitionHost, @unchecked Sendable {
    private let lock = NSLock()
    private var waitingFinds: [FindSong] = []
    private var serverEntries: [Acquisition] = []

    func setState(finds: [FindSong], entries: [Acquisition]) {
        lock.withLock {
            waitingFinds = finds
            serverEntries = entries
        }
    }

    func waiting() async -> [FindSong] { lock.withLock { waitingFinds } }

    func acquisitions() async throws -> [Acquisition]? { lock.withLock { serverEntries } }

    func takeIn(_ libraryId: String) async throws -> String? { nil }

    func adopt(_ findId: String, _ trackId: String) async {}

    func syncAndWait() async throws {}
}

private func makeValidProfileAnswer(_ id: String) -> TransitionProfileAnswer {
    var answer = TransitionProfileAnswer(id: id, ready: true, version: profileVersion)
    answer.durationMs = 180_000
    answer.bodyDb = -14.0
    var head = ProfileSection()
    head.startMs = 0
    head.hopMs = 100
    head.levels = Data(repeating: 170, count: 64).base64EncodedString()
    head.bodyDb = -14.0
    head.gateDb = -38.0
    var tail = ProfileSection()
    tail.startMs = 173_600
    tail.hopMs = 100
    tail.levels = Data(repeating: 170, count: 64).base64EncodedString()
    tail.bodyDb = -14.0
    tail.gateDb = -38.0
    answer.head = head
    answer.tail = tail
    return answer
}

private func makeIcyBlock(_ title: String) -> Data {
    var bytes = Array("StreamTitle='\(title)';StreamUrl='https://img.test/a.jpg';".utf8)
    let rem = bytes.count % 16
    if rem != 0 { bytes.append(contentsOf: repeatElement(0, count: 16 - rem)) }
    var block = Data([UInt8(bytes.count / 16)])
    block.append(contentsOf: bytes)
    return block
}

@Suite(.serialized)
struct MemoryPlateauDstTests {
    @Test func animatedArtBookBoundsLeftAloneUnder10kFailureBurst() async throws {
        let clock = DstClock()
        let book = AnimatedArtBook(offered: { true }, ask: { _ in .notNow }, now: { clock.value })
        let rssLimit: Int64 = 8 << 20
        var nextId = 0

        for _ in 0..<2_000 {
            _ = await book.art("burst-album-\(nextId)")
            nextId += 1
        }
        var warmup = ProcessSample.current()
        for _ in 0..<8_000 {
            _ = await book.art("burst-album-\(nextId)")
            nextId += 1
            if nextId % 500 == 0 {
                #expect(book.leftAloneCount <= AnimatedArtBook.kept)
            }
        }
        var end = ProcessSample.current()
        #expect(book.leftAloneCount <= AnimatedArtBook.kept)
        #expect(book.knownCount <= AnimatedArtBook.kept)

        if let w = warmup.rssBytes, let e = end.rssBytes, e - w > rssLimit {
            for _ in 0..<3 {
                try await Task.sleep(nanoseconds: 250_000_000)
                warmup = ProcessSample.current()
                for _ in 0..<8_000 {
                    _ = await book.art("burst-album-\(nextId)")
                    nextId += 1
                }
                end = ProcessSample.current()
                #expect(book.leftAloneCount <= AnimatedArtBook.kept)
                #expect(book.knownCount <= AnimatedArtBook.kept)
                if let rw = warmup.rssBytes, let re = end.rssBytes, re - rw <= rssLimit {
                    break
                }
            }
        }

        if let w = warmup.rssBytes, let e = end.rssBytes {
            #expect(e - w <= rssLimit, "AnimatedArtBook burst RSS grew by \(e - w) bytes")
        }
        clock.advance(animatedNotNowPauseMs + 2_000)
        _ = await book.art("burst-album-after-ttl")
        #expect(book.leftAloneCount <= 1)
    }

    @Test func liveStationCacheBounds10kBurstAndEvictsExpired() {
        var cache = LiveStationCache()
        let baseNow: Int64 = 1_700_000_000_000
        let sample = [LiveStation(uuid: "st-1", name: "Test FM", streamUrl: "https://radio.example/1", codec: "MP3")]
        for i in 0..<10_000 {
            cache.put("place-\(i)", sample, now: baseNow)
            #expect(cache.count <= LiveStationCache.defaultMaxEntries)
        }
        #expect(cache.count == LiveStationCache.defaultMaxEntries)
        #expect(cache.get("place-0", now: baseNow) == nil)
        #expect(cache.get("place-9999", now: baseNow) == sample)
        cache.put("fresh-after-ttl", sample, now: baseNow + liveCacheMs + 1)
        #expect(cache.count == 1)
    }

    @Test func icyTitleQueueBoundsAdversarialSmallMetaintBurst() {
        var reader = IcyReader(interval: 16)
        var queue = IcyTitleQueue()
        var soundIn: Int64 = 0
        var soundRead: Int64 = 0
        let audio = Data(repeating: 0xAA, count: 16)

        for i in 0..<10_000 {
            let chunk = audio + makeIcyBlock("Adversarial FM - Song \(i)")
            let split = reader.feedMarked(chunk)
            for mark in split.titles {
                queue.hold(mark.meta, at: soundIn + Int64(mark.at))
            }
            soundIn += Int64(split.sound.count)
            #expect(queue.count <= IcyTitleQueue.defaultMaxEntries)
        }
        #expect(queue.count == IcyTitleQueue.defaultMaxEntries)

        let early = queue.due(read: 16)
        #expect(early == [IcyMeta(title: "Adversarial FM - Song 0", url: "https://img.test/a.jpg")])
        soundRead = soundIn
        let remaining = queue.due(read: soundRead)
        #expect(remaining.last == IcyMeta(title: "Adversarial FM - Song 9999", url: "https://img.test/a.jpg"))
        #expect(queue.isEmpty)
    }

    @Test func tenThousandOpSeededPlateauAcrossCoreOctoKitSubsystems() async throws {
        var rng = SplitMix64(state: 0x5EED_6A10_1050_0001)
        let clock = DstClock()

        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("octokit-dst-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let profiles = TransitionProfiles(
            fetch: { id in id.hasSuffix("0") ? nil : makeValidProfileAnswer(id) },
            now: { Int(clock.value % 1_000_000_000) }
        )
        let artBook = AnimatedArtBook(
            offered: { true },
            ask: { id in
                if id.hasSuffix("0") { return .notNow }
                if id.hasSuffix("1") { return .none }
                return .found(AnimatedArt(square: AnimatedClip(video: "https://cdn.example/\(id).m3u8")))
            },
            now: { clock.value }
        )
        var radioCache = LiveStationCache()
        let host = DstAcquisitionHost()
        let progressWatch = ProgressWatch(host: host, clock: { clock.value }, sleep: { _ in })
        var icyQueue = IcyTitleQueue()
        var cappedMap = CappedMap<String, Int>(capacity: 64)
        var scoped = ScopedAccessTracker<String>(maxHeld: 64)
        var totalStarts = 0
        var totalStops = 0

        let lyricsAnswers = await MainActor.run {
            LyricsAnswers(LyricsCache(tempDir.appendingPathComponent("lyrics", isDirectory: true)), clock: { Int(clock.value % 1_000_000_000) })
        }
        var streamIndex = StreamCacheIndex(enabled: true)
        let catalog = try CatalogStore(path: ":memory:")
        let serverId = "server:dst.test"
        let sampleStation = [LiveStation(uuid: "s1", name: "Station", streamUrl: "https://radio.example/s1", codec: "MP3")]

        let rssLimit: Int64 = 12 << 20
        let fdLimit = 4
        var opCounter = 0

        func runStep() async throws {
            opCounter += 1
            let op = opCounter
            let bucket = rng.nextInt(10)
            let keyId = rng.nextInt(2_500)
            switch bucket {
            case 0:
                _ = await profiles.profile("prof-\(keyId)")
                let counts = profiles.cacheCounts
                #expect(counts.ready <= 64)
                #expect(counts.missing <= 256)
            case 1:
                _ = await artBook.art("alb-\(keyId)")
                #expect(artBook.leftAloneCount <= AnimatedArtBook.kept)
                #expect(artBook.knownCount <= AnimatedArtBook.kept)
            case 2:
                radioCache.put("geo-\(keyId)", sampleStation, now: clock.value)
                #expect(radioCache.count <= LiveStationCache.defaultMaxEntries)
            case 3:
                let findId = "find-\(keyId)"
                let find = FindSong(id: findId, sourceId: serverId, title: "Song \(keyId)", artist: "Artist", album: "Album",
                                    requestedAt: clock.value, adoptedId: "")
                let acq = Acquisition(id: "acq-\(keyId)", artist: "Artist", title: "Song \(keyId)", state: "failed",
                                      progress: 0, startedAt: "2026-12-10T00:00:00Z", error: "boom", libraryId: nil)
                host.setState(finds: [find], entries: [acq])
                _ = await progressWatch.poll(canArrive: true)
                host.setState(finds: [], entries: [])
                _ = await progressWatch.poll(canArrive: true)
                let counts = progressWatch.stateCounts
                #expect(counts.lastSeen <= 128)
                #expect(counts.highest == 0)
                #expect(counts.onScreen == 0)
            case 4:
                icyQueue.hold(IcyMeta(title: "Title \(op)", url: "https://img.test/\(keyId).jpg"), at: Int64(op * 16))
                #expect(icyQueue.count <= IcyTitleQueue.defaultMaxEntries)
                if op % 16 == 0 {
                    _ = icyQueue.due(read: Int64(op * 16))
                }
            case 5:
                cappedMap["k-\(keyId)"] = op
                if op % 7 == 0 { cappedMap["k-\(rng.nextInt(2_500))"] = nil }
                #expect(cappedMap.count <= 64)
                #expect(cappedMap.orderCount <= 160)
            case 6:
                let uri = "file:///tmp/song-\(keyId).flac"
                totalStarts += 1
                let evicted = scoped.adopt(uri, resource: uri, started: true)
                totalStops += evicted.count
                if op % 20 == 0 {
                    let released = scoped.sync(keepingActiveUris: [uri])
                    totalStops += released.count
                }
                #expect(scoped.heldCount <= 64)
                #expect(totalStarts == totalStops + scoped.heldCount)
            case 7:
                let songId = "lyr-\(keyId % 128)"
                let entry = CachedLyrics(savedAt: Int(clock.value % 1_000_000_000), lyrics: nil, askedOnline: true,
                                         lookupVersion: ONLINE_LOOKUP_VERSION)
                let (memCount, lyricsCap) = await MainActor.run { () -> (Int, Int) in
                    lyricsAnswers.keep(songId, entry)
                    _ = lyricsAnswers.saved(songId)
                    return (lyricsAnswers.memoryCount, LyricsAnswers.kept)
                }
                #expect(memCount <= lyricsCap)
            case 8:
                let cacheKey = "\(serverId)|song-\(keyId % 512)|audio/flac|raw"
                streamIndex.describe(cacheKey, contentLength: 65_536, mimeType: "audio/flac", nowMs: clock.value)
                streamIndex.wrote(cacheKey, offset: 0, count: 16_384, freshFile: true, nowMs: clock.value)
                let victims = streamIndex.evictions(limitBytes: 512 * 1024, incoming: 16_384, keeping: cacheKey)
                for victim in victims { streamIndex.drop(victim) }
                _ = streamIndex.takeDropped()
                #expect(streamIndex.usedBytes() <= 512 * 1024 + 65_536)
                #expect(streamIndex.dropped.isEmpty)
            default:
                let batch = (0..<8).map { j -> SourceTrack in
                    let tid = "\(keyId)-\(j)"
                    let title = "Track \(tid)"
                    return SourceTrack(
                        id: "\(serverId):\(tid)",
                        sourceId: serverId,
                        nativeId: tid,
                        title: title,
                        searchKey: searchKey(title),
                        sortKey: sortKey(title),
                        artist: "Artist",
                        artistId: "\(serverId):art",
                        album: "Album",
                        albumId: "\(serverId):alb",
                        trackNo: j + 1,
                        durationMs: 180_000,
                        addedAt: Int64(op),
                        artwork: "art",
                        relinkKey: relinkKey(albumArtist: "Artist", album: "Album", disc: nil, track: j + 1, title: title, durationMs: 180_000)
                    )
                }
                let alb = SourceAlbum(id: "\(serverId):alb", sourceId: serverId, nativeId: "alb", title: "Album",
                                      searchKey: "album", sortKey: "album", artist: "Artist", artistId: "\(serverId):art",
                                      songCount: batch.count, durationMs: 0, addedAt: Int64(op))
                let art = SourceArtist(id: "\(serverId):art", sourceId: serverId, name: "Artist",
                                       searchKey: "artist", sortKey: "artist", albumCount: 1, songCount: batch.count)
                try await catalog.replaceSource(serverId, tracks: batch, albums: [alb], artists: [art])
                try await catalog.rebuild(serverInUse: serverId)
                let found = try await catalog.searchTracks("track", limit: 5)
                #expect(!found.isEmpty)
            }
            clock.advance(5)
        }

        for _ in 0..<2_000 { try await runStep() }
        var warmup = ProcessSample.current()
        for _ in 0..<8_000 { try await runStep() }
        var endSample = ProcessSample.current()

        func exceeds(_ w: ProcessSample, _ e: ProcessSample) -> Bool {
            if let wr = w.rssBytes, let er = e.rssBytes, er - wr > rssLimit { return true }
            if let wf = w.openFds, let ef = e.openFds, ef - wf > fdLimit { return true }
            return false
        }

        if exceeds(warmup, endSample) {
            for _ in 0..<3 {
                try await Task.sleep(nanoseconds: 250_000_000)
                warmup = ProcessSample.current()
                for _ in 0..<8_000 { try await runStep() }
                endSample = ProcessSample.current()
                if !exceeds(warmup, endSample) { break }
            }
        }

        let releasedAll = scoped.sync(keepingActiveUris: [])
        totalStops += releasedAll.count
        #expect(scoped.heldCount == 0)
        #expect(totalStarts == totalStops)

        if let wRss = warmup.rssBytes, let eRss = endSample.rssBytes {
            let growth = max(0, eRss - wRss)
            print("IOS_DST_PLATEAU ops=\(opCounter) rss_warmup=\(wRss) rss_end=\(eRss) rss_delta=\(growth) fd_warmup=\(warmup.openFds ?? -1) fd_end=\(endSample.openFds ?? -1)")
            #expect(growth <= rssLimit, "VmRSS grew by \(growth) bytes between 2k and 10k ops")
        }
        if let wFd = warmup.openFds, let eFd = endSample.openFds {
            #expect(eFd - wFd <= fdLimit, "open FDs grew by \(eFd - wFd) between 2k and 10k ops")
        }
    }

    @Test func renderThreadClockAndSessionStayZeroAllocUnderAllocCount() throws {
        try #require(octo_alloc_supported() == 1, "AllocCount requires Linux glibc")
        let clock = DeckClock(bus: 0, rate: 1.0, latency: 2_400)
        let session = BlendSession(
            word: CommitWord(),
            timing: phoneBlendTiming(latencyFrames: 2_400, cycleFrames: 1_024, tickerMs: 40,
                                     mainLagMs: 50, ringLeadMs: 50, sinkBufferMs: 50)
        )
        let stage = DeckBlendStage(clock: clock)
        for _ in 0..<4 { clock.pulled(1_024) }
        octo_alloc_arm()
        for step in 0..<256 {
            let busFrame = Int64((step + 1) * 512)
            clock.pulled(512)
            _ = clock.bus(ofSource: busFrame)
            _ = clock.source(ofBus: busFrame)
            _ = stage.clock.renderedBus
            session.advance(to: busFrame, head: busFrame, outgoingMs: Double(step) * 10.66)
        }
        let allocs = octo_alloc_disarm()
        #expect(allocs == 0, "render hot path performed \(allocs) C heap allocations")
    }
}

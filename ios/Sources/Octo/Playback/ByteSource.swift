import Foundation
import OctoKit

/// Where a song's bytes come from, read from any place, a thread blocking until they are there.
protocol ByteSource: AnyObject, Sendable {
    /// The whole length, once known; blocks until then.
    func length() throws -> Int64
    /// Up to `count` bytes at `offset`; blocks until they are there. Fewer only at the end.
    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int
    /// The type the source says its bytes are, once known.
    var contentType: String? { get }
    /// The track duration announced in server stream headers, when present.
    var serverDurationMs: Int? { get }
    /// Stops every read, now and later.
    func cancel()
}

extension ByteSource {
    var serverDurationMs: Int? { nil }
}

/// A file on the phone.
final class LocalFile: ByteSource, @unchecked Sendable {
    private let handle: FileHandle
    private let size: Int64
    private let lock = NSLock()
    let contentType: String?

    init(url: URL, contentType: String? = nil) throws {
        guard let handle = try? FileHandle(forReadingFrom: url) else { throw PlayError(.fileNotFound, detail: url.lastPathComponent) }
        self.handle = handle
        size = Int64((try? handle.seekToEnd()) ?? 0)
        self.contentType = contentType
    }

    deinit { try? handle.close() }

    func length() throws -> Int64 { size }

    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int {
        lock.lock()
        defer { lock.unlock() }
        guard offset < size else { return 0 }
        try? handle.seek(toOffset: UInt64(offset))
        guard let data = try? handle.read(upToCount: count) else { throw PlayError(.ioUnspecified, detail: "file read") }
        data.copyBytes(to: buffer.assumingMemoryBound(to: UInt8.self), count: data.count)
        return data.count
    }

    func cancel() {}
}

/// A song's whole saved copy on the phone. A read of it that fails passes the copy over: that
/// read and every one after it come from the server.
final class SavedCopy: ByteSource, @unchecked Sendable {
    private let file: LocalFile
    private let server: @Sendable () throws -> RemoteFile
    private let lock = NSLock()
    private var fallback: RemoteFile?
    private var cancelled = false

    init(_ file: LocalFile, server: @escaping @Sendable () throws -> RemoteFile) {
        self.file = file
        self.server = server
    }

    var contentType: String? { file.contentType }
    var serverDurationMs: Int? { lock.withLock { fallback?.serverDurationMs } }

    func length() throws -> Int64 { try file.length() }

    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int {
        if let remote = lock.withLock({ fallback }) { return try remote.read(at: offset, into: buffer, count: count) }
        do {
            return try file.read(at: offset, into: buffer, count: count)
        } catch {
            let remote: RemoteFile = try lock.withLock {
                if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
                if let fallback { return fallback }
                let made = try server()
                fallback = made
                return made
            }
            return try remote.read(at: offset, into: buffer, count: count)
        }
    }

    func cancel() {
        let remote = lock.withLock {
            cancelled = true
            return fallback
        }
        remote?.cancel()
    }
}

/// Adapts a chunked `RemoteFile` (unknown `Content-Length`) into a progressive sequential
/// `LiveByteSource` so `LiveStreamDecoder` decodes bytes as they arrive instead of blocking until
/// 100% EOF.
final class ProgressiveByteSource: LiveByteSource, @unchecked Sendable {
    private let remote: RemoteFile
    private let lock = NSLock()
    private var offset: Int64 = 0

    init(_ remote: RemoteFile) { self.remote = remote }

    var contentType: String? { remote.contentType }
    var serverDurationMs: Int? { remote.serverDurationMs }

    func length() throws -> Int64 { try remote.length() }

    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int {
        try remote.read(at: offset, into: buffer, count: count)
    }

    func next(_ count: Int) throws -> Data {
        let pos = lock.withLock { offset }
        let chunk = try remote.readNext(at: pos, maxCount: count)
        if !chunk.isEmpty {
            lock.withLock { offset += Int64(chunk.count) }
        }
        return chunk
    }

    func cancel() { remote.cancel() }
}

/// A song read from the server by parts: what is asked for downloads into a file of its own on
/// the phone, from the place a read needs onwards, so the player can jump about and a part read
/// once is not fetched again. Each request is signed as it goes out (`sign`), so no address is
/// kept, and goes with the store its answers keep a sign-in page's cookies in. A sign-in page
/// answering in the server's place (a web page where a server song was asked for, or a 401 or 403
/// it is known by) is refused at once and not asked again. Any other failed request is tried
/// again after 0, 1 and 2 seconds; a refusal to load at all (no connection, no server) fails at
/// once.
final class RemoteFile: NSObject, ByteSource, @unchecked Sendable {
    private let sign: @Sendable () throws -> SignedStream
    /// The name the song is saved under among the songs kept on the phone, when it is kept.
    private let savedKey: String?
    /// Whether the phone is online now; a failed request is not tried again while it is not.
    private let online: @Sendable () -> Bool
    private let condition = NSCondition()
    private var held = ByteRanges()
    private var total: Int64?
    private var failure: PlayError?
    private var cancelled = false
    private var type: String?
    private var responseHeaders: [String: [String]] = [:]
    /// What each task went out with, by task, so its answers keep cookies in that request's
    /// store.
    private var asked: [Int: SignedStream] = [:]

    /// The request downloading now: where it started, where it writes next.
    private var task: URLSessionDataTask?
    private var taskStart: Int64 = 0
    private var writeAt: Int64 = 0
    private var errorsInARow = 0
    /// Whether the server sends a part of the song when asked, once an answer showed it.
    private var sendsParts: Bool?
    /// Whether what the saved songs know of this song was taken yet.
    private var savedLooked = false
    /// The saved copy could not be read: everything comes from the server.
    private var ignoreSaved = false
    /// The saved songs hold part of this song but not all: the server is asked before it opens
    /// whether it still sends the same file.
    private var savedPartly = false
    /// The server answered at least once.
    private var answered = false
    /// The player has had the length or bytes: from then on another file cannot take this one's
    /// place, and the song is opened again instead.
    private var served = false
    /// The video the server named for this song's stream (a song found online), once it did.
    private var video: String?
    /// Server-announced track duration in milliseconds from response headers, when present.
    private var announcedDurationMs: Int?
    /// Active range-probe task and semaphore, signalled immediately on `cancel()`.
    private var probeTask: URLSessionDataTask?
    private var probeDone: DispatchSemaphore?
    /// Writes the song's saved copy in order, under the generation of its saved copies when this
    /// file was made: once they are dropped (a version picked for the song), nothing it writes or
    /// describes lands. Nil when the song is not kept.
    private let savedWriter: SavedCopyWriter?

    private let file: URL
    private let handle: FileHandle

    /// How far ahead of the download a read may land before a new request starts there.
    private static let jumpAhead: Int64 = 512 * 1024

    init(savedKey: String? = nil, online: @escaping @Sendable () -> Bool = { true },
         sign: @escaping @Sendable () throws -> SignedStream) throws {
        self.sign = sign
        self.savedKey = savedKey
        self.online = online
        let made = savedKey.flatMap { key in try? blocking { await StreamCache.shared.generation(key) } } ?? 0
        savedWriter = savedKey.map { SavedCopyWriter(key: $0, generation: made) }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("playing", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        file = folder.appendingPathComponent(UUID().uuidString)
        FileManager.default.createFile(atPath: file.path, contents: nil)
        guard let handle = try? FileHandle(forUpdating: file) else { throw PlayError(.ioUnspecified, detail: "no room for the song") }
        self.handle = handle
        super.init()
    }

    deinit {
        savedWriter?.close()
        if let active = task {
            RemoteFilePool.shared.unregister(active.taskIdentifier)
            active.cancel()
        }
        let probe = probeTask
        if let probe {
            RemoteFilePool.shared.unregister(probe.taskIdentifier)
            probe.cancel()
        }
        probeDone?.signal()
        try? handle.close()
        try? FileManager.default.removeItem(at: file)
    }

    var contentType: String? {
        condition.lock()
        defer { condition.unlock() }
        return type
    }

    var serverDurationMs: Int? {
        condition.lock()
        defer { condition.unlock() }
        return announcedDurationMs
    }

    /// The whole byte length if already known without waiting for network EOF.
    var knownLength: Int64? {
        condition.lock()
        defer { condition.unlock() }
        return total
    }

    /// The headers of the first answer, once there is one.
    var headers: [String: [String]] {
        condition.lock()
        defer { condition.unlock() }
        return responseHeaders
    }

    /// Waits for the initial HTTP response headers (or saved copy length) without blocking until
    /// EOF when a transcoded stream omits `Content-Length`. Returns the total byte length if
    /// known, or `nil` for a chunked stream that should decode progressively.
    func waitForResponse() throws -> Int64? {
        condition.lock()
        defer { condition.unlock() }
        lookAtSaved()
        while true {
            if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
            if let failure { throw failure }
            if let total {
                if savedPartly && !answered && !ignoreSaved && online() {
                    if task == nil {
                        let askFrom = lengthAskFrom()
                        if cancelled || failure != nil { continue }
                        if task == nil { try start(from: askFrom) }
                    }
                    condition.wait(until: Date().addingTimeInterval(0.5))
                    continue
                }
                served = true
                return total
            }
            if answered {
                served = true
                return nil
            }
            if task == nil {
                let askFrom = lengthAskFrom()
                if cancelled || failure != nil || total != nil || answered { continue }
                if task == nil { try start(from: askFrom) }
            }
            condition.wait(until: Date().addingTimeInterval(0.5))
        }
    }

    /// Reads the next contiguous bytes starting at `offset` as soon as they arrive (for
    /// progressive decoding of chunked streams). Returns empty `Data` cleanly at EOF.
    func readNext(at offset: Int64, maxCount: Int) throws -> Data {
        condition.lock()
        defer { condition.unlock() }
        lookAtSaved()
        served = true
        while true {
            if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
            if let total, offset >= total { return Data() }
            let avail = held.contiguous(from: offset)
            if avail > 0 {
                let want = Int(min(avail, Int64(maxCount)))
                var buf = [UInt8](repeating: 0, count: want)
                let got = buf.withUnsafeMutableBytes { raw in
                    readHeld(offset, want, raw.baseAddress!)
                }
                return Data(buf.prefix(got))
            }
            if let failure { throw failure }
            if task == nil { try start(from: offset) }
            condition.wait(until: Date().addingTimeInterval(0.5))
        }
    }

    func length() throws -> Int64 {
        condition.lock()
        defer { condition.unlock() }
        lookAtSaved()
        while true {
            if let total {
                // A song saved in part is checked with the server first (when it can be reached):
                // the server may send another file for it now.
                if savedPartly && !answered && !ignoreSaved && failure == nil && !cancelled && online() {
                    if task == nil {
                        let askFrom = lengthAskFrom()
                        if cancelled || failure != nil || answered || ignoreSaved { continue }
                        if task == nil { try start(from: askFrom) }
                    }
                    condition.wait(until: Date().addingTimeInterval(0.5))
                    continue
                }
                served = true
                return total
            }
            if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
            if let failure { throw failure }
            if task == nil {
                let askFrom = lengthAskFrom()
                if cancelled || failure != nil || total != nil { continue }
                if task == nil { try start(from: askFrom) }
            }
            condition.wait(until: Date().addingTimeInterval(0.5))
        }
    }

    func read(at offset: Int64, into buffer: UnsafeMutableRawPointer, count: Int) throws -> Int {
        condition.lock()
        defer { condition.unlock() }
        lookAtSaved()
        served = true
        while true {
            if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
            if let total, offset >= total { return 0 }
            var end = total.map { min(offset + Int64(count), $0) } ?? offset + Int64(count)
            if held.covers(offset..<end) {
                return readHeld(offset, Int(end - offset), buffer)
            }
            if let saved = readSaved(offset, end, buffer) { return saved }
            if cancelled { throw PlayError(.ioUnspecified, detail: "stopped") }
            if let total, offset >= total { return 0 }
            end = total.map { min(offset + Int64(count), $0) } ?? offset + Int64(count)
            if held.covers(offset..<end) {
                return readHeld(offset, Int(end - offset), buffer)
            }
            if let failure { throw failure }
            if sendsParts == false {
                // A server that only sends the whole song: a look at its last bytes (for a tag)
                // finds none rather than waiting for all of it; anything else waits for the
                // download to get there.
                if let total, offset >= total - 128, offset > writeAt + Self.jumpAhead {
                    let length = Int(min(Int64(count), total - offset))
                    buffer.initializeMemory(as: UInt8.self, repeating: 0, count: length)
                    return length
                }
                if task == nil { try start(from: 0) }
            } else {
                let reaching = task != nil && offset >= taskStart && offset <= writeAt + Self.jumpAhead
                // The server is asked from where what is held (read from the saved songs) ends.
                if !reaching { try start(from: offset + held.contiguous(from: offset)) }
            }
            condition.wait(until: Date().addingTimeInterval(0.5))
        }
    }

    /// Asks for the first byte alone and answers whether the server sends parts of a song. The ask
    /// goes through this file's own session, so its redirects keep the server's rules and its
    /// answer's sign-in page cookies are kept.
    func answersRanges() -> Bool {
        guard let signed = try? sign() else { return false }
        var request = signed.request
        request.setValue("bytes=0-0", forHTTPHeaderField: "Range")
        let done = DispatchSemaphore(value: 0)
        final class Answer: @unchecked Sendable { var ranged = false }
        let answer = Answer()
        condition.lock()
        // A stopped file's session is gone, and no task may be made on it.
        if cancelled {
            condition.unlock()
            return false
        }
        let probe = RemoteFilePool.shared.probeTask(for: self, with: request) { _, response, _ in
            if let http = response as? HTTPURLResponse {
                storeCookies(of: http, in: signed.cookies, scope: signed.scope)
                var headers: [String: [String]] = [:]
                for (key, value) in http.allHeaderFields { headers["\(key)"] = ["\(value)"] }
                answer.ranged = OctoKit.answersRanges(headers)
            }
            done.signal()
        }
        asked[probe.taskIdentifier] = signed
        probeTask = probe
        probeDone = done
        condition.unlock()
        probe.resume()
        _ = done.wait(timeout: .now() + 20)
        probe.cancel()
        RemoteFilePool.shared.unregister(probe.taskIdentifier)
        condition.lock()
        asked[probe.taskIdentifier] = nil
        if probeTask === probe {
            probeTask = nil
            probeDone = nil
        }
        condition.unlock()
        return answer.ranged
    }

    func cancel() {
        condition.lock()
        cancelled = true
        let active = task
        task = nil
        let probe = probeTask
        let done = probeDone
        probeTask = nil
        probeDone = nil
        condition.broadcast()
        condition.unlock()
        active?.cancel()
        probe?.cancel()
        done?.signal()
        savedWriter?.close()
    }

    /// The share of the song held, for a progress line.
    var heldBytes: Int64 {
        condition.lock()
        defer { condition.unlock() }
        return held.total
    }

    // MARK: Inside, with the condition held

    private typealias SavedFacts = (length: Int64?, mimeType: String?, video: String?)

    /// What the saved songs know of this song (its whole length and type) is taken once, so a song
    /// saved in part opens without the server. Releases `condition` across the `StreamCache` query
    /// so pooled URLSession delegate callbacks never stall on the lock.
    private func lookAtSaved() {
        guard !savedLooked, let savedKey else { return }
        savedLooked = true
        let hadTotal = total != nil
        condition.unlock()
        let snapshot = (try? blocking { () async -> Unchecked<(SavedFacts?, Int64)> in
            let info = await StreamCache.shared.info(savedKey)
            let needRun = hadTotal || (info?.length ?? 0) > 0
            let run: Int64 = needRun ? await StreamCache.shared.savedRun(savedKey, from: 0) : 0
            return Unchecked((info, run))
        })?.value
        condition.lock()
        guard !cancelled, !ignoreSaved else { return }
        let info = snapshot?.0
        if total == nil, let length = info?.length, length > 0 { total = length }
        if type == nil { type = info?.mimeType }
        if video == nil { video = info?.video }
        if let total, let run = snapshot?.1 {
            savedPartly = run > 0 && run < total
        }
    }

    /// Where to ask the server from to learn the song's length: from its start, or, when the saved
    /// songs hold its start but not its length, from the last saved byte, so only what is missing
    /// comes down. Releases `condition` across the `StreamCache` hop so network callbacks never
    /// stall on the lock.
    private func lengthAskFrom() -> Int64 {
        guard let savedKey, !ignoreSaved else { return 0 }
        condition.unlock()
        let run = (try? blocking { await StreamCache.shared.savedRun(savedKey, from: 0) }) ?? 0
        condition.lock()
        guard !ignoreSaved else { return 0 }
        return max(0, run - 1)
    }

    /// Answers a read from the saved songs when they hold it. A read they hold all of is copied
    /// straight out; one they hold the start of has that start put with the bytes held here, so
    /// only the rest is asked of the server. A saved copy that cannot be read is passed over for
    /// the server's from then on. Releases `condition` across the `StreamCache` read so pooled
    /// network callbacks never stall behind disk I/O.
    private func readSaved(_ offset: Int64, _ end: Int64, _ buffer: UnsafeMutableRawPointer) -> Int? {
        guard let savedKey, !ignoreSaved else { return nil }
        let wanted = Int(end - offset)
        condition.unlock()
        let (run, length, fetchedData) = (try? blocking {
            let run = await StreamCache.shared.savedRun(savedKey, from: offset)
            guard run > 0 else { return Unchecked((Int64(0), 0, Data?.none)) }
            let length = Int(min(run, max(Int64(wanted), Self.savedPiece)))
            let data = await StreamCache.shared.read(savedKey, offset: offset, length: length)
            return Unchecked((run, length, data))
        })?.value ?? (Int64(0), 0, nil)
        condition.lock()
        guard !cancelled, !ignoreSaved, run > 0 else { return nil }
        guard let data = fetchedData, data.count == length else {
            ignoreSaved = true
            return nil
        }
        if length >= wanted {
            data.copyBytes(to: buffer.assumingMemoryBound(to: UInt8.self), count: wanted)
            return wanted
        }
        do {
            try handle.seek(toOffset: UInt64(offset))
            try handle.write(contentsOf: data)
            held.insert(offset..<(offset + Int64(length)))
        } catch {
            ignoreSaved = true
        }
        return nil
    }

    /// Asks again from where the download got to, after a moment that grows with each failure in
    /// a row: 0, 1, then 2 seconds.
    private func retryLater() {
        let wait = Double(min((errorsInARow - 1) * 1000, 5000)) / 1000
        let resumeAt = writeAt
        DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + wait) { [weak self] in
            guard let self else { return }
            self.condition.lock()
            if !self.cancelled && self.task == nil && self.failure == nil { try? self.start(from: resumeAt) }
            self.condition.unlock()
        }
    }

    /// How much of a saved stretch is put with the bytes held at once.
    private static let savedPiece: Int64 = 1 << 20

    private func readHeld(_ offset: Int64, _ count: Int, _ buffer: UnsafeMutableRawPointer) -> Int {
        do {
            try handle.seek(toOffset: UInt64(offset))
            let data = try handle.read(upToCount: count) ?? Data()
            data.copyBytes(to: buffer.assumingMemoryBound(to: UInt8.self), count: data.count)
            return data.count
        } catch {
            return 0
        }
    }

    private func start(from offset: Int64) throws {
        // The request before ends here: what it gathered for the saved copy goes on.
        savedWriter?.flush()
        task?.cancel()
        task = nil
        let signed: SignedStream
        do {
            signed = try sign()
        } catch let error as PlayError {
            failure = error
            condition.broadcast()
            throw error
        }
        var request = signed.request
        request.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
        request.timeoutInterval = 30
        let next = RemoteFilePool.shared.dataTask(for: self, with: request)
        asked[next.taskIdentifier] = signed
        task = next
        taskStart = offset
        writeAt = offset
        next.resume()
    }

    // MARK: Pooled session callbacks

    func handleResponse(dataTask: URLSessionDataTask, response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        condition.lock()
        defer { condition.unlock() }
        // The answer's sign-in page cookies are kept whatever it is, in the store of the client
        // that signed its request.
        if let http = response as? HTTPURLResponse, let signed = asked[dataTask.taskIdentifier] {
            storeCookies(of: http, in: signed.cookies, scope: signed.scope)
        }
        guard dataTask === task, let http = response as? HTTPURLResponse else {
            completionHandler(.cancel)
            return
        }
        // A sign-in page answering in the server's place (a web page where a server song was
        // asked for, or a 401 or 403 it is known by) is never played or saved, and not asked for
        // again.
        if let signed = asked[dataTask.taskIdentifier],
           signInPageInstead(of: http, sent: dataTask.originalRequest, scope: signed.scope) != nil {
            task = nil
            failure = PlayError(.signInPage, httpStatus: http.statusCode, detail: "a sign-in page answered")
            condition.broadcast()
            completionHandler(.cancel)
            return
        }
        guard (200..<300).contains(http.statusCode) else {
            task = nil
            errorsInARow += 1
            switch refusalAction(status: http.statusCode, offset: taskStart, errorsInARow: errorsInARow, online: online()) {
            case .reopen:
                // The server let go of the file the song was read from: the saved copy is fenced
                // immediately and dropped off the shared URLSession delegate queue so other active
                // streams never stall while the reopen opens the new file from its place.
                ignoreSaved = true
                if let savedKey {
                    StreamCache.shared.dropDetached(savedKey)
                }
                failure = PlayError(.sourceChanged, detail: "the server let go of the song's file")
            case .retry:
                retryLater()
            case .fail:
                failure = PlayError(.badHttpStatus, httpStatus: http.statusCode,
                                    retryAfter: retryAfterSeconds(http.value(forHTTPHeaderField: "Retry-After")),
                                    detail: "HTTP \(http.statusCode)")
            }
            condition.broadcast()
            completionHandler(.cancel)
            return
        }
        let answer = streamShapeOf(status: http.statusCode, contentType: http.mimeType,
                                   contentRange: http.value(forHTTPHeaderField: "Content-Range"),
                                   contentLength: http.expectedContentLength,
                                   video: http.value(forHTTPHeaderField: VIDEO_HEADER))
        let changed = StreamShape(type: type, total: total, video: video).differs(from: answer)
        if changed {
            // Another file than the one begun or saved (a whole FLAC for a listed preview, or
            // another video of a song found online): the saved copy goes with its length, type and
            // video, and nothing held of it is read again.
            ignoreSaved = true
            savedWriter?.note(.answered(contentLength: answer.total, mimeType: http.mimeType, video: answer.video))
            if served {
                // The player has read the other file: it opens the song again.
                task = nil
                failure = PlayError(.sourceChanged, detail: "the server sent another file")
                condition.broadcast()
                completionHandler(.cancel)
                return
            }
            held = ByteRanges()
            total = nil
            type = nil
            video = nil
            responseHeaders = [:]
            sendsParts = nil
            if http.statusCode == 206 && taskStart > 0 {
                // The new file is read from its start.
                completionHandler(.cancel)
                task = nil
                try? start(from: 0)
                condition.broadcast()
                return
            }
        }
        answered = true
        if responseHeaders.isEmpty {
            for (key, value) in http.allHeaderFields { responseHeaders["\(key)"] = ["\(value)"] }
        }
        if announcedDurationMs == nil {
            announcedDurationMs = headerDurationMs(responseHeaders)
        }
        if type == nil { type = http.mimeType }
        if video == nil { video = answer.video }
        if http.statusCode == 206, let range = http.value(forHTTPHeaderField: "Content-Range"),
           let whole = range.split(separator: "/").last.flatMap({ Int64($0) }) {
            if total == nil { total = whole }
            sendsParts = true
        } else {
            // The whole song came back from its start, whatever was asked.
            sendsParts = false
            writeAt = 0
            taskStart = 0
            if total == nil, http.expectedContentLength > 0 { total = http.expectedContentLength }
        }
        errorsInARow = 0
        // A changed file was described as the saved copy went, in that order.
        if !changed {
            savedWriter?.note(.describe(contentLength: total, mimeType: http.mimeType, video: answer.video))
        }
        condition.broadcast()
        completionHandler(.allow)
    }

    func handleData(dataTask: URLSessionDataTask, data: Data) {
        var toCancel: StreamJob?
        condition.lock()
        defer {
            condition.unlock()
            toCancel?.cancel()
        }
        guard dataTask === task else { return }
        do {
            try handle.seek(toOffset: UInt64(writeAt))
            try handle.write(contentsOf: data)
        } catch {
            toCancel = task
            task = nil
            failure = PlayError(.ioUnspecified, detail: "no room for the song")
            condition.broadcast()
            return
        }
        held.insert(writeAt..<(writeAt + Int64(data.count)))
        // Saved as it plays, under the song's stable name, so it plays again without the network.
        savedWriter?.add(data, at: writeAt)
        writeAt += Int64(data.count)
        condition.broadcast()
    }

    func handleRedirect(task: URLSessionTask, response: HTTPURLResponse,
                        newRequest request: URLRequest) -> URLRequest? {
        // Each hop keeps the server's rules for headers and its sign-in page's cookies, in the
        // store of the client that signed the request, and gets that client's sign-in page
        // headers at a gateway address.
        let signed = sent(task) ?? .outside(request)
        return hop(response: response, newRequest: request, first: task.originalRequest?.url,
                   cookies: signed.cookies, scope: signed.scope, headers: signed.headers)
    }

    /// What a task went out with, and so the store its answers keep cookies in.
    private func sent(_ task: URLSessionTask) -> SignedStream? {
        condition.withLock { asked[task.taskIdentifier] }
    }

    func remoteTask(_ finished: URLSessionTask, didCompleteWithError error: Error?) {
        ServerTrust.shared.noteEnd(of: finished.originalRequest, error)
        condition.lock()
        defer { condition.unlock() }
        asked[finished.taskIdentifier] = nil
        guard finished === task else { return }
        task = nil
        // The request ended: what it gathered for the saved copy goes on.
        savedWriter?.flush()
        if let error {
            let urlError = error as? URLError
            if urlError?.code == .cancelled { return }
            errorsInARow += 1
            if errorsInARow <= 3 && online() {
                retryLater()
            } else {
                let code: PlayErrorCode = urlError?.code == .timedOut ? .networkConnectionTimeout : .networkConnectionFailed
                failure = PlayError(code, detail: urlError.map { "\($0.code.rawValue)" } ?? "network")
            }
        } else if total == nil || writeAt < (total ?? 0) {
            // The answer ended: what came is all there is (a stream made on the way can be
            // shorter than it said it would be).
            if total == nil || held.covers(0..<writeAt) {
                total = writeAt
                // The saved copy takes the length the song really has, so it counts as whole.
                if held.covers(0..<writeAt) {
                    savedWriter?.note(.describe(contentLength: writeAt, mimeType: nil, video: nil))
                }
            }
        }
        condition.broadcast()
    }
}

private typealias StreamJob = URLSessionDataTask

/// Shared pooled `URLSession` for all `RemoteFile` streams so plays and skips reuse TCP/TLS/HTTP2
/// connections instead of paying a cold handshake per song, while keeping per-task delegate,
/// cookie-store, and redirect isolation intact.
private final class RemoteFilePool: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let shared = RemoteFilePool()

    private struct WeakOwner {
        weak var value: RemoteFile?
    }

    private let lock = NSLock()
    private var owners: [Int: WeakOwner] = [:]
    private lazy var session: URLSession = {
        let queue = OperationQueue()
        // Serial delegate queue guarantees chunks for every task arrive in strict
        // byte order so handleData never interleaves or transposes writes.
        queue.maxConcurrentOperationCount = 1
        queue.qualityOfService = .userInitiated
        let config = URLSessionConfiguration.default.namingOcto(Session.appVersion)
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        // Cookies are kept by the signing client's own store, never by the system.
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.httpMaximumConnectionsPerHost = 6
        return URLSession(configuration: config, delegate: self, delegateQueue: queue)
    }()

    func dataTask(for owner: RemoteFile, with request: URLRequest) -> StreamJob {
        let task = session.dataTask(with: request)
        lock.withLock { owners[task.taskIdentifier] = WeakOwner(value: owner) }
        return task
    }

    func probeTask(for owner: RemoteFile, with request: URLRequest,
                   completionHandler: @escaping @Sendable (Data?, URLResponse?, Error?) -> Void) -> StreamJob {
        let task = session.dataTask(with: request, completionHandler: completionHandler)
        lock.withLock { owners[task.taskIdentifier] = WeakOwner(value: owner) }
        return task
    }

    func unregister(_ taskIdentifier: Int) {
        lock.withLock { owners[taskIdentifier] = nil }
    }

    private func owner(of task: URLSessionTask) -> RemoteFile? {
        lock.withLock { owners[task.taskIdentifier]?.value }
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge)
        async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        await ServerTrust.shared.answer(challenge)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge)
        async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        await ServerTrust.shared.answer(challenge)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let owner = owner(of: dataTask) else {
            completionHandler(.cancel)
            return
        }
        owner.handleResponse(dataTask: dataTask, response: response, completionHandler: completionHandler)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let owner = owner(of: dataTask) else {
            dataTask.cancel()
            return
        }
        owner.handleData(dataTask: dataTask, data: data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        guard let owner = owner(of: task) else { return nil }
        return owner.handleRedirect(task: task, response: response, newRequest: request)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let owner = lock.withLock { owners.removeValue(forKey: task.taskIdentifier)?.value }
        owner?.remoteTask(task, didCompleteWithError: error)
    }
}

import Foundation

public struct MarkerEntry: Codable, Equatable, Sendable {
    public var tries: Int
    public var markedAt: Int64
    public var counted: Bool
    public var pid: Int32?
    public var overran: Bool

    public init(tries: Int = 0, markedAt: Int64 = 0, counted: Bool = false, pid: Int32? = nil, overran: Bool = false) {
        self.tries = tries
        self.markedAt = markedAt
        self.counted = counted
        self.pid = pid
        self.overran = overran
    }

    private enum K: String, CodingKey { case tries, markedAt, counted, pid, overran }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        tries = try c.decodeIfPresent(Int.self, forKey: .tries) ?? 0
        markedAt = try c.decodeIfPresent(Int64.self, forKey: .markedAt) ?? 0
        counted = try c.decodeIfPresent(Bool.self, forKey: .counted) ?? false
        pid = try c.decodeIfPresent(Int32.self, forKey: .pid)
        overran = try c.decodeIfPresent(Bool.self, forKey: .overran) ?? false
    }
}

public struct MarkerMap: Codable, Equatable, Sendable {
    public var items: [String: MarkerEntry] = [:]
    public init(items: [String: MarkerEntry] = [:]) { self.items = items }
}

/// `logs/crash-collecting.json`: what the collector is in the middle of.
public final class CollectorMarkers: @unchecked Sendable {
    private let file: URL
    private let lock = NSLock()

    public init(file: URL) { self.file = file }

    public func read() -> MarkerMap {
        lock.withLock { readUnlocked() }
    }

    private func readUnlocked() -> MarkerMap {
        (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(MarkerMap.self, from: $0) } ?? MarkerMap()
    }

    @discardableResult
    public func write(_ map: MarkerMap) -> Bool {
        lock.withLock { writeUnlocked(map) }
    }

    private func writeUnlocked(_ map: MarkerMap) -> Bool {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(map) else { return false }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        return (try? data.write(to: file, options: LogFiles.writeOptions)) != nil
    }

    private func change(_ edit: (inout [String: MarkerEntry]) -> Void) -> Bool {
        lock.withLock {
            var map = readUnlocked()
            edit(&map.items)
            return writeUnlocked(map)
        }
    }

    /// Marks an item for its next attempt: the tries stay, `counted` and `overran` clear, `markedAt` is now.
    public func mark(_ key: String, now: Int64, pid: Int32) -> Bool {
        change { items in
            var entry = items[key] ?? MarkerEntry()
            entry.markedAt = now
            entry.counted = false
            entry.overran = false
            entry.pid = pid
            items[key] = entry
        }
    }

    public func threw(_ key: String) -> Bool {
        change { items in
            var entry = items[key] ?? MarkerEntry()
            entry.tries += 1
            entry.counted = true
            items[key] = entry
        }
    }

    public func clear(_ key: String) -> Bool { change { $0[key] = nil } }

    /// Set by the timer: the item is still marked from `markedAt` and has not been counted.
    public func overran(_ key: String, markedAt: Int64) {
        _ = change { items in
            guard var entry = items[key], entry.markedAt == markedAt, !entry.counted else { return }
            entry.overran = true
            items[key] = entry
        }
    }
}

public protocol DeathEvidence {
    /// A crash payload for `pid` with frames in the collector's own types.
    func proof(pid: Int32) -> Bool
    /// A crash payload for `pid` with at least one named own frame and none in the collector's types.
    func explained(pid: Int32) -> Bool
}

public enum PoisonGuard {
    public static let maxTries = 3

    /// At a process's first run, for each marker left by an earlier process: a `counted` entry is left alone; proof skips the item at
    /// once; an `overran` entry counts a try; any other counts a try unless an explained death is on disk. Three tries skip.
    public static func atStart(_ map: MarkerMap, currentPid: Int32, evidence: DeathEvidence) -> (map: MarkerMap, skip: Set<String>) {
        var items: [String: MarkerEntry] = [:]
        var skip: Set<String> = []
        for (key, entry) in map.items {
            if entry.pid == currentPid {
                items[key] = entry
                continue
            }
            var next = entry
            if !entry.counted {
                if let pid = entry.pid, evidence.proof(pid: pid) {
                    skip.insert(key)
                    continue
                }
                if entry.overran || !(entry.pid.map { evidence.explained(pid: $0) } ?? false) { next.tries += 1 }
            }
            if next.tries >= maxTries {
                skip.insert(key)
                continue
            }
            items[key] = next
        }
        return (MarkerMap(items: items), skip)
    }
}

public struct SymbolStage: Codable, Equatable, Sendable {
    public var uuid: String
    public var pid: Int32
}

public struct CollectorState: Codable, Equatable, Sendable {
    public var firstRunAt: Int64 = 0
    public var launchesAfter: Int64 = 0
    public var reported: [String] = []
    public var symbolStage: SymbolStage?
    public var stageHits: [String: Int] = [:]
    public var doneKeys: [String: [String]] = [:]
    public var coveredPids: [Int32] = []
    public var heldLaunches: [String: [Int32]] = [:]

    public static let firstRunDays: Int64 = 7

    public init(firstRunAt: Int64 = 0) {
        self.firstRunAt = firstRunAt
        launchesAfter = firstRunAt - Self.firstRunDays * 86_400_000
    }

    private enum K: String, CodingKey { case firstRunAt, launchesAfter, reported, symbolStage, stageHits, doneKeys, coveredPids, heldLaunches }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        firstRunAt = try c.decodeIfPresent(Int64.self, forKey: .firstRunAt) ?? 0
        launchesAfter = try c.decodeIfPresent(Int64.self, forKey: .launchesAfter) ?? 0
        reported = try c.decodeIfPresent([String].self, forKey: .reported) ?? []
        symbolStage = try c.decodeIfPresent(SymbolStage.self, forKey: .symbolStage)
        stageHits = try c.decodeIfPresent([String: Int].self, forKey: .stageHits) ?? [:]
        doneKeys = try c.decodeIfPresent([String: [String]].self, forKey: .doneKeys) ?? [:]
        coveredPids = try c.decodeIfPresent([Int32].self, forKey: .coveredPids) ?? []
        heldLaunches = try c.decodeIfPresent([String: [Int32]].self, forKey: .heldLaunches) ?? [:]
    }
}

public enum DetailsRequest: Sendable {
    case crash(payload: CrashPayload, rendered: RenderedCrash, happenedAtMs: Int64)
    case hang(payload: CrashPayload, rendered: RenderedCrash, happenedAtMs: Int64, count: Int)
    case launch(launches: [StoredLaunch])
}

public struct CollectorDeps: @unchecked Sendable {
    public var logs: URL
    public var files: CrashFiles
    public var launchFile: URL
    public var own: OwnSymbols
    public var ownBinary: String
    public var pid: Int32
    public var clock: @Sendable () -> Int64
    public var installId: @Sendable () -> String?
    public var server: @Sendable () -> (id: String, facts: ServerFacts)?
    public var switchOn: @Sendable () -> Bool
    public var scrub: @Sendable () -> ScrubConfig
    public var details: @Sendable (DetailsRequest) -> String
    public var system: @Sendable (CrashPayload) -> String
    public var demangle: @Sendable () -> ((String) -> String?)?
    public var runningImage: @Sendable () -> MachOImage?
    public var send: @Sendable () async -> Void
    public var holdSeconds: Double = 10
    public var overranSeconds: Double = 10
    public var installRetrySeconds: Double = 30
    public var expired: ExpiryFlag = ExpiryFlag()
    public var write: CrashWriter = CrashFiles.systemWrite
    public var appInfo: @Sendable () -> (version: String, build: String, system: String) = { ("unknown", "", "") }
    /// When set, MetricKit payloads from other bundles (such as embedded extensions) are skipped.
    public var ownBundleId: String? = nil

    public init(logs: URL, files: CrashFiles, launchFile: URL, own: OwnSymbols, ownBinary: String, pid: Int32, clock: @escaping @Sendable () -> Int64,
                installId: @escaping @Sendable () -> String?, server: @escaping @Sendable () -> (id: String, facts: ServerFacts)?,
                switchOn: @escaping @Sendable () -> Bool, scrub: @escaping @Sendable () -> ScrubConfig,
                details: @escaping @Sendable (DetailsRequest) -> String, system: @escaping @Sendable (CrashPayload) -> String,
                demangle: @escaping @Sendable () -> ((String) -> String?)?, runningImage: @escaping @Sendable () -> MachOImage?,
                send: @escaping @Sendable () async -> Void) {
        self.logs = logs
        self.files = files
        self.launchFile = launchFile
        self.own = own
        self.ownBinary = ownBinary
        self.pid = pid
        self.clock = clock
        self.installId = installId
        self.server = server
        self.switchOn = switchOn
        self.scrub = scrub
        self.details = details
        self.system = system
        self.demangle = demangle
        self.runningImage = runningImage
        self.send = send
    }
}

public final class CrashCollector: @unchecked Sendable {
    public static let stateFile = "crash-collector.json"
    public static let markerFile = "crash-collecting.json"
    public static let launchProblem = "Did not finish starting"
    public static let hangProblem = "App hang"
    public static let collectorTypes: Set<String> = ["CrashCollector", "OwnSymbols", "SymbolReducer", "CrashRender"]

    private let deps: CollectorDeps
    private let queue = DispatchQueue(label: "app.winters.octo.crash-collector", qos: .utility)
    private let markers: CollectorMarkers
    private let store: CrashReportStore
    private var open = false
    private var pending = false
    private var running = false
    private var startedProcess = false
    private var retryArmed = false
    private var cachePhaseDone = false
    private var memo = CappedMap<String, SymbolTable>(capacity: 4)
    private var waiters: [CheckedContinuation<Void, Never>] = []
    private var skip: Set<String> = []

    public init(_ deps: CollectorDeps, store: CrashReportStore? = nil) {
        self.deps = deps
        markers = CollectorMarkers(file: deps.logs.appending(path: Self.markerFile))
        self.store = store ?? CrashReportStore.at(logsDir: deps.logs, clock: deps.clock, write: deps.write)
    }

    // MARK: Gate

    /// The unlock probe's latest answer: the gate is open only while it is `.unlocked`. Opening starts any waiting run.
    public func unlock(_ answer: UnlockAnswer) {
        queue.async {
            self.open = answer == .unlocked
            self.pump()
        }
    }

    /// Asks for a run; a run asked for while the gate is closed or another run is going waits and is merged with other requests.
    public func requestRun() {
        queue.async {
            self.pending = true
            self.pump()
        }
    }

    /// Returns once no run is going and none is waiting at an open gate.
    public func idle() async {
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            queue.async {
                if self.settled { done.resume() } else { self.waiters.append(done) }
            }
        }
    }

    internal var memoCount: Int { queue.sync { memo.count } }

    private var settled: Bool { !running && !(pending && open) }

    private func notifySettled() {
        guard settled else { return }
        memo.removeAll()
        let all = waiters
        waiters = []
        for waiter in all { waiter.resume() }
    }

    private func pump() {
        guard open, !running, pending else {
            notifySettled()
            return
        }
        pending = false
        running = true
        collect()
        Task {
            await deps.send()
            queue.async {
                self.cachePhase()
                self.running = false
                self.pump()
                self.notifySettled()
            }
        }
    }

    // MARK: Files

    private var stateURL: URL { deps.logs.appending(path: Self.stateFile) }

    private func readState() -> CollectorState? {
        (try? Data(contentsOf: stateURL)).flatMap { try? JSONDecoder().decode(CollectorState.self, from: $0) }
    }

    private func writeState(_ state: CollectorState) -> Bool {
        var bounded = state
        if bounded.reported.count > 200 { bounded.reported = Array(bounded.reported.suffix(200)) }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(bounded) else { return false }
        try? FileManager.default.createDirectory(at: deps.logs, withIntermediateDirectories: true)
        return (try? data.write(to: stateURL, options: LogFiles.writeOptions)) != nil
    }

    // MARK: Death evidence

    private struct Evidence: DeathEvidence {
        let collector: CrashCollector

        private func payloads(for pid: Int32) -> [(CrashPayload, SymbolTable?)] {
            collector.deps.files.files(kind: .crash).compactMap { file in
                guard let data = try? Data(contentsOf: file.url), let payload = CrashRender.parse(data), payload.pid == pid else { return nil }
                if let own = collector.deps.ownBundleId, let bundle = payload.bundleIdentifier, !bundle.isEmpty, bundle != own { return nil }
                let uuid = payload.attributedStack?.frames.first { $0.binaryName == collector.deps.ownBinary }?.binaryUUID
                return (payload, uuid.flatMap { collector.deps.own.load(uuid: $0) })
            }
        }

        private func names(_ payload: CrashPayload, _ table: SymbolTable?) -> (own: Int, collector: Bool) {
            let rendered = CrashRender.render(payload, ownBinary: collector.deps.ownBinary, table: table)
            let named = rendered.ownFrames.filter { !$0.name.isEmpty && !$0.name.hasPrefix("\(collector.deps.ownBinary)+0x") }
            let hit = named.contains { frame in
                let head = frame.name.split(separator: ".").first.map(String.init) ?? frame.name
                return CrashCollector.collectorTypes.contains(head)
            }
            return (named.count, hit)
        }

        func proof(pid: Int32) -> Bool { payloads(for: pid).contains { names($0.0, $0.1).collector } }

        func explained(pid: Int32) -> Bool {
            payloads(for: pid).contains { let made = names($0.0, $0.1); return made.own >= 1 && !made.collector }
        }
    }

    // MARK: A run

    private func armInstallRetry() {
        guard !retryArmed else { return }
        retryArmed = true
        queue.asyncAfter(deadline: .now() + deps.installRetrySeconds) {
            self.retryArmed = false
            self.pending = true
            self.pump()
        }
    }

    private func collect() {
        let now = deps.clock()
        guard let install = deps.installId() else {
            armInstallRetry()
            return
        }
        var state = readState() ?? CollectorState(firstRunAt: now)
        if readState() == nil, !writeState(state) { return }
        if !startedProcess {
            startedProcess = true
            if let stage = state.symbolStage {
                if stage.pid != deps.pid { state.stageHits[stage.uuid, default: 0] += 1 }
                state.symbolStage = nil
                guard writeState(state) else { return }
            }
            let started = PoisonGuard.atStart(markers.read(), currentPid: deps.pid, evidence: Evidence(collector: self))
            guard markers.write(started.map) else { return }
            skip = started.skip
            releaseHeld(&state, now: now, force: true)
            launchLoop(&state, install: install, now: now)
            guard writeState(state) else { return }
        }
        collectCrashes(&state, install: install)
        collectHangs(&state, install: install)
        releaseHeld(&state, now: deps.clock(), force: false)
        _ = writeState(state)
    }

    private func namesOff(_ uuid: String, _ state: CollectorState) -> Bool { (state.stageHits[uuid] ?? 0) >= 2 }

    private func writeStage(_ uuid: String, _ state: inout CollectorState) -> Bool {
        state.symbolStage = SymbolStage(uuid: uuid, pid: deps.pid)
        return writeState(state)
    }

    private func clearStage(_ state: inout CollectorState) {
        state.symbolStage = nil
        _ = writeState(state)
    }

    /// The table for a build's UUID: memoized, else the cached one, else (for the running build) built from the running binary.
    /// A stage entry is written before the naming and cleared after it.
    private func table(for uuid: String?, _ state: inout CollectorState) -> SymbolTable? {
        guard let uuid, !namesOff(uuid, state) else { return nil }
        let key = uuid.uppercased()
        if let known = memo[key] { return known }
        guard writeStage(uuid, &state) else { return nil }
        defer { clearStage(&state) }
        if let cached = deps.own.load(uuid: uuid) {
            memo[key] = cached
            return cached
        }
        guard let demangle = deps.demangle(), let image = deps.runningImage(), image.uuid.uppercased() == key,
              let built = OwnSymbols.build(image: image, demangle: demangle, expired: deps.expired) else { return nil }
        memo[key] = built
        return built
    }

    private func ownUuid(_ payload: CrashPayload) -> String? {
        payload.attributedStack?.frames.first { $0.binaryName == deps.ownBinary }?.binaryUUID
    }

    private func place(_ result: CrashPut, _ file: String, _ state: inout CollectorState, keys: [String], pid: Int32?) -> Bool {
        if case .failed = result { return false }
        state.reported += keys
        if let pid, !state.coveredPids.contains(pid) { state.coveredPids = Array((state.coveredPids + [pid]).suffix(50)) }
        return writeState(state)
    }

    private func serverFields() -> (id: String?, state: CrashState) {
        let found = deps.server()
        return (found?.id, CrashRules.stateAtCollection(found?.facts, switchOn: deps.switchOn()))
    }

    private struct CollectItem {
        let key: String
        let url: URL
        let writeMs: Int64
        let unprotected: Bool
    }

    /// A readable crash file 1.14.0 wrote has no machine copy; it counts as legacy only when older than this collector's first run.
    private func legacyItems(_ state: CollectorState) -> [CollectItem] {
        deps.files.readable().compactMap { url in
            let name = url.lastPathComponent
            let raw = deps.files.folder.appending(path: CrashFiles.crashPrefix + name.dropFirst(CrashFiles.readablePrefix.count))
            guard !FileManager.default.fileExists(atPath: raw.path),
                  let modified = (try? url.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate else { return nil }
            let ms = Int64(modified.timeIntervalSince1970 * 1_000)
            guard ms < state.firstRunAt else { return nil }
            return CollectItem(key: url.deletingPathExtension().lastPathComponent, url: url, writeMs: ms, unprotected: false)
        }
    }

    private func collectCrashes(_ state: inout CollectorState, install: String) {
        let cutoff = state.firstRunAt - CollectorState.firstRunDays * 86_400_000
        var items = deps.files.files(kind: .crash).map { CollectItem(key: $0.key, url: $0.url, writeMs: $0.writeMs, unprotected: $0.unprotected) }
        items += legacyItems(state)
        items = items.filter { !state.reported.contains($0.key) && !skip.contains($0.key) }.sorted { ($0.writeMs, $0.key) < ($1.writeMs, $1.key) }
        for item in items where item.writeMs < cutoff { state.reported.append(item.key) }
        items = items.filter { $0.writeMs >= cutoff }
        for file in items {
            let now = deps.clock()
            guard markers.mark(file.key, now: now, pid: deps.pid) else { return }
            queue.asyncAfter(deadline: .now() + deps.overranSeconds) { self.markers.overran(file.key, markedAt: now) }
            guard let data = try? Data(contentsOf: file.url), let payload = CrashRender.parse(data) else {
                state.reported.append(file.key)
                _ = markers.clear(file.key)
                continue
            }
            if let own = deps.ownBundleId, let bundle = payload.bundleIdentifier, !bundle.isEmpty, bundle != own {
                state.reported.append(file.key)
                _ = markers.clear(file.key)
                continue
            }
            let rendered = CrashRender.render(payload, ownBinary: deps.ownBinary, table: table(for: ownUuid(payload), &state))
            let details = deps.details(.crash(payload: payload, rendered: rendered, happenedAtMs: file.writeMs))
            let facts = CrashFacts(kind: "crash", installId: install, itemKey: file.key, appVersion: payload.appVersion ?? "unknown",
                                   build: payload.build ?? "", system: deps.system(payload), happenedAtMs: file.writeMs,
                                   signature: CrashSignature.hash(platform: "iphone", kind: "crash", keyLines: rendered.keyLines),
                                   problem: rendered.problem, place: rendered.place, placeShort: rendered.placeShort,
                                   message: file.unprotected ? nil : payload.composedMessage, top: rendered.top, details: details)
            let report = CrashReports.make(facts, config: deps.scrub())
            let server = serverFields()
            let put = store.put(report, state: server.state, serverId: server.id)
            guard place(put, file.key, &state, keys: [file.key], pid: payload.pid) else {
                _ = markers.clear(file.key)
                return
            }
            guard markers.clear(file.key) else { return }
        }
    }

    private func collectHangs(_ state: inout CollectorState, install: String) {
        let cutoff = state.firstRunAt - CollectorState.firstRunDays * 86_400_000
        let all = deps.files.files(kind: .hang).filter { !state.reported.contains($0.key) && !skip.contains($0.key) }
        for item in all where item.writeMs < cutoff {
            state.reported.append(item.key)
            deps.files.remove(item.url)
        }
        var parsed: [(file: CrashFile, signature: String)] = []
        var payloads: [String: (CrashPayload, RenderedCrash)] = [:]
        for file in all where file.writeMs >= cutoff {
            guard let data = try? Data(contentsOf: file.url), let payload = CrashRender.parse(data) else {
                state.reported.append(file.key)
                deps.files.remove(file.url)
                continue
            }
            if let own = deps.ownBundleId, let bundle = payload.bundleIdentifier, !bundle.isEmpty, bundle != own {
                state.reported.append(file.key)
                deps.files.remove(file.url)
                continue
            }
            let rendered = CrashRender.render(payload, ownBinary: deps.ownBinary, table: table(for: ownUuid(payload), &state))
            let signature = CrashSignature.hash(platform: "iphone", kind: "freeze", keyLines: ["", "", ""] + rendered.keyLines.dropFirst(3))
            payloads[file.key] = (payload, rendered)
            parsed.append((file, signature))
        }
        for group in HangFilter.group(parsed) {
            let lowest = group.lowest
            guard let (payload, rendered) = payloads[lowest.key] else { continue }
            let now = deps.clock()
            guard markers.mark(lowest.key, now: now, pid: deps.pid) else { return }
            queue.asyncAfter(deadline: .now() + deps.overranSeconds) { self.markers.overran(lowest.key, markedAt: now) }
            var details = deps.details(.hang(payload: payload, rendered: rendered, happenedAtMs: lowest.writeMs, count: group.count))
            if group.count > 1 { details = CrashWords.hangsInOneDelivery(group.count) + "\n" + details }
            let facts = CrashFacts(kind: "freeze", installId: install, itemKey: lowest.key, appVersion: payload.appVersion ?? "unknown",
                                   build: payload.build ?? "", system: deps.system(payload), happenedAtMs: lowest.writeMs, signature: group.signature,
                                   problem: Self.hangProblem, place: rendered.place, placeShort: rendered.placeShort, message: nil, top: rendered.top,
                                   details: details)
            let report = CrashReports.make(facts, config: deps.scrub())
            let server = serverFields()
            let put = store.put(report, state: server.state, serverId: server.id)
            let keys = group.files.map(\.key)
            guard place(put, lowest.key, &state, keys: keys, pid: payload.pid) else {
                _ = markers.clear(lowest.key)
                return
            }
            for file in group.files { deps.files.remove(file.url) }
            guard markers.clear(lowest.key) else { return }
        }
    }

    // MARK: Launch loop

    private func diskPids() -> Set<Int32> {
        var pids: Set<Int32> = []
        for kind in [CrashFileKind.crash, .hang] {
            for file in deps.files.files(kind: kind) {
                if let data = try? Data(contentsOf: file.url), let pid = CrashRender.parse(data)?.pid { pids.insert(pid) }
            }
        }
        return pids
    }

    /// Two or more foreground launches in a row that ended during launch, past `launchesAfter`, with no crash or hang covering one of
    /// them by process id, make one held `launch` report. Background launches, launches with no pid and launches that showed a launch
    /// screen line neither count nor break a run; the current launch is never read.
    private func launchLoop(_ state: inout CollectorState, install: String, now: Int64) {
        guard let launches = LaunchRecord.read(deps.launchFile) else { return }
        let candidates = launches.filter { $0.pid != deps.pid && $0.startedAtMs > state.launchesAfter }
        guard !candidates.isEmpty else { return }
        var run: [StoredLaunch] = []
        var best: [StoredLaunch] = []
        for launch in candidates {
            guard launch.kind == LaunchRecord.foregroundKind, launch.pid != nil, launch.line == nil else { continue }
            if launch.phase != LaunchPhase.active.rawValue {
                run.append(launch)
            } else {
                if run.count >= 2 { best = run }
                run = []
            }
        }
        if run.count >= 2 { best = run }
        if run.count == 1, let lone = run.first {
            state.launchesAfter = max(state.launchesAfter, lone.startedAtMs - 1)
        } else {
            state.launchesAfter = max(state.launchesAfter, candidates.map(\.startedAtMs).max() ?? 0)
        }
        guard let last = best.last else { return }
        let pids = best.compactMap(\.pid)
        let covered = Set(state.coveredPids).union(diskPids())
        guard covered.isDisjoint(with: pids) else { return }
        let key = "launch-\(last.startedAtMs)"
        let place = last.phase
        let info = deps.appInfo()
        let top = best.suffix(CrashReports.topLines).map { "\($0.phase) (\($0.kind))" }
        let facts = CrashFacts(kind: "launch", installId: install, itemKey: key, appVersion: info.version.isEmpty ? "unknown" : info.version,
                               build: info.build, system: info.system, happenedAtMs: last.startedAtMs,
                               signature: CrashSignature.hash(platform: "iphone", kind: "launch", keyLines: [place]),
                               problem: Self.launchProblem, place: place, message: nil, top: top, details: deps.details(.launch(launches: best)))
        let server = serverFields()
        let report = CrashReports.make(facts, config: deps.scrub())
        let releaseAt = now + Int64(deps.holdSeconds * 1_000)
        if case .stored = store.put(report, state: .held, serverId: server.id, releaseAt: releaseAt) {
            state.heldLaunches[report.id] = pids
            queue.asyncAfter(deadline: .now() + deps.holdSeconds) {
                var current = self.readState() ?? CollectorState(firstRunAt: self.deps.clock())
                self.releaseHeld(&current, now: self.deps.clock(), force: false)
                _ = self.writeState(current)
                self.requestRun()
            }
        }
    }

    /// A held launch report whose pids a crash or hang now covers is removed; one that is due (or, with `force`, any) is released.
    private func releaseHeld(_ state: inout CollectorState, now: Int64, force: Bool) {
        let covered = Set(state.coveredPids).union(diskPids())
        for record in store.list() where record.state == .held {
            let pids = state.heldLaunches[record.report.id] ?? []
            if !covered.isDisjoint(with: pids) {
                store.remove(record.report.id)
                state.heldLaunches[record.report.id] = nil
            } else if force || record.releaseAt <= now {
                let server = deps.server()
                store.update(record.report.id) { var next = $0
                    next.state = CrashRules.stateAtCollection(server?.facts, switchOn: deps.switchOn())
                    next.releaseAt = 0
                    return next
                }
                state.heldLaunches[record.report.id] = nil
            }
        }
    }

    // MARK: The cached table, after the items and the send

    /// Builds and stores the running build's table once per process when the cache lacks it, in a stage of its own.
    private func cachePhase() {
        guard !cachePhaseDone, open, let image = deps.runningImage() else { return }
        cachePhaseDone = true
        let uuid = image.uuid
        guard !FileManager.default.fileExists(atPath: deps.own.tableFile(uuid: uuid).path) else { return }
        var state = readState() ?? CollectorState(firstRunAt: deps.clock())
        guard !namesOff(uuid, state), let demangle = deps.demangle(), writeStage(uuid, &state) else { return }
        defer { clearStage(&state) }
        let built = memo[uuid.uppercased()] ?? OwnSymbols.build(image: image, demangle: demangle, expired: deps.expired)
        if let built { deps.own.store(built, uuid: uuid) }
    }
}

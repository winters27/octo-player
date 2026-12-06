import Foundation
import MetricKit
import OctoKit
import os
import UIKit

/// What the health log says about this build and this phone: the app's version and build, the
/// system version and the model identifier. None of them names the person or the phone.
struct DeviceFacts: Sendable {
    /// The system's name as the start line and the report write it.
    static let systemName = "iOS"
    /// The bundle id, whose parts the bug report's scrub never replaces.
    static var bundleId: String { Bundle.main.bundleIdentifier ?? "app.winters.octo" }

    let version: String?
    let build: String?
    let systemVersion: String
    let model: String
    let packageName: String

    /// "iOS 26.2, iPhone17,1".
    var system: String { "\(Self.systemName) \(systemVersion), \(model)" }

    @MainActor
    static var current: DeviceFacts {
        DeviceFacts(version: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
                    build: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String,
                    systemVersion: UIDevice.current.systemVersion, model: modelIdentifier(), packageName: bundleId)
    }

    /// The model identifier, such as iPhone17,1.
    private static func modelIdentifier() -> String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { raw in String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self) }
    }
}

/// Times as the health log and the report write them, in the phone's own time zone.
enum HealthTime {
    static func nowMs() -> Int64 { Int64((Date().timeIntervalSince1970 * 1_000).rounded()) }

    /// 2026-11-27T10:04:19
    static func stamp(_ ms: Int64) -> String { format(ms, "yyyy-MM-dd'T'HH:mm:ss") }

    /// 2026-11-27-1004, for the report's file name.
    static func fileStamp(_ ms: Int64) -> String { format(ms, "yyyy-MM-dd-HHmm") }

    /// 2026-11-27-100419, for a crash file's name.
    static func crashStamp(_ date: Date) -> String { format(Int64((date.timeIntervalSince1970 * 1_000).rounded()), "yyyy-MM-dd-HHmmss") }

    private static func format(_ ms: Int64, _ pattern: String) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = .current
        formatter.dateFormat = pattern
        return formatter.string(from: Date(timeIntervalSince1970: Double(ms) / 1_000))
    }
}

/// Where the health logs live: Application Support/logs, made with no file protection so a
/// launch's own lines can be written before the phone's first unlock (they hold nothing personal),
/// and kept out of backups.
enum DiagnosticsFiles {
    static let logs = URL.applicationSupportDirectory.appending(path: "logs", directoryHint: .isDirectory)
    static let launch = logs.appending(path: "launch.json")
    static let exits = logs.appending(path: "exits.json")
    static let crashes = logs.appending(path: "metrickit", directoryHint: .isDirectory)
    /// The report files made for sharing start with this, in the temporary folder.
    static let detailsPrefix = "octo-details-"
    /// The crash page's shared text files, in the temporary folder, swept like the report files.
    static let crashPrefix = "octo-crash-"
    static let crashesKept = CrashFiles.crashesKept

    /// Makes logs/ and metrickit/ with no file protection and keeps logs/ out of backups.
    static func prepare() {
        let files = FileManager.default
        for folder in [logs, crashes] {
            try? files.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.none])
            try? files.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: folder.path)
        }
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var folder = logs
        try? folder.setResourceValues(values)
    }

    /// Deletes every report file left in the temporary folder.
    static func sweepDetails() {
        let files = FileManager.default
        let folder = files.temporaryDirectory
        guard let names = try? files.contentsOfDirectory(atPath: folder.path) else { return }
        for name in names where name.hasPrefix(detailsPrefix) || name.hasPrefix(crashPrefix) {
            try? files.removeItem(at: folder.appending(path: name))
        }
    }

    /// The newest report's exit counts; none when there is no report yet.
    static func readExits() -> [ExitCount] {
        guard let data = try? Data(contentsOf: exits), !data.isEmpty else { return [] }
        return (try? JSONDecoder().decode([ExitCount].self, from: data)) ?? []
    }

    static func writeExits(_ counts: [ExitCount]) {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(counts) else { return }
        try? data.write(to: exits, options: [.atomic, .noFileProtection])
    }

    /// The machine copies and readable crash files of `logs/metrickit`.
    static var crashFolder: CrashFiles { CrashFiles(folder: crashes) }

    /// The newest readable crash file's text, as it was stored.
    static func newestCrash() -> String? { crashFolder.newestCrash() }
}

/// Writes the health log and the launch record on one serial utility queue, in the order they are
/// handed in, and mirrors each line to the unified log. A line that cannot be written before the
/// launch's parts exist is held and written once a write works.
final class HealthWriter: @unchecked Sendable {
    private let queue = DispatchQueue(label: "app.winters.octo.health", qos: .utility)
    private let log = HeldLog(log: RollingLog(folder: DiagnosticsFiles.logs))
    private let record = LaunchRecord(file: DiagnosticsFiles.launch)
    private let logger = Logger(subsystem: "app.winters.octo", category: "health")
    /// The launch before this one, once `begin` has read it. Queue only.
    private var previous: LaunchFacts?

    func line(_ text: String) {
        queue.async { self.write(text) }
    }

    /// Adds this process's launch to the record and keeps the one before it for the launch line.
    func begin(time: String, kind: String, atMs: Int64) {
        queue.async { self.previous = self.record.begin(time: time, kind: kind, atMs: atMs, pid: ProcessInfo.processInfo.processIdentifier) }
    }

    func launch(_ change: @escaping @Sendable (LaunchRecord) -> Void) {
        queue.async { change(self.record) }
    }

    func launchLine(time: String, kind: String, protected answer: UnlockAnswer?) {
        queue.async {
            self.write(HealthLines.launch(time: time, kind: kind, previous: self.previous, extra: HealthLines.launchExtra(protected: answer)))
        }
    }

    func exits(_ counts: [ExitCount], time: String) {
        queue.async {
            DiagnosticsFiles.writeExits(counts)
            if let line = HealthLines.exits(time: time, exits: counts) { self.write(line) }
        }
    }

    /// The launch screen showed a line: this launch's record keeps it.
    func screenLine(_ line: String) {
        queue.async { self.record.screenLine(line) }
    }

    /// One crash delivery: its machine copy and readable file first (when `save` is true), then
    /// the crash line, then `done`. Extension crashes pass `save: false` so they never evict
    /// main-app crash files from the bounded crash folder.
    func crash(_ payload: Data, endedAt: Date, pid: Int32?, save: Bool = true, line: String, then done: @escaping @Sendable () -> Void) {
        queue.async {
            if save {
                DiagnosticsFiles.crashFolder.save(payload: payload, kind: .crash, endedAt: endedAt, nowMs: HealthTime.nowMs(), pid: pid)
            }
            self.write(line)
            done()
        }
    }

    /// One hang delivery: a machine copy only for a main-app hang of 3,000 ms or more; the line always.
    func hang(_ payload: Data, endedAt: Date, nowMs: Int64, pid: Int32?, ms: Int64, save: Bool = true, line: String,
              then done: @escaping @Sendable () -> Void) {
        queue.async {
            if save && HangFilter.counts(ms: ms) {
                DiagnosticsFiles.crashFolder.save(payload: payload, kind: .hang, endedAt: endedAt, nowMs: nowMs, pid: pid)
            }
            self.write(line)
            done()
        }
    }

    /// The parts exist: from now on a line that cannot be written is let go.
    func stopHolding() {
        queue.async { self.log.stopHolding() }
    }

    /// Runs `done` after every queued write ahead of it finishes.
    func afterWrites(_ done: @escaping @Sendable () -> Void) {
        queue.async { done() }
    }

    /// Waits until everything handed in so far is written.
    func written() async {
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            queue.async { done.resume() }
        }
    }

    private func write(_ text: String) {
        logger.notice("\(text, privacy: .public)")
        log.write(text)
    }
}

/// The health log's one owner: the launch record and its window, the launch's kind by events, the
/// phase, unlock, catalog and copy lines, the memory sampler's lines, and MetricKit's reports. Made
/// first thing in the launch, before anything that reads the app's stores.
@MainActor
final class Diagnostics {
    static let shared = Diagnostics()

    let writer: HealthWriter
    /// When this process started, for `Up for` and the memory line's `min=`.
    private(set) var processStartMs = HealthTime.nowMs()
    private var started = false
    private var events: [TimedLaunchEvent] = []
    private var windowStartMs: Int64?
    private var kind: String?
    private var reached: [LaunchPhase: Int64] = [:]
    private var lastAnswer: UnlockAnswer?
    private var lastOpen: (result: CatalogOpenResult, code: Int32)?
    private var copies = 0
    private var copyPeakMb: Int64?
    private var settling: Task<Void, Never>?
    private let inbox: MetricKitInbox

    private init() {
        let writer = HealthWriter()
        self.writer = writer
        inbox = MetricKitInbox(writer: writer)
    }

    /// Whole minutes since this process started.
    var upMinutes: Int64 { max(0, HealthTime.nowMs() - processStartMs) / 60_000 }

    /// Once, first thing in the launch: the logs folder, the launch record's new launch (its kind
    /// unknown until its window settles it), the start line and the init phase, and MetricKit.
    func start() {
        guard !started else { return }
        started = true
        let now = HealthTime.nowMs()
        processStartMs = now
        DiagnosticsFiles.prepare()
        DiagnosticsFiles.sweepDetails()
        let facts = DeviceFacts.current
        writer.begin(time: HealthTime.stamp(now), kind: LaunchRecord.unknownKind, atMs: now)
        writer.line(HealthLines.start(time: HealthTime.stamp(now), version: facts.version, os: DeviceFacts.systemName,
                                      osVersion: facts.systemVersion, model: facts.model))
        phase(.`init`)
        MXMetricManager.shared.add(inbox)
        CrashCollectorHost.shared.requestRun()
    }

    /// The launch screen shows `line` (`LaunchLine`'s raw value): this launch's record keeps it, so a launch the person saw explained is
    /// never counted in a launch loop.
    func launchScreen(_ line: String) {
        writer.screenLine(line)
    }

    /// An event of the launch. The first one starts the launch window; the kind settles on the
    /// first foreground or background event within 10 s of that start, or as unknown after it.
    /// Once the kind is settled, events are no longer kept.
    func note(_ event: LaunchEvent) {
        guard kind == nil else { return }
        let now = HealthTime.nowMs()
        events.append(TimedLaunchEvent(event, atMs: now))
        if windowStartMs == nil, let start = LaunchRecord.kind(events: events, nowMs: now).startMs {
            windowStartMs = start
            let time = HealthTime.stamp(start)
            writer.launch { $0.started(time: time, atMs: start) }
            for phase in LaunchPhase.allCases where reached[phase] != nil { writePhase(phase) }
            settling = Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(LaunchRecord.windowMs + 50))
                self?.settle()
            }
        }
        settle()
    }

    private func settle() {
        guard kind == nil else { return }
        let now = HealthTime.nowMs()
        guard let settled = LaunchRecord.kind(events: events, nowMs: now).kind else { return }
        kind = settled
        events = []
        settling?.cancel()
        writer.launch { $0.settled(kind: settled) }
        writer.launchLine(time: HealthTime.stamp(now), kind: settled, protected: lastAnswer)
    }

    /// The launch reached `phase`. A phase reached before the window starts is written at the
    /// start; one already reached writes nothing.
    func phase(_ phase: LaunchPhase) {
        guard reached[phase] == nil else { return }
        let now = HealthTime.nowMs()
        reached[phase] = now
        writer.launch { $0.phase(phase, atMs: now) }
        if windowStartMs != nil { writePhase(phase) }
        if phase == .initEnd { writer.stopHolding() }
    }

    private func writePhase(_ phase: LaunchPhase) {
        guard let start = windowStartMs, let at = reached[phase] else { return }
        writer.line(HealthLines.phase(time: HealthTime.stamp(HealthTime.nowMs()), name: phase.rawValue,
                                      ms: LaunchRecord.phaseMs(reachedAtMs: at, windowStartMs: start)))
    }

    /// The unlock probe answered; a line when the answer differs from the last one, and the answer
    /// kept for the launch line.
    func unlock(_ answer: UnlockAnswer) {
        guard answer != lastAnswer else { return }
        lastAnswer = answer
        writer.line(HealthLines.unlock(time: HealthTime.stamp(HealthTime.nowMs()), answer: answer))
        CrashCollectorHost.shared.unlock(answer)
    }

    /// A catalog open's result; a line only when the result or the code differs from the last try's.
    func catalogOpen(result: CatalogOpenResult, ms: Int, code: Int32, walKB: Int?, tries: Int) {
        if let last = lastOpen, last.result == result, last.code == code { return }
        lastOpen = (result: result, code: code)
        writer.line(HealthLines.catalogOpen(time: HealthTime.stamp(HealthTime.nowMs()), result: result, ms: ms, code: code, walKB: walKB,
                                            tries: tries))
    }

    func catalogSetAside(kb: Int) {
        writer.line(HealthLines.catalogSetAside(time: HealthTime.stamp(HealthTime.nowMs()), kb: kb))
    }

    /// A library copy starts; its footprint is read now, at its end and with each sample between.
    func copyStart(origin: String) {
        copies += 1
        if copies == 1 { copyPeakMb = nil }
        raisePeak(MemoryReading.footprintMb())
        writer.line(HealthLines.copyStart(time: HealthTime.stamp(HealthTime.nowMs()), origin: origin, app: MemoryRelief.appWord()))
    }

    func copyEnd() {
        guard copies > 0 else { return }
        raisePeak(MemoryReading.footprintMb())
        writer.line(HealthLines.copyEnd(time: HealthTime.stamp(HealthTime.nowMs()), peakMb: copyPeakMb))
        copies -= 1
        if copies == 0 { copyPeakMb = nil }
    }

    /// A memory line from the sampler, with the footprint it read for the launch record and a
    /// running copy's peak.
    func memory(line: String, footprintMb: Int64?) {
        writer.line(line)
        raisePeak(footprintMb)
        let now = HealthTime.nowMs()
        writer.launch { $0.alive(footprintMb: footprintMb, atMs: now) }
    }

    func memoryWarning(beforeMb: Int64?, afterMb: Int64?) {
        writer.line(HealthLines.memoryWarning(time: HealthTime.stamp(HealthTime.nowMs()), beforeMb: beforeMb, afterMb: afterMb))
    }

    private func raisePeak(_ mb: Int64?) {
        guard copies > 0, let mb else { return }
        copyPeakMb = max(copyPeakMb ?? mb, mb)
    }
}

/// MetricKit's reports, on its own background queue: the newest exit counts go to exits.json and
/// an exits line, each crash to its own cleaned file and a crash line, each hang and disk-write
/// report to its line. Nothing else from MetricKit is kept.
final class MetricKitInbox: NSObject, MXMetricManagerSubscriber, @unchecked Sendable {
    private let writer: HealthWriter

    init(writer: HealthWriter) {
        self.writer = writer
    }

    func didReceive(_ payloads: [MXMetricPayload]) {
        for payload in payloads.sorted(by: { $0.timeStampEnd < $1.timeStampEnd }) {
            guard let metric = payload.applicationExitMetrics else { continue }
            writer.exits(Self.exitCounts(metric), time: HealthTime.stamp(HealthTime.nowMs()))
        }
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        for payload in payloads {
            let deliveryMs = HealthTime.nowMs()
            let time = HealthTime.stamp(deliveryMs)
            var sawDiagnostic = false
            for crash in payload.crashDiagnostics ?? [] {
                let process = CrashRender.processKind(data: crash.jsonRepresentation(), ownBundleId: DeviceFacts.bundleId)
                let own = process == .app
                if own { sawDiagnostic = true }
                let line = HealthLines.crash(time: time, extra: HealthLines.crashExtra(type: crash.exceptionType?.intValue,
                                                                                         code: crash.exceptionCode?.intValue,
                                                                                         signal: crash.signal?.intValue,
                                                                                         process: process))
                writer.crash(crash.jsonRepresentation(), endedAt: payload.timeStampEnd, pid: Self.pid(of: crash.metaData), save: own, line: line) {}
            }
            for hang in payload.hangDiagnostics ?? [] {
                let process = CrashRender.processKind(data: hang.jsonRepresentation(), ownBundleId: DeviceFacts.bundleId)
                let own = process == .app
                if own { sawDiagnostic = true }
                let ms = Int64(hang.hangDuration.converted(to: .milliseconds).value.rounded())
                writer.hang(hang.jsonRepresentation(), endedAt: payload.timeStampEnd, nowMs: deliveryMs, pid: Self.pid(of: hang.metaData), ms: ms,
                            save: own, line: HealthLines.hang(time: time, ms: ms, process: process)) {}
            }
            for writes in payload.diskWriteExceptionDiagnostics ?? [] {
                writer.line(HealthLines.diskWrites(time: time, mb: Int64(writes.totalWritesCaused.converted(to: .megabytes).value.rounded())))
            }
            if sawDiagnostic {
                writer.afterWrites { CrashCollectorHost.shared.requestRun() }
            }
        }
    }

    /// The process id MetricKit typed for the report (iOS 17 and later), which the JSON may lack.
    static func pid(of meta: MXMetaData) -> Int32? {
        if #available(iOS 17.0, *) { return meta.pid }
        return nil
    }

    /// The report's exit counts by side and kind, in the report's words.
    static func exitCounts(_ metric: MXAppExitMetric) -> [ExitCount] {
        let front = metric.foregroundExitData
        let back = metric.backgroundExitData
        return [
            ExitCount(side: "front", kind: "normal", count: front.cumulativeNormalAppExitCount),
            ExitCount(side: "front", kind: "abnormal", count: front.cumulativeAbnormalExitCount),
            ExitCount(side: "front", kind: "watchdog", count: front.cumulativeAppWatchdogExitCount),
            ExitCount(side: "front", kind: "memory limit", count: front.cumulativeMemoryResourceLimitExitCount),
            ExitCount(side: "front", kind: "bad access", count: front.cumulativeBadAccessExitCount),
            ExitCount(side: "front", kind: "illegal instruction", count: front.cumulativeIllegalInstructionExitCount),
            ExitCount(side: "back", kind: "normal", count: back.cumulativeNormalAppExitCount),
            ExitCount(side: "back", kind: "abnormal", count: back.cumulativeAbnormalExitCount),
            ExitCount(side: "back", kind: "watchdog", count: back.cumulativeAppWatchdogExitCount),
            ExitCount(side: "back", kind: "memory limit", count: back.cumulativeMemoryResourceLimitExitCount),
            ExitCount(side: "back", kind: "memory pressure", count: back.cumulativeMemoryPressureExitCount),
            ExitCount(side: "back", kind: "locked file", count: back.cumulativeSuspendedWithLockedFileExitCount),
            ExitCount(side: "back", kind: "bad access", count: back.cumulativeBadAccessExitCount),
            ExitCount(side: "back", kind: "illegal instruction", count: back.cumulativeIllegalInstructionExitCount),
            ExitCount(side: "back", kind: "CPU limit", count: back.cumulativeCPUResourceLimitExitCount),
            ExitCount(side: "back", kind: "background task timeout", count: back.cumulativeBackgroundTaskAssertionTimeoutExitCount),
        ]
    }
}

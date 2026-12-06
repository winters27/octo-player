import Foundation

public struct CrashFrame: Equatable, Sendable {
    public var binaryName: String?
    public var binaryUUID: String?
    public var offset: Int64
    public var address: Int64?
    public var sampleCount: Int

    public init(binaryName: String?, binaryUUID: String?, offset: Int64, address: Int64? = nil, sampleCount: Int = 1) {
        self.binaryName = binaryName
        self.binaryUUID = binaryUUID
        self.offset = offset
        self.address = address
        self.sampleCount = sampleCount
    }
}

public struct CrashStack: Equatable, Sendable {
    public var attributed: Bool
    public var frames: [CrashFrame]
}

public enum CrashProcessKind: String, Equatable, Sendable {
    case app
    case widgets
    case share
    case ext
}

public struct CrashPayload: Equatable, Sendable {
    public var pid: Int32?
    public var bundleIdentifier: String?
    public var exceptionType: Int?
    public var signal: Int?
    public var exceptionName: String?
    public var composedMessage: String?
    public var appVersion: String?
    public var build: String?
    public var osVersion: String?
    public var deviceType: String?
    public var stacks: [CrashStack]

    public var attributedStack: CrashStack? { stacks.first { $0.attributed } ?? stacks.first }
}

public struct RenderedCrash: Equatable, Sendable {
    public var problem: String
    public var place: String
    public var placeShort: String
    public var keyLines: [String]
    public var top: [String]
    public var text: String
    public var ownFrames: [NameFrame]
    public var namedOwn: Int
    /// The UUID of the crashed build's own frames, when any frame has one.
    public var ownUuid: String?
}

public enum CrashRender {
    public static let maxFrames = 512
    public static let textFrames = 60
    public static let threadFrames = 30
    public static let threads = 12
    public static let keyFrames = 5

    private static func int64(_ value: Any?) -> Int64? {
        if let v = value as? Int { return Int64(v) }
        if let v = value as? Int64 { return v }
        if let v = value as? Double { return Int64(v) }
        if let v = value as? NSNumber { return v.int64Value }
        return nil
    }

    /// From `callStackRootFrames[0]`, following `subFrames`, taking the child with the highest `sampleCount` (the first on a tie).
    public static func flatten(_ roots: [[String: Any]]) -> [CrashFrame] {
        guard var current = roots.first else { return [] }
        var out: [CrashFrame] = []
        while out.count < maxFrames {
            out.append(CrashFrame(binaryName: current["binaryName"] as? String, binaryUUID: current["binaryUUID"] as? String,
                                  offset: int64(current["offsetIntoBinaryTextSegment"]) ?? 0, address: int64(current["address"]),
                                  sampleCount: Int(int64(current["sampleCount"]) ?? 1)))
            guard let subs = current["subFrames"] as? [[String: Any]], var best = subs.first else { break }
            for sub in subs.dropFirst() where (int64(sub["sampleCount"]) ?? 1) > (int64(best["sampleCount"]) ?? 1) { best = sub }
            current = best
        }
        return out
    }

    public static func parse(_ data: Data) -> CrashPayload? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        let meta = object["diagnosticMetaData"] as? [String: Any] ?? [:]
        let reason = meta["exceptionReason"] as? [String: Any]
        var stacks: [CrashStack] = []
        if let tree = object["callStackTree"] as? [String: Any], let list = tree["callStacks"] as? [[String: Any]] {
            for stack in list {
                let roots = stack["callStackRootFrames"] as? [[String: Any]] ?? []
                stacks.append(CrashStack(attributed: (stack["threadAttributed"] as? Bool) == true, frames: flatten(roots)))
            }
        }
        return CrashPayload(pid: int64(meta["pid"]).map { Int32(truncatingIfNeeded: $0) },
                            bundleIdentifier: meta["bundleIdentifier"] as? String,
                            exceptionType: int64(meta["exceptionType"]).map(Int.init),
                            signal: int64(meta["signal"]).map(Int.init), exceptionName: reason?["exceptionName"] as? String,
                            composedMessage: reason?["composedMessage"] as? String, appVersion: meta["appVersion"] as? String,
                            build: meta["appBuildVersion"] as? String, osVersion: meta["osVersion"] as? String,
                            deviceType: meta["deviceType"] as? String, stacks: stacks)
    }

    /// Reads `diagnosticMetaData.bundleIdentifier` from a MetricKit JSON payload.
    public static func bundleIdentifier(of data: Data) -> String? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let meta = object["diagnosticMetaData"] as? [String: Any]
        else { return nil }
        return meta["bundleIdentifier"] as? String
    }

    /// Classifies a MetricKit diagnostic payload against the main app's bundle identifier so app
    /// extension crashes are tagged in logs without evicting main-app crash files.
    public static func processKind(bundleId: String?, ownBundleId: String) -> CrashProcessKind {
        guard let bundleId, !bundleId.isEmpty, bundleId != ownBundleId else { return .app }
        if bundleId.hasSuffix(".widgets") { return .widgets }
        if bundleId.hasSuffix(".share") { return .share }
        return .ext
    }

    /// Classifies a raw MetricKit JSON payload against the main app's bundle identifier.
    public static func processKind(data: Data, ownBundleId: String) -> CrashProcessKind {
        processKind(bundleId: bundleIdentifier(of: data), ownBundleId: ownBundleId)
    }

    private static let signals: [Int: String] = [4: "SIGILL", 5: "SIGTRAP", 6: "SIGABRT", 8: "SIGFPE", 9: "SIGKILL", 10: "SIGBUS", 11: "SIGSEGV",
                                                 13: "SIGPIPE"]
    private static let types: [Int: String] = [1: "EXC_BAD_ACCESS", 2: "EXC_BAD_INSTRUCTION", 3: "EXC_ARITHMETIC", 4: "EXC_EMULATION", 5: "EXC_SOFTWARE",
                                               6: "EXC_BREAKPOINT", 7: "EXC_SYSCALL", 8: "EXC_MACH_SYSCALL", 9: "EXC_RPC_ALERT", 10: "EXC_CRASH",
                                               11: "EXC_RESOURCE", 12: "EXC_GUARD", 13: "EXC_CORPSE_NOTIFY"]

    /// The title's problem: the exception's name, else the signal, else the exception type, never the message.
    public static func problem(_ payload: CrashPayload) -> String {
        if let name = payload.exceptionName, !Cuts.trim(name).isEmpty { return Cuts.singleLine(name) }
        if let signal = payload.signal { return signals[signal] ?? "Signal \(signal)" }
        if let type = payload.exceptionType { return types[type] ?? "Exception type \(type)" }
        return "Crash"
    }

    private static func hex(_ value: Int64) -> String { String(value, radix: 16) }

    /// The crash as the report shows it, with names from `table` for own frames (a frame is own when its `binaryName` is `ownBinary`).
    public static func render(_ payload: CrashPayload, ownBinary: String, table: SymbolTable?) -> RenderedCrash {
        func line(_ frame: CrashFrame, isZero: Bool, own: Bool) -> (text: String, key: String, name: NameFrame?) {
            if own {
                if let table, let found = table.name(forOffset: SymbolTable.resolveOffset(field: frame.offset, address: frame.address,
                                                                                         vmsize: table.textVmsize), isFrameZero: isZero) {
                    return (found.text, found.name, NameFrame(name: found.name, ownModule: found.own))
                }
                let bare = "\(ownBinary)+0x\(hex(frame.offset))"
                return (bare, bare, NameFrame(name: "", ownModule: false))
            }
            return ("\(frame.binaryName ?? "?")+0x\(hex(frame.offset))", "", nil)
        }
        let stack = payload.attributedStack?.frames ?? []
        var texts: [String] = []
        var own: [NameFrame] = []
        var keys: [String] = []
        var ownUuid: String?
        for (index, frame) in stack.enumerated() {
            let isOwn = frame.binaryName == ownBinary
            let made = line(frame, isZero: index == 0, own: isOwn)
            texts.append(made.text)
            if isOwn, let name = made.name {
                own.append(name)
                keys.append(made.key)
                if ownUuid == nil { ownUuid = frame.binaryUUID }
            }
        }
        let keyLines = [payload.exceptionType.map(String.init) ?? "", payload.signal.map(String.init) ?? "", payload.exceptionName ?? ""]
            + keys.prefix(keyFrames)
        let placeFrame = SymbolReducer.place(of: own)
        let place = placeFrame?.name ?? ""
        let short = place.split(separator: ".").suffix(2).joined(separator: ".")
        var lines = [DetailsHeading.crash.line,
                     "type=\(payload.exceptionType.map(String.init) ?? "?") signal=\(payload.signal.map(String.init) ?? "?") name=\(payload.exceptionName ?? "?")"]
        lines += texts.prefix(textFrames).map { "at " + $0 }
        let others = payload.stacks.filter { $0 != payload.attributedStack }
        if !others.isEmpty {
            lines.append(DetailsHeading.otherThreads.line)
            for (number, other) in others.prefix(threads).enumerated() {
                lines.append("thread \(number + 1)")
                for (index, frame) in other.frames.prefix(threadFrames).enumerated() {
                    lines.append("at " + line(frame, isZero: index == 0, own: frame.binaryName == ownBinary).text)
                }
            }
        }
        return RenderedCrash(problem: problem(payload), place: place, placeShort: short, keyLines: keyLines, top: texts, text: lines.joined(separator: "\n"),
                             ownFrames: own, namedOwn: own.filter { !$0.name.isEmpty && !$0.name.hasPrefix("\(ownBinary)+0x") }.count, ownUuid: ownUuid)
    }
}

/// The memory log's lines for one run: from the last `start` line at or before the launch's start stamp up to the next `start` line.
/// Never bounded by a payload's coarse timestamps. Nil when no `start` line precedes the stamp (the log has rolled past it).
public enum CrashLogWindow {
    private static func isStart(_ line: String) -> Bool {
        let parts = line.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
        return parts.count >= 2 && parts[1] == "start"
    }

    private static func time(_ line: String) -> String { String(line.prefix { $0 != " " }) }

    public static func lines(_ log: [String], startedAtStamp: String?) -> [String]? {
        guard let stamp = startedAtStamp else { return nil }
        var begin: Int?
        for (index, line) in log.enumerated() where isStart(line) && time(line) <= stamp { begin = index }
        guard let begin else { return nil }
        var end = log.count
        var next = begin + 1
        while next < log.count {
            if isStart(log[next]) {
                end = next
                break
            }
            next += 1
        }
        return Array(log[begin..<end])
    }
}

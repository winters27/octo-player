import Foundation
import Testing
@testable import OctoKit

enum CrashFixtures {
    static let ownUuid = "11111111-2222-3333-4444-555555555555"
    static let vmaddr: UInt64 = 0x1_0000_0000
    static let textStart: UInt64 = 0x1_0000_1000

    static func folder() -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "octo-crash-test-\(UUID().uuidString)", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static func frame(_ binary: String, _ offset: Int64, uuid: String = ownUuid, count: Int = 1, address: Int64? = nil,
                      subs: [[String: Any]] = []) -> [String: Any] {
        var out: [String: Any] = ["binaryName": binary, "binaryUUID": uuid, "offsetIntoBinaryTextSegment": offset, "sampleCount": count, "subFrames": subs]
        if let address { out["address"] = address }
        return out
    }

    static func chain(_ frames: [(String, Int64)], uuid: String = ownUuid) -> [String: Any] {
        var node: [String: Any]?
        for (binary, offset) in frames.reversed() { node = frame(binary, offset, uuid: uuid, subs: node.map { [$0] } ?? []) }
        return node ?? [:]
    }

    static func payload(pid: Int32? = 4242, type: Int? = 1, signal: Int? = 11, name: String? = nil, message: String? = nil,
                        frames: [(String, Int64)] = [("Octo", 0x1010), ("libsystem.dylib", 0x20)], uuid: String = ownUuid,
                        other: [(String, Int64)]? = nil, version: String = "1.14.0") -> Data {
        var meta: [String: Any] = ["appVersion": version, "appBuildVersion": "200", "osVersion": "iPhone OS 26.2 (23C55)", "deviceType": "iPhone17,1"]
        if let type { meta["exceptionType"] = type }
        if let signal { meta["signal"] = signal }
        if let pid { meta["pid"] = Int(pid) }
        var reason: [String: Any] = [:]
        if let name { reason["exceptionName"] = name }
        if let message { reason["composedMessage"] = message }
        if !reason.isEmpty { meta["exceptionReason"] = reason }
        var stacks: [[String: Any]] = [["threadAttributed": true, "callStackRootFrames": [chain(frames, uuid: uuid)]]]
        if let other { stacks.append(["threadAttributed": false, "callStackRootFrames": [chain(other, uuid: uuid)]]) }
        let root: [String: Any] = ["callStackTree": ["callStacks": stacks, "callStackPerThread": true], "diagnosticMetaData": meta]
        return (try? JSONSerialization.data(withJSONObject: root, options: [.sortedKeys])) ?? Data()
    }

    /// A thin 64-bit Mach-O: one `__TEXT` segment (vmaddr 0x100000000) whose `__text` runs 0x100001000 to 0x100002000.
    /// Symbols are `(name, address, type)`; type 0x0F is a defined external symbol, 0x24 a stab.
    static func machO(uuid: [UInt8] = Array(0..<16), symbols: [(String, UInt64, UInt8)]) -> Data {
        var data = Data()
        func put32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        func put64(_ v: UInt64) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        func name16(_ s: String) { var b = Array(s.utf8); b += [UInt8](repeating: 0, count: 16 - b.count); data.append(contentsOf: b) }
        var strings: [UInt8] = [0, 0]
        var strx: [UInt32] = []
        for symbol in symbols {
            strx.append(UInt32(strings.count))
            strings += Array(symbol.0.utf8) + [0]
        }
        let symoff: UInt32 = 232
        let stroff = symoff + UInt32(symbols.count * 16)
        put32(0xFEEDFACF); put32(0x0100000C); put32(0); put32(2); put32(3); put32(200); put32(0); put32(0)
        put32(0x1B); put32(24); data.append(contentsOf: uuid)
        put32(0x19); put32(152); name16("__TEXT"); put64(vmaddr); put64(0x10000); put64(0); put64(0x10000); put32(5); put32(5); put32(1); put32(0)
        name16("__text"); name16("__TEXT"); put64(textStart); put64(0x1000); put32(0x1000); put32(0); put32(0); put32(0); put32(0); put32(0); put32(0); put32(0)
        put32(0x2); put32(24); put32(symoff); put32(UInt32(symbols.count)); put32(stroff); put32(UInt32(strings.count))
        for (index, symbol) in symbols.enumerated() {
            put32(strx[index])
            data.append(contentsOf: [symbol.2, 1, 0, 0])
            put64(symbol.1)
        }
        data.append(contentsOf: strings)
        return data
    }

    /// The writer spy: records every write and refuses what the test asks it to.
    final class Writes: @unchecked Sendable {
        private let lock = NSLock()
        private var seen: [(name: String, protected: Bool)] = []
        var refuseProtected = false
        var refusePrefix: String?

        var all: [(name: String, protected: Bool)] { lock.withLock { seen } }

        var writer: CrashWriter {
            { data, url, protected in
                self.lock.withLock { self.seen.append((url.lastPathComponent, protected)) }
                if protected && self.refuseProtected { return false }
                if let prefix = self.refusePrefix, url.lastPathComponent.hasPrefix(prefix) { return false }
                return (try? data.write(to: url, options: .atomic)) != nil
            }
        }
    }

    /// The table for `names`: `(name, address, demangled)`.
    static func table(_ names: [(String, UInt64, String?)]) -> SymbolTable {
        let image = MachOImage.parse(machO(symbols: names.map { ("_" + $0.0, $0.1, 0x0F) }))!
        let map = Dictionary(uniqueKeysWithValues: names.compactMap { entry in entry.2.map { (entry.0, $0) } })
        return OwnSymbols.build(image: image, demangle: { map[$0] })!
    }
}

enum CrashFixtureFiles {
    /// The repo-root `fixtures/crash-issue/<name>`, found by walking up from this file.
    static func url(_ name: String, file: StaticString = #filePath) throws -> URL {
        var folder = URL(fileURLWithPath: "\(file)").deletingLastPathComponent()
        for _ in 0..<12 {
            let candidate = folder.appending(path: "fixtures/crash-issue/\(name)")
            if FileManager.default.fileExists(atPath: candidate.path) { return candidate }
            folder = folder.deletingLastPathComponent()
        }
        throw CocoaError(.fileNoSuchFile)
    }

    static func text(_ name: String) throws -> String { String(decoding: try Data(contentsOf: url(name)), as: UTF8.self) }
}

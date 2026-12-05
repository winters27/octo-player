import Foundation
#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

/// A flag a background task's expiry handler sets; the table build checks it between chunks.
public final class ExpiryFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false

    public init() {}

    public var isSet: Bool { lock.withLock { value } }
    public func set() { lock.withLock { value = true } }
    public func clear() { lock.withLock { value = false } }
}

public struct MachOImage: Sendable {
    public struct Symbol: Sendable {
        public let address: UInt64
        public let name: String
    }

    /// Uppercase, 8-4-4-4-12.
    public let uuid: String
    public let textVmaddr: UInt64
    public let textVmsize: UInt64
    public let textStart: UInt64
    public let textEnd: UInt64
    /// Non-stab symbols defined in a section whose address lies in `__text`, names as the string table has them.
    public let symbols: [Symbol]

    private static let magic64: UInt32 = 0xFEEDFACF
    private static let lcSegment64: UInt32 = 0x19
    private static let lcSymtab: UInt32 = 0x2
    private static let lcUuid: UInt32 = 0x1B
    private static let nStab: UInt8 = 0xE0
    private static let nType: UInt8 = 0x0E
    private static let nSect: UInt8 = 0x0E

    /// The image's UUID alone, for a quick check against a payload's.
    public static func uuid(of data: Data) -> String? {
        data.withUnsafeBytes { raw -> String? in
            guard raw.count >= 32, raw.loadUnaligned(fromByteOffset: 0, as: UInt32.self) == magic64 else { return nil }
            let count = Int(raw.loadUnaligned(fromByteOffset: 16, as: UInt32.self))
            var at = 32
            for _ in 0..<count {
                guard at + 8 <= raw.count else { return nil }
                let cmd = raw.loadUnaligned(fromByteOffset: at, as: UInt32.self)
                let size = Int(raw.loadUnaligned(fromByteOffset: at + 4, as: UInt32.self))
                if cmd == lcUuid, at + 24 <= raw.count { return format(uuid: (0..<16).map { raw[at + 8 + $0] }) }
                if size < 8 { return nil }
                at += size
            }
            return nil
        }
    }

    static func format(uuid bytes: [UInt8]) -> String {
        let hex = bytes.map { String(format: "%02X", $0) }.joined()
        let h = Array(hex)
        func part(_ a: Int, _ b: Int) -> String { String(h[a..<b]) }
        return "\(part(0, 8))-\(part(8, 12))-\(part(12, 16))-\(part(16, 20))-\(part(20, 32))"
    }

    /// Parses a thin 64-bit image; nil for anything else or a damaged one.
    public static func parse(_ data: Data) -> MachOImage? {
        data.withUnsafeBytes { raw -> MachOImage? in
            guard raw.count >= 32, raw.loadUnaligned(fromByteOffset: 0, as: UInt32.self) == magic64 else { return nil }
            let count = Int(raw.loadUnaligned(fromByteOffset: 16, as: UInt32.self))
            var uuid: String?
            var vmaddr: UInt64?
            var vmsize: UInt64 = 0
            var textRange: (UInt64, UInt64)?
            var symtab: (symoff: Int, nsyms: Int, stroff: Int, strsize: Int)?
            var at = 32
            for _ in 0..<count {
                guard at + 8 <= raw.count else { return nil }
                let cmd = raw.loadUnaligned(fromByteOffset: at, as: UInt32.self)
                let size = Int(raw.loadUnaligned(fromByteOffset: at + 4, as: UInt32.self))
                guard size >= 8, at + size <= raw.count else { return nil }
                switch cmd {
                case lcUuid where size >= 24:
                    uuid = format(uuid: (0..<16).map { raw[at + 8 + $0] })
                case lcSegment64 where size >= 72:
                    let name = (0..<16).map { raw[at + 8 + $0] }.prefix { $0 != 0 }
                    if String(decoding: name, as: UTF8.self) == "__TEXT" {
                        vmaddr = raw.loadUnaligned(fromByteOffset: at + 24, as: UInt64.self)
                        vmsize = raw.loadUnaligned(fromByteOffset: at + 32, as: UInt64.self)
                        let sections = Int(raw.loadUnaligned(fromByteOffset: at + 64, as: UInt32.self))
                        for index in 0..<sections {
                            let base = at + 72 + index * 80
                            guard base + 80 <= at + size else { break }
                            let sect = String(decoding: (0..<16).map { raw[base + $0] }.prefix { $0 != 0 }, as: UTF8.self)
                            if sect == "__text" {
                                let start = raw.loadUnaligned(fromByteOffset: base + 32, as: UInt64.self)
                                let length = raw.loadUnaligned(fromByteOffset: base + 40, as: UInt64.self)
                                textRange = (start, start &+ length)
                            }
                        }
                    }
                case lcSymtab where size >= 24:
                    symtab = (Int(raw.loadUnaligned(fromByteOffset: at + 8, as: UInt32.self)),
                              Int(raw.loadUnaligned(fromByteOffset: at + 12, as: UInt32.self)),
                              Int(raw.loadUnaligned(fromByteOffset: at + 16, as: UInt32.self)),
                              Int(raw.loadUnaligned(fromByteOffset: at + 20, as: UInt32.self)))
                default:
                    break
                }
                at += size
            }
            guard let uuid, let vmaddr, let textRange, let symtab, symtab.stroff + symtab.strsize <= raw.count,
                  symtab.symoff + symtab.nsyms * 16 <= raw.count else { return nil }
            var symbols: [Symbol] = []
            for index in 0..<symtab.nsyms {
                let entry = symtab.symoff + index * 16
                let strx = Int(raw.loadUnaligned(fromByteOffset: entry, as: UInt32.self))
                let type = raw[entry + 4]
                let value = raw.loadUnaligned(fromByteOffset: entry + 8, as: UInt64.self)
                guard type & nStab == 0, type & nType == nSect, value >= textRange.0, value < textRange.1, strx < symtab.strsize else { continue }
                var end = symtab.stroff + strx
                while end < symtab.stroff + symtab.strsize, raw[end] != 0 { end += 1 }
                let bytes = UnsafeRawBufferPointer(rebasing: raw[(symtab.stroff + strx)..<end])
                symbols.append(Symbol(address: value, name: String(decoding: bytes, as: UTF8.self)))
            }
            return MachOImage(uuid: uuid, textVmaddr: vmaddr, textVmsize: vmsize, textStart: textRange.0, textEnd: textRange.1, symbols: symbols)
        }
    }
}

public struct SymbolTable: Sendable, Equatable {
    public struct Entry: Sendable, Equatable {
        public var address: UInt64
        public var nameOffset: UInt32
        public var own: Bool
    }

    public static let formatVersion: UInt32 = 1
    public var textVmaddr: UInt64
    public var textVmsize: UInt64
    public var textStart: UInt64
    public var textEnd: UInt64
    public var entries: [Entry]
    public var blob: [UInt8]

    /// When `address` is present and `0 <= address - field < vmsize`, the offset is `address - field`, else `field`.
    public static func resolveOffset(field: Int64, address: Int64?, vmsize: UInt64) -> Int64 {
        if let address {
            let delta = address - field
            if delta >= 0, UInt64(delta) < vmsize { return delta }
        }
        return field
    }

    private func string(at offset: UInt32) -> String {
        let start = Int(offset)
        guard start < blob.count else { return "" }
        var end = start
        while end < blob.count, blob[end] != 0 { end += 1 }
        return String(decoding: blob[start..<end], as: UTF8.self)
    }

    /// The reduced name and ` + 0x<hex>` of the function holding `vmaddr + offset` (one less for every frame but a stack's first),
    /// or nil outside `__text`, before the first symbol, or on an empty name.
    public func name(forOffset offset: Int64, isFrameZero: Bool) -> (text: String, name: String, own: Bool)? {
        guard offset >= 0 else { return nil }
        let pc = textVmaddr &+ UInt64(offset)
        let target = isFrameZero ? pc : pc &- 1
        guard target >= textStart, target < textEnd else { return nil }
        var low = 0
        var high = entries.count
        while low < high {
            let mid = (low + high) / 2
            if entries[mid].address <= target { low = mid + 1 } else { high = mid }
        }
        guard low > 0 else { return nil }
        let entry = entries[low - 1]
        let name = string(at: entry.nameOffset)
        guard !name.isEmpty else { return nil }
        return ("\(name) + 0x\(String(pc - entry.address, radix: 16))", name, entry.own)
    }

    public func encode() -> Data {
        var data = Data("OSYM".utf8)
        func put32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        func put64(_ v: UInt64) { withUnsafeBytes(of: v.littleEndian) { data.append(contentsOf: $0) } }
        put32(Self.formatVersion)
        put32(UInt32(entries.count))
        put32(UInt32(blob.count))
        put64(textVmaddr)
        put64(textVmsize)
        put64(textStart)
        put64(textEnd)
        for entry in entries {
            put64(entry.address)
            put32(entry.nameOffset)
            put32(entry.own ? 1 : 0)
        }
        data.append(contentsOf: blob)
        return data
    }

    /// Nil for another magic or format version, or a size that does not fit.
    public static func decode(_ data: Data) -> SymbolTable? {
        data.withUnsafeBytes { raw -> SymbolTable? in
            let header = 4 + 12 + 32
            guard raw.count >= header, Array(raw[0..<4]) == Array("OSYM".utf8),
                  raw.loadUnaligned(fromByteOffset: 4, as: UInt32.self) == formatVersion else { return nil }
            let count = Int(raw.loadUnaligned(fromByteOffset: 8, as: UInt32.self))
            let blobSize = Int(raw.loadUnaligned(fromByteOffset: 12, as: UInt32.self))
            guard header + count * 16 + blobSize == raw.count else { return nil }
            var entries: [Entry] = []
            entries.reserveCapacity(count)
            for index in 0..<count {
                let at = header + index * 16
                entries.append(Entry(address: raw.loadUnaligned(fromByteOffset: at, as: UInt64.self),
                                     nameOffset: raw.loadUnaligned(fromByteOffset: at + 8, as: UInt32.self),
                                     own: raw.loadUnaligned(fromByteOffset: at + 12, as: UInt32.self) & 1 == 1))
            }
            return SymbolTable(textVmaddr: raw.loadUnaligned(fromByteOffset: 16, as: UInt64.self),
                               textVmsize: raw.loadUnaligned(fromByteOffset: 24, as: UInt64.self),
                               textStart: raw.loadUnaligned(fromByteOffset: 32, as: UInt64.self),
                               textEnd: raw.loadUnaligned(fromByteOffset: 40, as: UInt64.self), entries: entries,
                               blob: Array(raw[(header + count * 16)...]))
        }
    }
}

/// The runtime demangler through `dlsym`, or nil when it cannot be found (names are then off for the run).
public enum SwiftDemangle {
    private typealias Function = @convention(c) (UnsafePointer<CChar>?, Int, UnsafeMutablePointer<CChar>?, UnsafeMutablePointer<Int>?, UInt32)
        -> UnsafeMutablePointer<CChar>?

    public static func runtime() -> ((String) -> String?)? {
        #if canImport(Darwin) || canImport(Glibc)
        guard let handle = dlopen(nil, RTLD_NOW), let symbol = dlsym(handle, "swift_demangle") else { return nil }
        let function = unsafeBitCast(symbol, to: Function.self)
        return { mangled in
            let length = mangled.utf8.count
            return mangled.withCString { pointer -> String? in
                guard let out = function(pointer, length, nil, nil, 0) else { return nil }
                defer { free(out) }
                return String(cString: out)
            }
        }
        #else
        return nil
        #endif
    }
}

public final class OwnSymbols: @unchecked Sendable {
    public static let keep = 2
    public static let nameUnits = 120
    public let folder: URL
    private let write: CrashWriter

    public init(folder: URL, write: @escaping CrashWriter = CrashFiles.systemWrite) {
        self.folder = folder
        self.write = write
    }

    public func tableFile(uuid: String) -> URL {
        folder.appending(path: "symbols-\(uuid.replacingOccurrences(of: "-", with: "").lowercased()).bin")
    }

    /// The table: one entry per symbol in `__text`, sorted by address, names reduced (a symbol that does not demangle stays mangled,
    /// cut to 120 units; one that reduces to nothing is an empty name). Nil when the expiry flag is set between chunks.
    public static func build(image: MachOImage, demangle: (String) -> String?, expired: ExpiryFlag? = nil) -> SymbolTable? {
        var blob: [UInt8] = [0]
        var offsets: [String: UInt32] = ["": 0]
        var entries: [SymbolTable.Entry] = []
        entries.reserveCapacity(image.symbols.count)
        for (index, symbol) in image.symbols.enumerated() {
            if index % 512 == 0, expired?.isSet == true { return nil }
            let raw = symbol.name.hasPrefix("_") ? String(symbol.name.dropFirst()) : symbol.name
            var name = ""
            var own = false
            if let demangled = demangle(raw) {
                if let reduced = SymbolReducer.reduce(demangled, demangle: demangle) {
                    name = Cuts.cutUnits(reduced.name, nameUnits)
                    own = reduced.ownModule
                }
            } else {
                name = Cuts.cutUnits(raw, nameUnits)
            }
            let offset: UInt32
            if let known = offsets[name] {
                offset = known
            } else {
                offset = UInt32(blob.count)
                blob += Array(name.utf8) + [0]
                offsets[name] = offset
            }
            entries.append(SymbolTable.Entry(address: symbol.address, nameOffset: offset, own: own))
        }
        entries.sort { $0.address < $1.address }
        return SymbolTable(textVmaddr: image.textVmaddr, textVmsize: image.textVmsize, textStart: image.textStart, textEnd: image.textEnd,
                           entries: entries, blob: blob)
    }

    public func load(uuid: String) -> SymbolTable? {
        guard let data = try? Data(contentsOf: tableFile(uuid: uuid)) else { return nil }
        return SymbolTable.decode(data)
    }

    /// Written to a `.part` file with the class C option, then moved over the table; the newest two tables are kept.
    @discardableResult
    public func store(_ table: SymbolTable, uuid: String) -> Bool {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var excluded = folder
        try? excluded.setResourceValues(values)
        let target = tableFile(uuid: uuid)
        let part = target.appendingPathExtension("part")
        guard write(table.encode(), part, true) else {
            try? FileManager.default.removeItem(at: part)
            return false
        }
        if FileManager.default.fileExists(atPath: target.path) {
            _ = try? FileManager.default.replaceItemAt(target, withItemAt: part)
        } else {
            try? FileManager.default.moveItem(at: part, to: target)
        }
        if FileManager.default.fileExists(atPath: part.path) { try? FileManager.default.removeItem(at: part) }
        prune(keep: Self.keep)
        return FileManager.default.fileExists(atPath: target.path)
    }

    public func prune(keep: Int) {
        let files = FileManager.default
        let names = (try? files.contentsOfDirectory(atPath: folder.path)) ?? []
        for name in names where name.hasPrefix("symbols-") && name.hasSuffix(".part") { try? files.removeItem(at: folder.appending(path: name)) }
        let tables = names.filter { $0.hasPrefix("symbols-") && $0.hasSuffix(".bin") }.map { folder.appending(path: $0) }
        func modified(_ url: URL) -> Date {
            (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        }
        let ordered = tables.sorted { a, b in
            let left = modified(a)
            let right = modified(b)
            return left != right ? left > right : a.lastPathComponent > b.lastPathComponent
        }
        for old in ordered.dropFirst(keep) { try? files.removeItem(at: old) }
    }
}

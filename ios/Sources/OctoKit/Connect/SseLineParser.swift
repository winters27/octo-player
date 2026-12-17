// Reads server-sent events as bytes arrive: lines end at LF, CR LF or CR (even when a chunk ends
// between the two), `event:` names the next frame, `data:` lines join with newlines, a blank
// line ends the frame, and `:` lines are keepalives. Pure Swift, so it runs the same on Linux.
import Foundation

public struct SseFrame: Sendable, Equatable {
    public let name: String
    public let data: String

    public init(_ name: String, _ data: String) {
        self.name = name
        self.data = data
    }
}

public struct SseLineParser: Sendable {
    private var name = ""
    private var data = ""
    private var hasData = false
    private var pending: [UInt8] = []
    private var afterCR = false

    public init() {}

    /// The frames these bytes complete, in order.
    public mutating func feed(_ chunk: Data) -> [SseFrame] {
        var frames: [SseFrame] = []
        for byte in chunk {
            if byte == 0x0A && afterCR {
                afterCR = false
                continue
            }
            afterCR = byte == 0x0D
            if byte == 0x0A || byte == 0x0D {
                let text = String(decoding: pending, as: UTF8.self)
                pending.removeAll(keepingCapacity: true)
                if let frame = line(text) { frames.append(frame) }
            } else {
                pending.append(byte)
            }
        }
        return frames
    }

    /// One whole line; the frame it ends, if it ends one.
    public mutating func line(_ text: String) -> SseFrame? {
        if text.isEmpty { return dispatch() }
        if text.hasPrefix(":") { return nil }
        let field: Substring
        var value: Substring = ""
        if let colon = text.firstIndex(of: ":") {
            field = text[..<colon]
            value = text[text.index(after: colon)...]
            if value.hasPrefix(" ") { value = value.dropFirst() }
        } else {
            field = Substring(text)
        }
        switch field {
        case "event": name = String(value)
        case "data":
            if hasData { data.append("\n") }
            data.append(contentsOf: value)
            hasData = true
        default: break
        }
        return nil
    }

    private mutating func dispatch() -> SseFrame? {
        defer {
            name = ""
            data = ""
            hasData = false
        }
        guard hasData else { return nil }
        return SseFrame(name.isEmpty ? "message" : name, data)
    }
}

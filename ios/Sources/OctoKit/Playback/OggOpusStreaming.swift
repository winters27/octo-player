import COpus
import Foundation

// Ogg Opus decoded while its bytes are still coming: what a smaller Opus stream needs, since the
// phone's system reads no Ogg and the server makes the stream as it plays. `OggPages` cuts bytes
// into packets and `OggOpusStreaming` turns them into 48 kHz sound. Neither keeps what was played.

/// What both of Octo's Opus players hand out: interleaved 48 kHz frames, 0 at the end.
public protocol OpusSound: AnyObject {
    var channels: Int { get }
    func read(into out: UnsafeMutablePointer<Float>, frames: Int) throws -> Int
    func seek(toFrame frame: Int64)
}

extension OggOpusPlayer: OpusSound {}

struct OggPages {
    struct Packet: Equatable {
        var bytes: [UInt8]
        /// The granule the stream ends at, on the last packet of its last page.
        var endsAt: Int64?
    }

    private static let headerSize = 27
    private static let capture: [UInt8] = [0x4F, 0x67, 0x67, 0x53]

    private var waiting: [UInt8] = []
    private var partial: [UInt8] = []
    private var ready: [Packet] = []
    private var readyAt = 0

    mutating func push(_ bytes: some Collection<UInt8>) {
        waiting.append(contentsOf: bytes)
        var at = 0
        while let size = cutPage(at: at) { at += size }
        if at > 0 { waiting.removeFirst(at) }
    }

    mutating func next() -> Packet? {
        guard readyAt < ready.count else {
            ready.removeAll(keepingCapacity: true)
            readyAt = 0
            return nil
        }
        defer { readyAt += 1 }
        return ready[readyAt]
    }

    /// Cuts the page at `at` when all of it is here and answers how many bytes it took. Bytes that
    /// start no page are passed over one at a time.
    private mutating func cutPage(at: Int) -> Int? {
        guard waiting.count - at >= Self.headerSize else { return nil }
        guard waiting[at..<at + 4].elementsEqual(Self.capture) else { return 1 }
        let segments = Int(waiting[at + 26])
        let body = at + Self.headerSize + segments
        guard waiting.count >= body else { return nil }
        let lacing = waiting[(at + Self.headerSize)..<body]
        let size = lacing.reduce(0) { $0 + Int($1) }
        guard waiting.count >= body + size else { return nil }
        let isLast = waiting[at + 5] & 0x04 != 0
        let granule = (0..<8).reduce(UInt64(0)) { $0 | (UInt64(waiting[at + 6 + $1]) << (8 * UInt64($1))) }
        var offset = body
        for length in lacing {
            partial.append(contentsOf: waiting[offset..<offset + Int(length)])
            offset += Int(length)
            if length < 255 {
                ready.append(Packet(bytes: partial, endsAt: nil))
                partial = []
            }
        }
        if isLast, granule != UInt64.max, readyAt < ready.count { ready[ready.count - 1].endsAt = Int64(bitPattern: granule) }
        return body + size - at
    }
}

public final class OggOpusStreaming: OpusSound {
    public let channels: Int

    private let more: () throws -> [UInt8]
    private var pages: OggPages
    private let gain: Float
    private let decoder: OpaquePointer
    private var held: [Float]
    private var heldFrames = 0
    private var heldFrom = 0
    /// The stream's frames made so far, its pre-skip counted.
    private var made: Int64 = 0
    private var toSkip: Int
    private var ended = false

    /// Reads the stream's headers through `more`, which waits for the next bytes and answers none at
    /// the end. Nil for anything but a mono or stereo Opus stream.
    public init?(more: @escaping () throws -> [UInt8]) throws {
        var pages = OggPages()
        var headers: [[UInt8]] = []
        while headers.count < 2 {
            if let packet = pages.next() {
                headers.append(packet.bytes)
                continue
            }
            let bytes = try more()
            if bytes.isEmpty { return nil }
            pages.push(bytes)
        }
        let head = headers[0]
        guard head.count >= 19, head.starts(with: Array("OpusHead".utf8)), head[18] == 0, (1...2).contains(Int(head[9])),
              let decoder = Self.newDecoder(channels: Int(head[9])) else { return nil }
        self.more = more
        self.pages = pages
        self.decoder = decoder
        channels = Int(head[9])
        toSkip = Int(head[10]) | Int(head[11]) << 8
        gain = OggOpusPlayer.outputGain(head)
        held = [Float](repeating: 0, count: OggOpusPlayer.maxPacketFrames * channels)
    }

    deinit { opus_decoder_destroy(decoder) }

    private static func newDecoder(channels: Int) -> OpaquePointer? {
        var error: Int32 = 0
        guard let made = opus_decoder_create(Int32(OggOpusPlayer.rate), Int32(channels), &error) else { return nil }
        return error == OPUS_OK ? made : nil
    }

    public func read(into out: UnsafeMutablePointer<Float>, frames: Int) throws -> Int {
        var written = 0
        while written < frames {
            if heldFrames == 0 {
                if written > 0 && !hasPacket { return written }
                guard try decodeNext() else { break }
                continue
            }
            let count = min(frames - written, heldFrames)
            held.withUnsafeBufferPointer { source in
                (out + written * channels).update(from: source.baseAddress! + heldFrom * channels, count: count * channels)
            }
            written += count
            heldFrom += count
            heldFrames -= count
        }
        return written
    }

    /// A stream is played in order; another place in the song is another stream.
    public func seek(toFrame frame: Int64) {}

    private var waitingPacket: OggPages.Packet?

    private var hasPacket: Bool {
        if waitingPacket == nil { waitingPacket = pages.next() }
        return waitingPacket != nil
    }

    private func nextPacket() throws -> OggPages.Packet? {
        while !hasPacket {
            if ended { return nil }
            let bytes = try more()
            if bytes.isEmpty { ended = true } else { pages.push(bytes) }
        }
        defer { waitingPacket = nil }
        return waitingPacket
    }

    /// Decodes the next packet into `held`, less the pre-skip at the stream's start and what lies
    /// past its last granule. A packet libopus refuses becomes silence of its length, so the song
    /// keeps its time.
    private func decodeNext() throws -> Bool {
        guard let packet = try nextPacket() else { return false }
        let named = opusPacketFrames(packet.bytes)
        guard named > 0, !packet.bytes.starts(with: Array("OpusHead".utf8)), !packet.bytes.starts(with: Array("OpusTags".utf8)) else { return true }
        let produced: Int32 = packet.bytes.withUnsafeBufferPointer { bytes in
            held.withUnsafeMutableBufferPointer { pcm in
                opus_decode_float(decoder, bytes.baseAddress, Int32(bytes.count), pcm.baseAddress!, Int32(OggOpusPlayer.maxPacketFrames), 0)
            }
        }
        var frames = produced > 0 ? Int(produced) : min(named, OggOpusPlayer.maxPacketFrames)
        if produced <= 0 {
            for i in 0..<(frames * channels) { held[i] = 0 }
        } else if gain != 1 {
            for i in 0..<(frames * channels) { held[i] *= gain }
        }
        made += Int64(frames)
        if let end = packet.endsAt, end < made, made - end < Int64(frames) { frames -= Int(made - end) }
        let skipped = min(toSkip, frames)
        toSkip -= skipped
        heldFrom = skipped
        heldFrames = frames - skipped
        return true
    }
}

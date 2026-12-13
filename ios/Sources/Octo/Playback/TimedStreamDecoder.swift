import Foundation
import OctoKit

/// A smaller stream the server makes while it plays, read in order as it comes. No byte of it says
/// where a time is, so a jump opens it again from the second asked for (`open`, which is given the
/// place and answers where its stream starts) and leaves out what lies before the place.
final class TimedStreamDecoder: SongDecoding {
    struct Part {
        let decoder: any SongDecoding
        let bytes: any ByteSource
        let startMs: Int
    }

    let fileSampleRate: Double
    let channels: Int
    let durationMs: Int?
    let codecMime: String?
    let bitDepth: Int? = nil
    let bitrate: Int?

    private let outputRate: Double
    private let token: OpenToken
    private let open: (Int) throws -> Part
    private var part: Part?

    private static let skipFrames = 4_096

    init(first: Part, bitrate: Int?, outputRate: Double, token: OpenToken, open: @escaping (Int) throws -> Part) {
        part = first
        self.token = token
        self.open = open
        fileSampleRate = first.decoder.fileSampleRate
        channels = first.decoder.channels
        durationMs = first.bytes.serverDurationMs
        codecMime = first.decoder.codecMime
        self.bitrate = first.decoder.bitrate ?? bitrate
        self.outputRate = outputRate > 0 ? outputRate : first.decoder.fileSampleRate
    }

    func read(into buffers: [UnsafeMutablePointer<Float>], frames: Int) throws -> Int {
        guard let part else { return 0 }
        return try part.decoder.read(into: buffers, frames: frames)
    }

    func seek(toMs ms: Int) throws {
        if let part { token.letGo(part.bytes) }
        close()
        let next = try open(max(0, ms))
        part = next
        guard next.decoder.channels == channels else {
            throw PlayError(.parsingContainerMalformed, detail: "the stream changed its channels")
        }
        try skip(frames: Int(Double(max(0, ms - next.startMs)) * outputRate / 1_000))
    }

    private func skip(frames: Int) throws {
        guard frames > 0 else { return }
        let scratch = (0..<channels).map { _ in UnsafeMutablePointer<Float>.allocate(capacity: Self.skipFrames) }
        defer { for buffer in scratch { buffer.deallocate() } }
        var left = frames
        while left > 0 {
            let got = try read(into: scratch, frames: min(left, Self.skipFrames))
            if got == 0 { return }
            left -= got
        }
    }

    func close() {
        part?.decoder.close()
        part = nil
    }
}

import Foundation
import Testing
@testable import OctoKit

/// Octo's Opus decoder on a stream that is still coming, over what Octo really sends for a smaller
/// Opus stream (the Android tests' captures: a 10 s song from its start and from 6 s).
@Suite struct OggOpusStreamingTests {
    func sent(fromSecond second: Int) throws -> [UInt8] {
        let name = "app/src/test/resources/timed/opus-\(second).opus"
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent(name)
            if FileManager.default.fileExists(atPath: candidate.path) { return [UInt8](try Data(contentsOf: candidate)) }
            dir = dir.deletingLastPathComponent()
        }
        Issue.record("\(name) not found above \(#filePath)")
        return []
    }

    func coming(_ bytes: [UInt8], inPieces size: Int) -> () throws -> [UInt8] {
        var at = 0
        return {
            let piece = Array(bytes[at..<min(at + size, bytes.count)])
            at += piece.count
            return piece
        }
    }

    func readAll(_ sound: any OpusSound) throws -> [Float] {
        var all: [Float] = []
        var chunk = [Float](repeating: 0, count: 1_000 * sound.channels)
        while true {
            let got = try chunk.withUnsafeMutableBufferPointer { try sound.read(into: $0.baseAddress!, frames: 1_000) }
            if got == 0 { return all }
            all += chunk.prefix(got * sound.channels)
        }
    }

    func rewritten(_ bytes: [UInt8], pagesAfter offset: Int, _ change: (inout [UInt8], Int) -> Void) -> [UInt8] {
        var out = bytes
        var at = 0
        while at + 27 <= out.count {
            let segments = Int(out[at + 26])
            let size = out[(at + 27)..<(at + 27 + segments)].reduce(0) { $0 + Int($1) }
            if at >= offset { change(&out, at) }
            at += 27 + segments + size
        }
        return out
    }

    @Test(arguments: [1, 700, 16_384, 1_000_000])
    func aStreamPlaysTheSameSoundAsTheWholeFileHoweverItsBytesCome(piece: Int) throws {
        let bytes = try sent(fromSecond: 0)
        let file = try #require(OggOpus.read(bytes))
        let whole = try readAll(try #require(OggOpusPlayer(stream: file)))
        let stream = try #require(try OggOpusStreaming(more: coming(bytes, inPieces: piece)))
        let streamed = try readAll(stream)
        #expect(streamed == whole)
        #expect(abs(streamed.count / stream.channels - 480_000) <= 4_800)
    }

    @Test func aStreamFromTheSixthSecondHoldsTheRestOfTheSong() throws {
        let stream = try #require(try OggOpusStreaming(more: coming(try sent(fromSecond: 6), inPieces: 4_096)))
        #expect(abs(try readAll(stream).count / stream.channels - 192_000) <= 4_800)
    }

    @Test func aSongIsHeardBeforeItsEndHasCome() throws {
        let bytes = try sent(fromSecond: 0)
        var taken = 0
        let stream = try #require(try OggOpusStreaming(more: {
            defer { taken = min(taken + 2_048, bytes.count) }
            return Array(bytes[taken..<min(taken + 2_048, bytes.count)])
        }))
        var second = [Float](repeating: 0, count: 48_000 * stream.channels)
        let got = try second.withUnsafeMutableBufferPointer { try stream.read(into: $0.baseAddress!, frames: 48_000) }
        #expect(got > 0)
        #expect(taken < bytes.count / 2)
    }

    @Test func aBrokenConnectionIsAnErrorNotTheEndOfTheSong() throws {
        struct Broke: Error {}
        let next = coming(try sent(fromSecond: 0), inPieces: 8_192)
        var pieces = 0
        let stream = try #require(try OggOpusStreaming(more: {
            pieces += 1
            if pieces > 3 { throw Broke() }
            return try next()
        }))
        #expect(throws: Broke.self) { _ = try readAll(stream) }
    }

    @Test func whatIsNoOpusStreamIsRefused() throws {
        #expect(try OggOpusStreaming(more: coming(Array("<html>sign in</html>".utf8), inPieces: 8)) == nil)
        #expect(try OggOpusStreaming(more: coming([], inPieces: 8)) == nil)
    }

    @Test func aCopyFetchedInTwoPartsIsOneSong() throws {
        let bytes = try sent(fromSecond: 0)
        let stitched = rewritten(bytes, pagesAfter: bytes.count / 2) { out, page in out[page + 14] ^= 0xFF }
        let one = try #require(OggOpus.read(bytes))
        let two = try #require(OggOpus.read(stitched))
        #expect(stitched != bytes)
        #expect(two.packets == one.packets)
        #expect(two.lastGranule == one.lastGranule)
    }
}

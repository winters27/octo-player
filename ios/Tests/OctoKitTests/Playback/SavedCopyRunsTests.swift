import Foundation
import Testing
@testable import OctoKit

/// A saved copy's chunks gathered into runs, its notes kept in their place, and the stop once too
/// much waits.
@Suite struct SavedCopyRunsTests {
    typealias Runs = SavedCopyRuns<String>

    static func chunk(_ size: Int, _ byte: UInt8 = 1) -> Data { Data(repeating: byte, count: size) }

    /// What the items say, in order: a write as "w <offset> <length>", a note as its text.
    static func said(_ items: [Runs.Item]) -> [String] {
        items.map { item in
            switch item {
            case .write(let offset, let data): "w \(offset) \(data.count)"
            case .note(let note): note
            }
        }
    }

    /// 40 contiguous chunks of 32 KiB make one 1 MiB run of their bytes in order, and 256 KiB still
    /// gathering, sent on by a flush.
    @Test func contiguousChunksMakeOneRunAndARestGathering() {
        var runs = Runs()
        var out: [Runs.Item] = []
        var sent = Data()
        for i in 0..<40 {
            let piece = Self.chunk(32 << 10, UInt8(i))
            sent.append(piece)
            out += runs.add(piece, at: Int64(i * (32 << 10)))
        }
        #expect(Self.said(out) == ["w 0 1048576"])
        if case .write(_, let data) = out.first { #expect(data == sent.prefix(1 << 20)) }
        #expect(runs.openBytes == 256 << 10)
        #expect(runs.pending == 1_280 << 10)
        let rest = runs.flush()
        #expect(Self.said(rest) == ["w 1048576 262144"])
        if case .write(_, let data) = rest.first { #expect(data == sent.suffix(256 << 10)) }
        #expect(runs.flush().isEmpty)
    }

    @Test func aJumpSendsTheRunGatheringFirst() {
        var runs = Runs()
        #expect(runs.add(Self.chunk(1_000), at: 0).isEmpty)
        #expect(Self.said(runs.add(Self.chunk(500), at: 5_000)) == ["w 0 1000"])
        #expect(Self.said(runs.flush()) == ["w 5000 500"])
    }

    @Test func aNoteBetweenChunksKeepsItsPlace() {
        var runs = Runs()
        var out = runs.add(Self.chunk(100), at: 0)
        out += runs.note("described")
        out += runs.add(Self.chunk(100), at: 100)
        out += runs.flush()
        #expect(Self.said(out) == ["w 0 100", "described", "w 100 100"])
    }

    /// Past 16 MiB waiting the copy stops: the chunk that passed it and every later one are
    /// dropped, notes still go on, and what was handed on stops waiting once done.
    @Test func tooMuchWaitingStopsTheCopyButNotItsNotes() {
        var runs = Runs()
        var handed: [Runs.Item] = []
        for i in 0..<16 { handed += runs.add(Self.chunk(1 << 20), at: Int64(i) << 20) }
        #expect(handed.count == 16)
        #expect(runs.pending == 16 << 20)
        #expect(!runs.stopped)
        #expect(runs.add(Self.chunk(1 << 20), at: 16 << 20).isEmpty)
        #expect(runs.stopped)
        #expect(runs.pending == 16 << 20)
        #expect(runs.openBytes == 0)
        #expect(runs.add(Self.chunk(10), at: 17 << 20).isEmpty)
        #expect(Self.said(runs.note("answered")) == ["answered"])
        for item in handed { runs.done(item) }
        #expect(runs.pending == 0)
        #expect(runs.flush().isEmpty)
    }

    @Test func doneLowersWhatWaits() {
        var runs = Runs(runBytes: 100, pendingLimit: 1_000)
        let out = runs.add(Self.chunk(250), at: 0)
        #expect(Self.said(out) == ["w 0 100", "w 100 100"])
        #expect(runs.pending == 250)
        for item in out { runs.done(item) }
        #expect(runs.pending == 50)
        runs.done(.note("n"))
        #expect(runs.pending == 50)
    }
}

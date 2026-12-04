import Foundation
import Testing
@testable import OctoKit

@Suite struct OwnSymbolsTests {
    private let demangled: [String: String] = ["play": "Octo.Player.play(song: Octo.Song) -> ()", "remove": "Swift.Array.remove(at: Swift.Int) -> A",
                                               "thunk": "reabstraction thunk helper from @callee_guaranteed () -> () to @escaping @callee_guaranteed () -> ()"]

    private func image(_ extra: [(String, UInt64, UInt8)] = []) -> MachOImage {
        MachOImage.parse(CrashFixtures.machO(symbols: [("_play", 0x1_0000_1100, 0x0F), ("_remove", 0x1_0000_1200, 0x0F), ("_thunk", 0x1_0000_1300, 0x0F),
                                                        ("_stab", 0x1_0000_1400, 0x24), ("_outside", 0x1_0000_5000, 0x0F)] + extra))!
    }

    @Test func aMachOFixtureParsesUuidTextAndSymbols() {
        let parsed = image()
        #expect(parsed.uuid == "00010203-0405-0607-0809-0A0B0C0D0E0F")
        #expect(parsed.textVmaddr == 0x1_0000_0000)
        #expect(parsed.textStart == 0x1_0000_1000)
        #expect(parsed.textEnd == 0x1_0000_2000)
        #expect(parsed.symbols.map(\.name) == ["_play", "_remove", "_thunk"])
        #expect(MachOImage.uuid(of: CrashFixtures.machO(symbols: [])) == parsed.uuid)
        #expect(MachOImage.parse(Data([0, 1, 2, 3])) == nil)
    }

    @Test func everyAddressIsKeptAndAnEmptyNameIsNeverTheFunctionBefore() throws {
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        #expect(table.entries.count == 3)
        #expect(table.name(forOffset: 0x1104, isFrameZero: true)?.name == "Player.play")
        #expect(table.name(forOffset: 0x1304, isFrameZero: true) == nil)
        #expect(table.name(forOffset: 0x0100, isFrameZero: true) == nil)
        #expect(table.name(forOffset: 0x5000, isFrameZero: true) == nil)
    }

    @Test func theOwnModuleBitIsKeptPerName() throws {
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        #expect(table.name(forOffset: 0x1104, isFrameZero: true)?.own == true)
        #expect(table.name(forOffset: 0x1204, isFrameZero: true)?.own == false)
    }

    @Test func theTableRoundTripsThroughItsFormat() throws {
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        #expect(SymbolTable.decode(table.encode()) == table)
        var data = table.encode()
        data[4] = 9
        #expect(SymbolTable.decode(data) == nil)
        #expect(SymbolTable.decode(Data("OSYM".utf8)) == nil)
        #expect(SymbolTable.decode(table.encode().dropLast()) == nil)
    }

    @Test func aSymbolThatDoesNotDemangleStaysMangledCutTo120Units() throws {
        let long = "_" + String(repeating: "q", count: 300)
        let table = try #require(OwnSymbols.build(image: MachOImage.parse(CrashFixtures.machO(symbols: [(long, 0x1_0000_1100, 0x0F)]))!, demangle: { _ in nil }))
        #expect(table.name(forOffset: 0x1104, isFrameZero: true)?.name.count == 120)
    }

    @Test func theTableScansUtf8Bytes() throws {
        let table = try #require(OwnSymbols.build(image: MachOImage.parse(CrashFixtures.machO(symbols: [("_\u{00FC}n\u{00EF}", 0x1_0000_1100, 0x0F)]))!,
                                                  demangle: { _ in nil }))
        #expect(table.name(forOffset: 0x1104, isFrameZero: true)?.name == "\u{00FC}n\u{00EF}")
    }

    @Test func aCachedTableNamesAForeignUuid() throws {
        let folder = CrashFixtures.folder()
        let cache = OwnSymbols(folder: folder)
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        #expect(cache.load(uuid: "AAAAAAAA-0000-0000-0000-000000000000") == nil)
        #expect(cache.store(table, uuid: "AAAAAAAA-0000-0000-0000-000000000000"))
        let loaded = try #require(cache.load(uuid: "aaaaaaaa-0000-0000-0000-000000000000"))
        let payload = CrashRender.parse(CrashFixtures.payload(frames: [("Octo", 0x1104)], uuid: "AAAAAAAA-0000-0000-0000-000000000000"))!
        #expect(CrashRender.render(payload, ownBinary: "Octo", table: loaded).place == "Player.play")
        #expect(CrashRender.render(payload, ownBinary: "Octo", table: nil).place == "")
    }

    @Test func placeIsEqualWithAndWithoutTheCache() throws {
        let built = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        let cached = try #require(SymbolTable.decode(built.encode()))
        let payload = CrashRender.parse(CrashFixtures.payload(frames: [("Octo", 0x1204), ("Octo", 0x1104)]))!
        let fresh = CrashRender.render(payload, ownBinary: "Octo", table: built)
        let again = CrashRender.render(payload, ownBinary: "Octo", table: cached)
        #expect(fresh.place == again.place)
        #expect(fresh.keyLines == again.keyLines)
        #expect(fresh.text == again.text)
    }

    @Test func theCacheKeepsTheNewestTwo() throws {
        let folder = CrashFixtures.folder()
        let cache = OwnSymbols(folder: folder)
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        let ids = ["00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000003"]
        for (index, id) in ids.enumerated() {
            cache.store(table, uuid: id)
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_700_000_000 + Double(index) * 100)],
                                                  ofItemAtPath: cache.tableFile(uuid: id).path)
        }
        cache.prune(keep: 2)
        #expect(cache.load(uuid: ids[0]) == nil)
        #expect(cache.load(uuid: ids[1]) != nil)
        #expect(cache.load(uuid: ids[2]) != nil)
        let leftovers = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        #expect(!leftovers.contains { $0.hasSuffix(".part") })
    }

    @Test func theTableIsWrittenWithTheClassCOption() throws {
        let writes = CrashFixtures.Writes()
        let cache = OwnSymbols(folder: CrashFixtures.folder(), write: writes.writer)
        let table = try #require(OwnSymbols.build(image: image(), demangle: { demangled[$0] }))
        #expect(cache.store(table, uuid: "00000000-0000-0000-0000-000000000009"))
        #expect(writes.all.count == 1)
        #expect(writes.all[0].protected)
        #expect(writes.all[0].name.hasSuffix(".bin.part"))
    }

    @Test func anExpiredBuildWritesNothing() {
        let flag = ExpiryFlag()
        flag.set()
        #expect(OwnSymbols.build(image: image(), demangle: { demangled[$0] }, expired: flag) == nil)
    }
}

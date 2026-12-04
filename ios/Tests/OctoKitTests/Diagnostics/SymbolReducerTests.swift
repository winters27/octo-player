import Foundation
import Testing
@testable import OctoKit

@Suite struct SymbolReducerTests {
    private let mangled: [String: String] = ["$s4Octo3FooC": "Octo.Foo", "$s4Octo4SongC5titleSSvg": "Octo.Song.title.getter : Swift.String"]

    private func reduce(_ symbol: String) -> SymbolReducer.Reduced? { SymbolReducer.reduce(symbol, demangle: { mangled[$0] }) }

    private let table: [(String, String, Bool)] = [
        ("Octo.Player.play(song: Octo.Song) -> ()", "Player.play", true),
        ("merged Octo.Player.play(song: Octo.Song) -> ()", "Player.play", true),
        ("@objc Octo.AppDelegate.application(_: __C.UIApplication, didFinishLaunchingWithOptions: Swift.Optional<Swift.Dictionary<__C.UIApplicationLaunchOptionsKey, Any>>) -> Swift.Bool", "AppDelegate.application", true),
        ("(1) suspend resume partial function for Octo.Loader.load() async throws -> ()", "Loader.load", true),
        ("(2) await resume partial function for Octo.Loader.load() async throws -> ()", "Loader.load", true),
        ("generic specialization <Swift.Int> of Swift.Array.remove(at: Swift.Int) -> Swift.Int", "Swift.Array.remove", false),
        ("generic not re-abstracted specialization <Swift.Int> of Octo.Cache.get(key: Swift.Int) -> Swift.Int", "Cache.get", true),
        ("function signature specialization <Arg[2] = [Closure Propagated : closure #1 (Swift.Int) -> Swift.Int in Octo.Foo.bar() -> ()]> of Octo.Foo.baz() -> ()", "Foo.baz", true),
        ("generic specialization <(Swift.Int) -> Swift.Bool> of Swift.Array.filter((A) throws -> Swift.Bool) throws -> Swift.Array<A>", "Swift.Array.filter", false),
        ("static Octo.Theme.current.getter : Octo.Theme", "Theme.current", true),
        ("Octo.Settings.volume.setter : Swift.Double", "Settings.volume.setter", true),
        ("Octo.Settings.volume.modify : Swift.Double", "Settings.volume.modify", true),
        ("closure #1 in Octo.Player.start() -> ()", "Player.start (closure)", true),
        ("implicit closure #2 in Octo.Player.start() -> ()", "Player.start (closure)", true),
        ("partial apply forwarder for closure #1 () -> () in Octo.Player.start() -> ()", "Player.start (closure)", true),
        ("$defer #1 () in Octo.Store.save() -> ()", "Store.save (closure)", true),
        ("helper #1 (x: Swift.Int) in Octo.Store.save() -> ()", "Store.save.helper", true),
        ("protocol witness for Octo.Playable.play() -> () in conformance Octo.Song : Octo.Playable in Octo", "Song.play", true),
        ("protocol witness for Swift.Hashable.hashValue.getter : Swift.Int in conformance <A where A: Swift.Hashable> Octo.Box<A> : Swift.Hashable in Octo", "Box.hashValue", true),
        ("(Foo in _0A1B2C3D).bar() -> ()", "Foo.bar", false),
        ("(extension in OctoKit):Swift.String.trimmed() -> Swift.String", "Swift.String.trimmed", true),
        ("Octo.Cache<A>.get(key: A) -> Swift.Optional<A>", "Cache.get", true),
        ("Octo.Foo.bar() -> () with unmangled suffix \"_merged\"", "Foo.bar", true),
        ("Octo.Player.init(song: Octo.Song) -> Octo.Player", "Player.init", true),
        ("variable initialization expression of Octo.Settings.volume : Swift.Double", "Settings.volume", true),
        ("key path getter for Octo.Song.title : Octo.Song : Swift.String", "Song.title", true),
        ("default argument 0 of Octo.Player.play(song: Octo.Song, fade: Swift.Bool) -> ()", "Player.play", true),
        ("OctoKit.Library.songs() -> [OctoKit.Song]", "Library.songs", true),
        ("OctoSystem.Box.open() -> ()", "Box.open", true),
        ("OctoIntents.PlayIntent.perform() async throws -> ()", "PlayIntent.perform", true),
        ("ShareInbox.Inbox.read() -> ()", "Inbox.read", true),
        ("$s4Octo3FooC.run() -> ()", "Foo.run", true),
        ("(extension in Octo):Swift.Array.chunked(by: Swift.Int) -> [[A]]", "Swift.Array.chunked", true),
    ]

    /// Every form of rule 1 to 9 reduces as written.
    @Test func everyListedFormReducesAsWritten() {
        for (input, name, own) in table {
            let got = reduce(input)
            #expect(got?.name == name, "\(input)")
            #expect(got?.ownModule == own, "\(input)")
        }
    }

    @Test func witnessGettersAndGenericConformancesNameTheConformingType() {
        #expect(reduce("protocol witness for Swift.Hashable.hash(into: inout Swift.Hasher) -> () in conformance Octo.Song : Swift.Hashable in Octo")?.name == "Song.hash")
        #expect(reduce("protocol witness for Swift.Equatable.== infix(A, A) -> Swift.Bool in conformance Octo.Song : Swift.Equatable in Octo")?.name == "Song.==")
    }

    @Test func aBareMangledNameGetsTheBaseNameTheDemanglerGives() {
        #expect(reduce("(\u{0024}s4Octo3FooC in _0A1B).run() -> ()")?.name == "Foo.run")
        #expect(reduce("$s4Octo4SongC5titleSSvg")?.name == "Song.title")
    }

    @Test func thunksHaveNoName() {
        #expect(reduce("reabstraction thunk helper from @callee_guaranteed () -> () to @escaping @callee_guaranteed () -> ()") == nil)
        #expect(reduce("outlined copy of Octo.Song") == nil)
        #expect(reduce("__swift_memcpy16_8") == nil)
        #expect(reduce("") == nil)
    }

    @Test func thePlaceRuleNamesTheOctoFrameAboveAStandardLibrarySpecialization() {
        let frames = [NameFrame(name: "Swift.Array.remove", ownModule: false), NameFrame(name: "Player.play", ownModule: true)]
        #expect(SymbolReducer.place(of: frames)?.name == "Player.play")
        #expect(SymbolReducer.place(of: [NameFrame(name: "Swift.Array.remove", ownModule: false)])?.name == "Swift.Array.remove")
        #expect(SymbolReducer.place(of: [NameFrame(name: "", ownModule: false)]) == nil)
    }

    /// The runtime demangler's own output (Verified 2026-12-03 with `swift-demangle` in WSL) reduces like the strings above.
    @Test func realDemanglerOutputReduces() throws {
        guard let demangle = SwiftDemangle.runtime() else {
            Issue.record("the runtime demangler was not found")
            return
        }
        let cases: [(String, String)] = [("$sSa6remove2atxSi_tF", "Swift.Array.remove"), ("$sSS7trimmedSSyF", "Swift.String.trimmed"),
                                         ("$s4Octo4SongC5titleSSvg", "Song.title"), ("$sSTsE6filterySay7ElementQzGSbACKXEKF", "Swift.Sequence.filter")]
        for (mangledName, want) in cases {
            let text = try #require(demangle(mangledName))
            #expect(SymbolReducer.reduce(text, demangle: demangle)?.name == want, "\(mangledName) -> \(text)")
        }
    }
}

import Foundation
import Testing
@testable import OctoKit

/// The capped map, set and forget counts the app's small caches keep.
@Suite struct CappedMapTests {
    /// The newest keys set are kept, the one set longest ago going first; setting a held key again
    /// makes it the newest.
    @Test func theNewestSetAreKept() {
        var map = CappedMap<String, Int>(capacity: 3)
        for (index, key) in ["a", "b", "c", "d"].enumerated() { map[key] = index }
        #expect(map.keys == ["b", "c", "d"])
        #expect(map["a"] == nil)
        map["b"] = 10
        map["e"] = 4
        #expect(map.keys == ["d", "b", "e"])
        #expect(map["b"] == 10)
        #expect(map.count == 3)
        #expect(map.dictionary == ["d": 3, "b": 10, "e": 4])
    }

    /// A keep answers what went past the capacity, and a removal makes room.
    @Test func aKeepSaysWhatWentAndARemovalMakesRoom() {
        var map = CappedMap<String, Int>(capacity: 2)
        #expect(map.keep(1, forKey: "a").isEmpty)
        #expect(map.keep(2, forKey: "b").isEmpty)
        let gone = map.keep(3, forKey: "c")
        #expect(gone.map { $0.key } == ["a"])
        #expect(gone.map { $0.value } == [1])
        #expect(map.removeValue(forKey: "b") == 2)
        #expect(map.removeValue(forKey: "b") == nil)
        #expect(map.keep(4, forKey: "d").isEmpty)
        #expect(map.keys == ["c", "d"])
        map["c"] = nil
        #expect(map.keys == ["d"])
        #expect(!map.contains("c"))
        map.removeAll()
        #expect(map.isEmpty)
        #expect(map.keys.isEmpty)
    }

    /// Long churn against a plain list: the keys held and their order always agree, and the order
    /// kept inside never grows past a few times the capacity.
    @Test func churnAgreesWithAPlainList() {
        var map = CappedMap<Int, Int>(capacity: 10)
        var model: [(key: Int, value: Int)] = []
        var seed: UInt64 = 12_345
        func next(_ bound: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int(seed >> 33) % bound
        }
        for step in 0..<20_000 {
            let key = next(40)
            if next(4) == 0 {
                map[key] = nil
                model.removeAll { $0.key == key }
            } else {
                map[key] = step
                model.removeAll { $0.key == key }
                model.append((key, step))
                if model.count > 10 { model.removeFirst() }
            }
            let expected = model.map { $0.key }
            if map.keys != expected || map.orderCount > 100 {
                Issue.record("step \(step): \(map.keys) against \(expected), order \(map.orderCount)")
                return
            }
        }
        #expect(map.dictionary == Dictionary(uniqueKeysWithValues: model.map { ($0.key, $0.value) }))
    }

    /// A capped set keeps the newest inserted and reads as a sequence, oldest first.
    @Test func aCappedSetKeepsTheNewest() {
        var set = CappedSet<String>(capacity: 2)
        let first = set.insert("a")
        #expect(first)
        let again = set.insert("a")
        #expect(!again)
        set.insert("b")
        set.insert("c")
        #expect(!set.contains("a"))
        #expect(set.contains("b") && set.contains("c"))
        #expect(Array(set) == ["b", "c"])
        #expect(Set(["x"]).union(set) == ["x", "b", "c"])
        #expect(set.remove("b") == "b")
        #expect(set.remove("b") == nil)
        #expect(set.count == 1)
        set.removeAll()
        #expect(set.isEmpty)
    }

    /// An answer asked for before a forget of its key is not kept; with no forget, or a forget of
    /// another key, it is.
    @Test func anAnswerAForgetOvertookIsNotKept() {
        var forgets = ForgetCounts<String>()
        let asked = forgets.count("artist")
        forgets.forget("artist")
        #expect(!forgets.stillCurrent("artist", since: asked))
        let again = forgets.count("artist")
        #expect(forgets.stillCurrent("artist", since: again))
        forgets.forget("other")
        #expect(forgets.stillCurrent("artist", since: again))
    }

    /// A forget during an ask still counts once its key's mark is let go for newer ones.
    @Test func aForgetStillCountsOnceItsMarkIsLetGo() {
        var forgets = ForgetCounts<String>(capacity: 2)
        let first = forgets.count("a")
        forgets.forget("a")
        forgets.forget("b")
        forgets.forget("c")
        #expect(!forgets.stillCurrent("a", since: first))
        let second = forgets.count("a")
        forgets.forget("a")
        forgets.forget("d")
        forgets.forget("e")
        #expect(!forgets.stillCurrent("a", since: second))
    }
}

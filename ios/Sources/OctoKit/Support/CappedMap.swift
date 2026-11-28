import Foundation

/// A map that keeps at most `capacity` keys: setting a key makes it the newest (again, when it is
/// held), and past the capacity the key set longest ago goes. Reading a key moves nothing, so a
/// read never writes. For the small caches that would otherwise only grow with browsing.
public struct CappedMap<Key: Hashable, Value> {
    public let capacity: Int
    private var values: [Key: Value] = [:]
    /// Each held key's stamp, matching its newest entry in `order`.
    private var stamps: [Key: Int] = [:]
    /// The keys in the order they were set, oldest first from `head`. An entry whose stamp no
    /// longer matches its key's was left behind by a later set or a removal, and is skipped.
    private var order: [(key: Key, stamp: Int)] = []
    private var head = 0
    private var nextStamp = 0

    public init(capacity: Int) {
        self.capacity = max(1, capacity)
    }

    public var count: Int { values.count }

    public var isEmpty: Bool { values.isEmpty }

    /// The keys held, the one set longest ago first.
    public var keys: [Key] { order[head...].compactMap { stamps[$0.key] == $0.stamp ? $0.key : nil } }

    /// What is held, as a plain dictionary.
    public var dictionary: [Key: Value] { values }

    public func contains(_ key: Key) -> Bool { values[key] != nil }

    /// The value for `key`; setting one makes `key` the newest, and nil removes it.
    public subscript(key: Key) -> Value? {
        get { values[key] }
        set {
            if let newValue {
                self.keep(newValue, forKey: key)
            } else {
                self.removeValue(forKey: key)
            }
        }
    }

    /// Keeps `value` for `key` as the newest, and answers what went past the capacity, oldest
    /// first.
    @discardableResult
    public mutating func keep(_ value: Value, forKey key: Key) -> [(key: Key, value: Value)] {
        values[key] = value
        stamps[key] = nextStamp
        order.append((key, nextStamp))
        nextStamp += 1
        var gone: [(key: Key, value: Value)] = []
        while values.count > capacity && head < order.count {
            let oldest = order[head]
            head += 1
            guard stamps[oldest.key] == oldest.stamp, let held = values.removeValue(forKey: oldest.key) else { continue }
            stamps[oldest.key] = nil
            gone.append((oldest.key, held))
        }
        compact()
        return gone
    }

    @discardableResult
    public mutating func removeValue(forKey key: Key) -> Value? {
        guard let value = values.removeValue(forKey: key) else { return nil }
        stamps[key] = nil
        compact()
        return value
    }

    public mutating func removeAll() {
        values = [:]
        stamps = [:]
        order = []
        head = 0
    }

    /// Drops the entries left behind once they outnumber the keys held, or once the front taken
    /// passes half the list, so the order stays within a few times the keys held whatever churns.
    private mutating func compact() {
        let waiting = order.count - head
        guard waiting > 2 * values.count + 16 || (head > 64 && head > order.count / 2) else { return }
        order = order[head...].filter { stamps[$0.key] == $0.stamp }
        head = 0
    }

    /// How many entries the order holds, left-behind ones included.
    var orderCount: Int { order.count }
}

extension CappedMap: Sendable where Key: Sendable, Value: Sendable {}

/// A set that keeps at most `capacity` elements: an insert makes the element the newest, and past
/// the capacity the one inserted longest ago goes. It reads as a sequence, oldest first.
public struct CappedSet<Element: Hashable>: Sequence {
    private var map: CappedMap<Element, Bool>

    public init(capacity: Int) {
        map = CappedMap(capacity: capacity)
    }

    public var capacity: Int { map.capacity }

    public var count: Int { map.count }

    public var isEmpty: Bool { map.isEmpty }

    public func contains(_ element: Element) -> Bool { map.contains(element) }

    /// Puts `element` in as the newest; answers whether it was not held before.
    @discardableResult
    public mutating func insert(_ element: Element) -> Bool {
        let new = !map.contains(element)
        map.keep(true, forKey: element)
        return new
    }

    @discardableResult
    public mutating func remove(_ element: Element) -> Element? {
        map.removeValue(forKey: element) == nil ? nil : element
    }

    public mutating func removeAll() { map.removeAll() }

    public func makeIterator() -> IndexingIterator<[Element]> { map.keys.makeIterator() }
}

extension CappedSet: Sendable where Element: Sendable {}

/// How often each key's kept answer was forgotten, so a reader can drop an answer a forget
/// overtook: read `count` before asking, and keep the answer only when `stillCurrent` says no
/// forget came in between. At most `capacity` keys keep a mark of their own. Each forget takes a
/// mark higher than every one before it, and a key whose mark was let go reads the highest mark
/// ever let go, so a forget during an ask always changes that key's count, let go or not. An ask
/// for a key never forgotten, made while more than `capacity` other keys were forgotten, keeps
/// nothing, and is asked again next time.
public struct ForgetCounts<Key: Hashable> {
    private var marks: CappedMap<Key, Int>
    private var next = 1
    /// The highest mark let go so far: what every key without a mark of its own reads.
    private var highestLetGo = 0

    public init(capacity: Int = 1_024) {
        marks = CappedMap(capacity: capacity)
    }

    /// Where `key` stands now.
    public func count(_ key: Key) -> Int { marks[key] ?? highestLetGo }

    /// What was kept for `key` is forgotten: an answer asked for before now is not kept.
    public mutating func forget(_ key: Key) {
        let gone = marks.keep(next, forKey: key)
        next += 1
        for mark in gone { highestLetGo = max(highestLetGo, mark.value) }
    }

    /// Whether no forget of `key` came since `count` was read.
    public func stillCurrent(_ key: Key, since count: Int) -> Bool { self.count(key) == count }
}

extension ForgetCounts: Sendable where Key: Sendable {}

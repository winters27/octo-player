import Foundation

/// A single alphabetical jump bucket (or sub-bucket) in CarPlay's Albums or Artists list.
public struct CarPlayBucket<T> {
    public var id: String
    public var title: String
    public var items: [T]
    public var subBuckets: [CarPlayBucket<T>]

    public var count: Int { items.count }

    public init(id: String, title: String, items: [T], subBuckets: [CarPlayBucket<T>] = []) {
        self.id = id
        self.title = title
        self.items = items
        self.subBuckets = subBuckets
    }
}

extension CarPlayBucket: Sendable where T: Sendable {}
extension CarPlayBucket: Equatable where T: Equatable {}

/// Layout chosen by `CarPlayAlphabetBuckets.partition`: flat when everything fits on one page,
/// otherwise alphabetical jump buckets within CarPlay's `maximumItemCount` and stack-depth limits.
public enum CarPlayBucketLayout<T> {
    case flat([T])
    case buckets([CarPlayBucket<T>])
}

extension CarPlayBucketLayout: Sendable where T: Sendable {}
extension CarPlayBucketLayout: Equatable where T: Equatable {}

/// Adaptive A-Z and grouped alphabetical bucketing for large CarPlay libraries.
/// Respects CarPlay's strict 5-level template stack limit:
/// - Albums (`maxSubLevels = 1`): TabBar [1] -> Bucket [2] -> Sub-bucket [3] -> Album [4] -> NowPlaying [5]
/// - Artists (`maxSubLevels = 0`): TabBar [1] -> Bucket [2] -> Artist [3] -> Album [4] -> NowPlaying [5]
public enum CarPlayAlphabetBuckets {
    private struct Entry<T> {
        let item: T
        let normKey: String
        let letter: String
        let order: Int
    }

    private struct LetterGroup<T> {
        let letter: String
        let entries: [Entry<T>]
    }

    private struct RawBucket<T> {
        let letters: [String]
        let title: String
        let entries: [Entry<T>]
    }

    /// Normalizes a raw title or name via `sortKey(_:)` and extracts its uppercase bucket letter
    /// (`"A"`..`"Z"`, other Unicode scripts such as Cyrillic `"А"`..`"Я"`, or `"#"` for digits/symbols).
    public static func letter(for text: String, normalized: Bool = false) -> String {
        let key = normalized ? searchKey(text) : OctoKit.sortKey(text)
        return bucketLetter(forNormalizedKey: key)
    }

    /// Partitions `items` into either a flat list (when `items.count <= maxItems`) or deterministic
    /// alphabetical buckets fitting strictly within `maxItems` per page and `maxSubLevels` sub-levels.
    public static func partition<T>(
        _ items: [T],
        sortKey keyOf: (T) -> String,
        normalized: Bool = false,
        maxItems: Int,
        maxSubLevels: Int = 1
    ) -> CarPlayBucketLayout<T> {
        let limit = max(maxItems, 1)
        let depth = max(maxSubLevels, 0)
        guard items.count > limit else { return .flat(items) }

        let entries: [Entry<T>] = items.enumerated().map { index, item in
            let raw = keyOf(item)
            let norm = normalized ? searchKey(raw) : OctoKit.sortKey(raw)
            return Entry(
                item: item,
                normKey: norm,
                letter: bucketLetter(forNormalizedKey: norm),
                order: index
            )
        }

        let sorted = entries.sorted(by: entryComesBefore)
        let groups = groupByLetter(sorted)
        let topBuckets = buildLevel(
            groups: groups,
            limit: limit,
            maxSubLevels: depth,
            idPrefix: "b"
        )
        return .buckets(topBuckets)
    }

    // MARK: - Letter Ordering

    private static func bucketLetter(forNormalizedKey key: String) -> String {
        guard let ch = key.first, ch.isLetter else { return "#" }
        return String(ch).uppercased()
    }

    private static func letterScriptRank(_ letter: String) -> Int {
        if letter == "#" { return 2 }
        if let scalar = letter.unicodeScalars.first, scalar.value >= 0x41 && scalar.value <= 0x5A {
            return 0
        }
        return 1
    }

    private static func letterComesBefore(_ lhs: String, _ rhs: String) -> Bool {
        let rL = letterScriptRank(lhs)
        let rR = letterScriptRank(rhs)
        if rL != rR { return rL < rR }
        return lhs < rhs
    }

    private static func entryComesBefore<T>(_ lhs: Entry<T>, _ rhs: Entry<T>) -> Bool {
        if lhs.letter != rhs.letter { return letterComesBefore(lhs.letter, rhs.letter) }
        if lhs.normKey != rhs.normKey { return lhs.normKey < rhs.normKey }
        return lhs.order < rhs.order
    }

    private static func groupByLetter<T>(_ sortedEntries: [Entry<T>]) -> [LetterGroup<T>] {
        var groups: [LetterGroup<T>] = []
        var currentLetter: String?
        var currentEntries: [Entry<T>] = []
        for entry in sortedEntries {
            if entry.letter == currentLetter {
                currentEntries.append(entry)
            } else {
                if let letter = currentLetter {
                    groups.append(LetterGroup(letter: letter, entries: currentEntries))
                }
                currentLetter = entry.letter
                currentEntries = [entry]
            }
        }
        if let letter = currentLetter {
            groups.append(LetterGroup(letter: letter, entries: currentEntries))
        }
        return groups
    }

    // MARK: - Level Construction

    private static func buildLevel<T>(
        groups: [LetterGroup<T>],
        limit: Int,
        maxSubLevels: Int,
        idPrefix: String
    ) -> [CarPlayBucket<T>] {
        let rawBuckets: [RawBucket<T>]
        if groups.count <= limit {
            let singleLetter = groups.map { RawBucket(letters: [$0.letter], title: $0.letter, entries: $0.entries) }
            if maxSubLevels == 0 {
                rawBuckets = splitHotBucketsUsingSpareSlots(singleLetter, limit: limit)
            } else {
                rawBuckets = singleLetter
            }
        } else {
            let merged = mergeLetterGroups(groups, limit: limit)
            if maxSubLevels == 0 {
                rawBuckets = splitHotBucketsUsingSpareSlots(merged, limit: limit)
            } else {
                rawBuckets = merged
            }
        }

        var out: [CarPlayBucket<T>] = []
        out.reserveCapacity(rawBuckets.count)
        for (index, raw) in rawBuckets.enumerated() {
            let bucketId = "\(idPrefix):\(index):\(raw.title)"
            let subs: [CarPlayBucket<T>]
            if maxSubLevels > 0 && raw.entries.count > limit {
                subs = buildSubBuckets(
                    for: raw,
                    limit: limit,
                    remainingSubLevels: maxSubLevels - 1,
                    parentId: bucketId
                )
            } else {
                subs = []
            }
            out.append(CarPlayBucket(
                id: bucketId,
                title: raw.title,
                items: raw.entries.map(\.item),
                subBuckets: subs
            ))
        }
        return out
    }

    private static func buildSubBuckets<T>(
        for raw: RawBucket<T>,
        limit: Int,
        remainingSubLevels: Int,
        parentId: String
    ) -> [CarPlayBucket<T>] {
        let subGroups = groupByLetter(raw.entries)
        if subGroups.count > 1 {
            return buildLevel(
                groups: subGroups,
                limit: limit,
                maxSubLevels: remainingSubLevels,
                idPrefix: parentId
            )
        }
        let neededParts = min(limit, max(2, (raw.entries.count + limit - 1) / limit))
        let slices = splitEntriesByPrefix(
            raw.entries,
            baseLetter: raw.letters.first ?? raw.title,
            parts: neededParts
        )
        return slices.enumerated().map { idx, slice in
            let subId = "\(parentId):\(idx):\(slice.title)"
            let nested: [CarPlayBucket<T>]
            if remainingSubLevels > 0 && slice.entries.count > limit {
                let nestedParts = min(limit, max(2, (slice.entries.count + limit - 1) / limit))
                let nestedSlices = splitEntriesByPrefix(
                    slice.entries,
                    baseLetter: raw.letters.first ?? raw.title,
                    parts: nestedParts
                )
                nested = nestedSlices.enumerated().map { nIdx, nSlice in
                    CarPlayBucket(
                        id: "\(subId):\(nIdx):\(nSlice.title)",
                        title: nSlice.title,
                        items: nSlice.entries.map(\.item),
                        subBuckets: []
                    )
                }
            } else {
                nested = []
            }
            return CarPlayBucket(
                id: subId,
                title: slice.title,
                items: slice.entries.map(\.item),
                subBuckets: nested
            )
        }
    }

    // MARK: - Contiguous Range Merging (Painter's Partition)

    private static func mergeLetterGroups<T>(_ groups: [LetterGroup<T>], limit: Int) -> [RawBucket<T>] {
        guard limit > 1 else {
            let allEntries = groups.flatMap(\.entries)
            let letters = groups.map(\.letter)
            return [RawBucket(letters: letters, title: rangeTitle(letters), entries: allEntries)]
        }

        // Keep "#" distinct when budget allows.
        let hashIndex = groups.firstIndex(where: { $0.letter == "#" })
        let letterOnly: [LetterGroup<T>]
        let hashGroup: LetterGroup<T>?
        if let hashIndex, groups.count > 1 {
            var copy = groups
            hashGroup = copy.remove(at: hashIndex)
            letterOnly = copy
        } else {
            hashGroup = nil
            letterOnly = groups
        }

        let targetCount = hashGroup != nil ? (limit - 1) : limit
        let mergedLetters = partitionContiguous(letterOnly, maxBuckets: max(targetCount, 1))
        var result = mergedLetters.map { span -> RawBucket<T> in
            let letters = span.map(\.letter)
            return RawBucket(
                letters: letters,
                title: rangeTitle(letters),
                entries: span.flatMap(\.entries)
            )
        }
        if let hashGroup {
            result.append(RawBucket(letters: ["#"], title: "#", entries: hashGroup.entries))
        }
        return result
    }

    /// Optimal Painter's Partition: minimizes the maximum bucket weight across `<= maxBuckets`
    /// contiguous spans of letter groups.
    private static func partitionContiguous<T>(_ groups: [LetterGroup<T>], maxBuckets: Int) -> [[LetterGroup<T>]] {
        guard groups.count > maxBuckets else { return groups.map { [$0] } }
        let weights = groups.map { $0.entries.count }
        var low = weights.max() ?? 1
        var high = weights.reduce(0, +)

        while low < high {
            let mid = low + (high - low) / 2
            if requiredBuckets(weights: weights, cap: mid) <= maxBuckets {
                high = mid
            } else {
                low = mid + 1
            }
        }

        let cap = low
        var buckets: [[LetterGroup<T>]] = []
        var current: [LetterGroup<T>] = []
        var currentWeight = 0

        for (index, group) in groups.enumerated() {
            let remainingGroups = groups.count - index
            let slotsAfterCurrent = maxBuckets - buckets.count - 1
            if !current.isEmpty && slotsAfterCurrent > 0
                && (currentWeight + group.entries.count > cap || remainingGroups == slotsAfterCurrent) {
                buckets.append(current)
                current = [group]
                currentWeight = group.entries.count
            } else {
                current.append(group)
                currentWeight += group.entries.count
            }
        }
        if !current.isEmpty {
            buckets.append(current)
        }
        return buckets
    }

    private static func requiredBuckets(weights: [Int], cap: Int) -> Int {
        var count = 1
        var current = 0
        for w in weights {
            if current > 0 && current + w > cap {
                count += 1
                current = w
            } else {
                current += w
            }
        }
        return count
    }

    private static func rangeTitle(_ letters: [String]) -> String {
        guard let first = letters.first else { return "#" }
        guard let last = letters.last, first != last else { return first }
        return "\(first)-\(last)"
    }

    // MARK: - Hot-Letter Prefix Splitting (Depth-Safe)

    /// Allocates spare Level-1 slots to split hot buckets (those with `count > limit`) into
    /// balanced prefix sub-ranges (`"Sa-Sk"`, `"Sl-Sz"`) without adding template stack depth.
    private static func splitHotBucketsUsingSpareSlots<T>(
        _ buckets: [RawBucket<T>],
        limit: Int
    ) -> [RawBucket<T>] {
        let spare = limit - buckets.count
        guard spare > 0 else { return buckets }

        // Compute how many parts each bucket wants (1 if already <= limit).
        var parts = Array(repeating: 1, count: buckets.count)
        var slotsLeft = spare

        while slotsLeft > 0 {
            var bestIndex: Int?
            var bestPerPart = Double(limit)
            for (index, bucket) in buckets.enumerated() {
                // Only split buckets with at least 2 items that currently exceed limit per slice.
                guard bucket.entries.count > parts[index] else { continue }
                let perPart = Double(bucket.entries.count) / Double(parts[index])
                if perPart > bestPerPart {
                    bestPerPart = perPart
                    bestIndex = index
                }
            }
            guard let winner = bestIndex else { break }
            parts[winner] += 1
            slotsLeft -= 1
        }

        var expanded: [RawBucket<T>] = []
        expanded.reserveCapacity(min(limit, buckets.count + spare))
        for (index, bucket) in buckets.enumerated() {
            let count = parts[index]
            if count <= 1 {
                expanded.append(bucket)
            } else {
                let baseLetter = bucket.letters.first ?? bucket.title
                expanded.append(contentsOf: splitEntriesByPrefix(bucket.entries, baseLetter: baseLetter, parts: count))
            }
        }
        return expanded
    }

    private static func splitEntriesByPrefix<T>(
        _ entries: [Entry<T>],
        baseLetter: String,
        parts: Int
    ) -> [RawBucket<T>] {
        let k = min(max(parts, 1), entries.count)
        guard k > 1 else {
            return [RawBucket(letters: [baseLetter], title: baseLetter, entries: entries)]
        }

        let baseSize = entries.count / k
        let remainder = entries.count % k
        var slices: [[Entry<T>]] = []
        slices.reserveCapacity(k)
        var offset = 0
        for idx in 0..<k {
            let size = baseSize + (idx < remainder ? 1 : 0)
            slices.append(Array(entries[offset..<(offset + size)]))
            offset += size
        }

        // Compute clean prefix labels for each slice; fall back to numbered ranges if keys collide.
        let labels = prefixLabels(for: slices, baseLetter: baseLetter)
        return zip(slices, labels).map { slice, title in
            let distinctLetters = slice.reduce(into: [String]()) { acc, entry in
                if acc.last != entry.letter { acc.append(entry.letter) }
            }
            return RawBucket(letters: distinctLetters, title: title, entries: slice)
        }
    }

    private static func prefixLabels<T>(for slices: [[Entry<T>]], baseLetter: String) -> [String] {
        // Choose shortest prefix length in 2...4 that distinguishes adjacent slice boundaries.
        var chosenLength = 2
        var distinctAcrossBoundaries = false
        for len in 2...4 {
            var allGood = true
            for i in 0..<(slices.count - 1) {
                let leftEnd = prefixToken(slices[i].last?.normKey ?? "", length: len)
                let rightStart = prefixToken(slices[i + 1].first?.normKey ?? "", length: len)
                if leftEnd.isEmpty || rightStart.isEmpty || leftEnd == rightStart {
                    allGood = false
                    break
                }
            }
            if allGood {
                chosenLength = len
                distinctAcrossBoundaries = true
                break
            }
        }

        if distinctAcrossBoundaries {
            var titles: [String] = []
            titles.reserveCapacity(slices.count)
            for slice in slices {
                let startTok = prefixToken(slice.first?.normKey ?? "", length: chosenLength)
                let endTok = prefixToken(slice.last?.normKey ?? "", length: chosenLength)
                if startTok.isEmpty || endTok.isEmpty {
                    titles.append(baseLetter)
                } else if startTok == endTok {
                    titles.append(startTok)
                } else {
                    titles.append("\(startTok)-\(endTok)")
                }
            }
            if Set(titles).count == titles.count {
                return titles
            }
        }

        // Fallback for identical or punctuation-heavy keys: deterministic 1-based index slices.
        var numbered: [String] = []
        numbered.reserveCapacity(slices.count)
        var startNum = 1
        for slice in slices {
            let endNum = startNum + slice.count - 1
            numbered.append("\(baseLetter) (\(startNum)-\(endNum))")
            startNum = endNum + 1
        }
        return numbered
    }

    private static func prefixToken(_ normKey: String, length: Int) -> String {
        let letters = normKey.filter { $0.isLetter || $0.isNumber }
        guard !letters.isEmpty else { return "" }
        let taken = String(letters.prefix(length))
        guard let first = taken.first else { return "" }
        return String(first).uppercased() + String(taken.dropFirst()).lowercased()
    }
}

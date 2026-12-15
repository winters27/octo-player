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

    // MARK: - Contiguous Range Merging (Script-Safe Painter's Partition)

    private static func mergeLetterGroups<T>(_ groups: [LetterGroup<T>], limit: Int) -> [RawBucket<T>] {
        guard limit > 1 else {
            let allEntries = groups.flatMap(\.entries)
            let letters = groups.map(\.letter)
            return [RawBucket(letters: letters, title: rangeTitle(letters), entries: allEntries)]
        }

        // Partition each Unicode script cohort independently so no bucket ever merges across
        // scripts (e.g. Latin "Z" with Cyrillic "А"/"Б") or merges "#" into letters when budget allows.
        let latin = groups.filter { letterScriptRank($0.letter) == 0 }
        let other = groups.filter { letterScriptRank($0.letter) == 1 }
        let hash = groups.filter { letterScriptRank($0.letter) == 2 }

        let nonEmptyCohorts = [latin, other, hash].filter { !$0.isEmpty }
        guard limit >= nonEmptyCohorts.count else {
            return partitionContiguous(groups, maxBuckets: limit).map { span in
                let letters = span.map(\.letter)
                return RawBucket(letters: letters, title: rangeTitle(letters), entries: span.flatMap(\.entries))
            }
        }

        let hashSlots = hash.isEmpty ? 0 : 1
        let letterBudget = limit - hashSlots

        let letterCohorts = [latin, other].filter { !$0.isEmpty }
        var budgets: [Int] = []
        if letterCohorts.count == 1 {
            budgets = [min(letterBudget, letterCohorts[0].count)]
        } else if letterCohorts.count == 2 {
            let w0 = max(letterCohorts[0].reduce(0) { $0 + $1.entries.count }, 1)
            let w1 = max(letterCohorts[1].reduce(0) { $0 + $1.entries.count }, 1)
            var b0 = Int((Double(letterBudget) * Double(w0) / Double(w0 + w1)).rounded())
            b0 = max(1, min(b0, letterCohorts[0].count))
            var b1 = letterBudget - b0
            if b1 < 1 {
                b1 = 1
                b0 = max(1, letterBudget - 1)
            }
            if b1 > letterCohorts[1].count {
                b1 = letterCohorts[1].count
                b0 = min(letterCohorts[0].count, letterBudget - b1)
            }
            budgets = [b0, b1]
        }

        var result: [RawBucket<T>] = []
        for (cohort, cap) in zip(letterCohorts, budgets) {
            let spans = partitionContiguous(cohort, maxBuckets: max(cap, 1))
            for span in spans {
                let letters = span.map(\.letter)
                result.append(RawBucket(
                    letters: letters,
                    title: rangeTitle(letters),
                    entries: span.flatMap(\.entries)
                ))
            }
        }
        if let hashGroup = hash.first {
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

        // Compute balanced target cut points, then nudge each interior cut within +/-25% to the
        // nearest clean 2..4-char prefix boundary so runs like "Live at ..." stay intact.
        let baseSize = entries.count / k
        let remainder = entries.count % k
        var cuts: [Int] = [0]
        var cursor = 0
        for idx in 0..<(k - 1) {
            let size = baseSize + (idx < remainder ? 1 : 0)
            let target = cursor + size
            let remainingSlices = k - 1 - idx
            let minCut = cuts.last! + 1
            let maxCut = entries.count - remainingSlices
            let slack = max(1, size / 4)
            let low = max(minCut, target - slack)
            let high = min(maxCut, target + slack)
            let chosen = bestPrefixBoundary(in: entries, target: target, low: low, high: high)
            cuts.append(chosen)
            cursor = target
        }
        cuts.append(entries.count)

        var slices: [[Entry<T>]] = []
        slices.reserveCapacity(k)
        for i in 0..<k {
            slices.append(Array(entries[cuts[i]..<cuts[i + 1]]))
        }

        let labels = prefixLabels(for: slices, baseLetter: baseLetter)
        return zip(slices, labels).map { slice, title in
            let distinctLetters = slice.reduce(into: [String]()) { acc, entry in
                if acc.last != entry.letter { acc.append(entry.letter) }
            }
            return RawBucket(letters: distinctLetters, title: title, entries: slice)
        }
    }

    /// Finds the cut index closest to `target` within `low...high` where adjacent entries differ
    /// in their 2..4 character normalized prefix (preferring shorter prefix separation).
    private static func bestPrefixBoundary<T>(in entries: [Entry<T>], target: Int, low: Int, high: Int) -> Int {
        guard low <= high else { return target }
        for len in 2...4 {
            var bestCut: Int?
            var bestDist = Int.max
            for cut in low...high {
                let left = prefixToken(entries[cut - 1].normKey, length: len)
                let right = prefixToken(entries[cut].normKey, length: len)
                if !left.isEmpty && !right.isEmpty && left != right {
                    let dist = abs(cut - target)
                    if dist < bestDist {
                        bestDist = dist
                        bestCut = cut
                    }
                }
            }
            if let bestCut { return bestCut }
        }
        return min(max(target, low), high)
    }

    private static func prefixLabels<T>(for slices: [[Entry<T>]], baseLetter: String) -> [String] {
        // Compute per-slice alphabetical range labels so one identical-prefix run never forces
        // unrelated slices in the same letter to collapse into numbered buckets.
        var rawTitles: [String] = []
        rawTitles.reserveCapacity(slices.count)

        for i in 0..<slices.count {
            let slice = slices[i]
            let firstKey = slice.first?.normKey ?? ""
            let lastKey = slice.last?.normKey ?? ""
            let prevLast = i > 0 ? (slices[i - 1].last?.normKey ?? "") : nil
            let nextFirst = i + 1 < slices.count ? (slices[i + 1].first?.normKey ?? "") : nil

            let startLen = distinguishingLength(for: firstKey, neighbor: prevLast)
            let endLen = distinguishingLength(for: lastKey, neighbor: nextFirst)
            let startTok = prefixToken(firstKey, length: startLen)
            let endTok = prefixToken(lastKey, length: endLen)

            if startTok.isEmpty || endTok.isEmpty {
                rawTitles.append(baseLetter)
            } else if startTok == endTok {
                rawTitles.append(startTok)
            } else {
                rawTitles.append("\(startTok)-\(endTok)")
            }
        }

        // Disambiguate ONLY slices whose alphabetical labels still collide (e.g. 200 items sharing
        // the exact same 4-character prefix), keeping every unique alphabetical label intact.
        var counts: [String: Int] = [:]
        for title in rawTitles { counts[title, default: 0] += 1 }
        if counts.values.allSatisfy({ $0 == 1 }) {
            return rawTitles
        }

        var out: [String] = []
        out.reserveCapacity(slices.count)
        var startNum = 1
        for (idx, slice) in slices.enumerated() {
            let endNum = startNum + slice.count - 1
            let title = rawTitles[idx]
            if (counts[title] ?? 0) > 1 {
                out.append("\(title) (\(startNum)-\(endNum))")
            } else {
                out.append(title)
            }
            startNum = endNum + 1
        }
        return out
    }

    private static func distinguishingLength(for key: String, neighbor: String?) -> Int {
        guard let neighbor else { return 2 }
        for len in 2...4 {
            let a = prefixToken(key, length: len)
            let b = prefixToken(neighbor, length: len)
            if !a.isEmpty && !b.isEmpty && a != b {
                return len
            }
        }
        return 4
    }

    private static func prefixToken(_ normKey: String, length: Int) -> String {
        let letters = normKey.filter { $0.isLetter || $0.isNumber }
        guard !letters.isEmpty else { return "" }
        let taken = String(letters.prefix(length))
        guard let first = taken.first else { return "" }
        return String(first).uppercased() + String(taken.dropFirst()).lowercased()
    }
}

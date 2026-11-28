import Foundation
import OctoKit

/// The records of what the catalog and a server agreed on that older builds kept in UserDefaults:
/// read once for the catalog to take in, then removed, all but the synced ratings, which are still
/// written there for an older build installed later. Used only once the phone has been unlocked
/// since its restart, so UserDefaults reads what it holds.
@MainActor
enum LegacyMarksReader {
    /// The moved records still in UserDefaults. The synced ratings are left out when they equal
    /// their companion: this build wrote them, so the catalog's own are as new.
    static func read() -> LegacyMarks {
        let all = UserDefaults.standard.dictionaryRepresentation()
        var sets: [MarkKey: Set<String>] = [:]
        for (key, value) in all {
            guard let mark = legacyMarkKey(key), let values = texts(value) else { continue }
            if mark.kind == .syncedRatings {
                let companion = all[companionKey(mark.owner)].flatMap { texts($0) }
                guard let handed = ratingsHandedIn(values, companion: companion) else { continue }
                sets[mark] = handed
            } else {
                sets[mark] = values
            }
        }
        return LegacyMarks(sets: sets)
    }

    /// After an open that answered: the moved records go, but the synced ratings, whose companion
    /// is set equal to what was just handed in, so the next read leaves them out. After a
    /// start-over the synced ratings and their companion go too: the new library agrees on none.
    static func settle(after opened: OpenedCatalog, read: LegacyMarks) {
        let defaults = UserDefaults.standard
        for key in legacyKeysToRemove(Array(defaults.dictionaryRepresentation().keys), startedOver: opened.told) {
            defaults.removeObject(forKey: key)
        }
        guard !opened.told else { return }
        for (mark, values) in read.sets where mark.kind == .syncedRatings {
            defaults.set(values.sorted(), forKey: companionKey(mark.owner))
        }
    }

    /// Writes the catalog's synced ratings of `account` where an older build reads them, and the
    /// same beside them as the companion.
    static func mirrorRatings(account: String, _ encoded: Set<String>) {
        let defaults = UserDefaults.standard
        defaults.set(encoded.sorted(), forKey: storeKey("listening", "synced_ratings", account: account))
        defaults.set(encoded.sorted(), forKey: companionKey(account))
    }

    private static func companionKey(_ account: String) -> String {
        storeKey("listening", ratingsMirrorCompanion, account: account)
    }

    /// A stored value as texts: a list as it is, one text or number as a list of one.
    private static func texts(_ value: Any) -> Set<String>? {
        if let list = value as? [String] { return Set(list) }
        if let text = value as? String { return [text] }
        if let number = value as? NSNumber { return [String(number.int64Value)] }
        return nil
    }
}

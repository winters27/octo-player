import Foundation
import Testing
@testable import OctoKit

@Suite struct BugDetailsWordsTests {
    private func words() throws -> [String: Any] {
        let parsed = try JSONSerialization.jsonObject(with: Data(try BugDetailsFiles.text("words.json").utf8))
        return try #require(parsed as? [String: Any])
    }

    private let constants: [String: String] = [
        "group": BugDetailsWords.group,
        "rowTitle": BugDetailsWords.rowTitle,
        "rowHelper": BugDetailsWords.rowHelper,
        "searchId": BugDetailsWords.searchId,
        "searchHelper": BugDetailsWords.searchHelper,
        "heading": BugDetailsWords.heading,
        "paragraphOne": BugDetailsWords.paragraphOne,
        "paragraphTwo": BugDetailsWords.paragraphTwo,
        "notReady": BugDetailsWords.notReady,
        "cannotWrite": BugDetailsWords.cannotWrite,
        "showEverything": BugDetailsWords.showEverything,
        "share": BugDetailsWords.share,
        "cancel": BugDetailsWords.cancel,
        "shareTitle": BugDetailsWords.shareTitle,
        "fileName": BugDetailsWords.fileName,
    ]

    /// Red when the words file's bytes, after the BOM strip and CRLF to LF, change without its hash,
    /// so a word changes only on purpose.
    @Test func theWordsFileIsThePinnedOne() throws {
        let hash = Hashes.sha256Hex(Array(try BugDetailsFiles.text("words.json").utf8))
        let pinned = try BugDetailsFiles.text("words.json.sha256").split(whereSeparator: { $0.isWhitespace }).first.map { String($0).lowercased() }
        #expect(pinned == hash)
    }

    /// Red when a constant differs from its key, or a key has no constant.
    @Test func everyConstantSaysItsKey() throws {
        let words = try words()
        #expect(Set(words.keys) == Set(constants.keys).union(["keywords", "device"]))
        for (key, constant) in constants { #expect(words[key] as? String == constant, "\(key)") }
        #expect(words["keywords"] as? [String] == BugDetailsWords.keywords)
        let device = try #require(words["device"] as? [String: Any])
        #expect(device["android"] as? String == BugDetailsWords.deviceAndroid)
        #expect(device["iphone"] as? String == BugDetailsWords.deviceIphone)
    }

    /// Red when the first paragraph names the device other than once, or a stamp misses the file name.
    @Test func theFirstParagraphNamesTheDeviceOnce() {
        #expect(BugDetailsWords.paragraphOne.components(separatedBy: "<device>").count - 1 == 1)
        #expect(BugDetailsWords.paragraphOne(device: BugDetailsWords.deviceIphone)
            == "These details help find what went wrong. They hold Octo's version, this iPhone's model and system version, "
            + "memory use, how Octo started and stopped lately, and the settings below.")
        #expect(BugDetailsWords.fileName(stamp: "2026-11-27-1004") == "octo-details-2026-11-27-1004.txt")
    }

    /// Red when a word has a dash or a British spelling.
    @Test func theWordsHaveNoDashesAndAreInUsSpelling() throws {
        var all: [String] = []
        for value in try words().values {
            if let text = value as? String { all.append(text) }
            if let list = value as? [String] { all += list }
            if let object = value as? [String: Any] { all += object.values.compactMap { $0 as? String } }
        }
        #expect(all.count >= 27)
        let emDash = Character(Unicode.Scalar(0x2014)!)
        let enDash = Character(Unicode.Scalar(0x2013)!)
        let british = ["colour", "favour", "behaviour", "catalogue", "organis", "recognis", "licence"]
        for word in all {
            #expect(!word.contains(emDash) && !word.contains(enDash) && !word.contains(" - "), "\(word)")
            #expect(!british.contains { word.lowercased().contains($0) }, "\(word)")
        }
    }

    /// Red when the search entry's words differ from the file's.
    @Test func theSearchEntrySaysTheWordsOfTheFile() throws {
        let words = try words()
        let entry = SettingsIndex.bugDetails
        #expect(entry.id == words["searchId"] as? String)
        #expect(entry.page == .about)
        #expect(entry.section == words["group"] as? String)
        #expect(entry.title == words["rowTitle"] as? String)
        #expect(entry.summary == words["searchHelper"] as? String)
        #expect(entry.keywords == words["keywords"] as? [String])
    }
}

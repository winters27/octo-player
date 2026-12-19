import Foundation
import Testing

/// Every list draws its songs through `SongRowLayout` (by `TrackRow`, `SongRow` or `QueueSongRow`),
/// so the star, number, title, length and status place sit in the same places everywhere. A list
/// that makes its own song row, lays out a song's title or length itself, or puts the add button in
/// a row by hand fails here. The player's title line has its own add button.
struct SongRowDriftTests {
    static var ownRow: Regex<(Substring, name: Substring)> { #/(?:struct|class)\s+(?<name>\w*(?:Song|Track)Row)\b/# }
    static let rowNames: Set = ["Components.swift:TrackRow", "Components.swift:SongRow", "QueueSheet.swift:QueueSongRow"]
    static let rowParts = ["lengthSlotSample", "songRowTextLines(", "AddToLibraryButton(song: song, size: SongRowMetrics", "OwnershipMark("]

    static func appFiles() throws -> [URL] {
        let octo = try IntentConformanceTests.sourcesFolder().appendingPathComponent("Octo")
        return FileManager.default.enumerator(at: octo, includingPropertiesForKeys: nil)?
            .compactMap { $0 as? URL }
            .filter { $0.pathExtension == "swift" } ?? []
    }

    @Test func onlyTheSharedRowsAreSongRows() throws {
        let files = try Self.appFiles()
        #expect(files.contains { $0.lastPathComponent == "Components.swift" })
        var rows: [String] = []
        for file in files {
            let text = try String(contentsOf: file, encoding: .utf8)
            rows += text.matches(of: Self.ownRow).map { "\(file.lastPathComponent):\($0.output.name)" }
        }
        #expect(rows.filter { !Self.rowNames.contains($0) }.isEmpty, "draw songs with SongRowLayout: \(rows)")
    }

    @Test func onlyTheSharedLayoutPlacesASongsWordsLengthOrStatus() throws {
        var drifted: [String] = []
        for file in try Self.appFiles() where file.lastPathComponent != "Components.swift" {
            let text = try String(contentsOf: file, encoding: .utf8)
            drifted += Self.rowParts.filter(text.contains).map { "\(file.lastPathComponent) uses \($0)" }
        }
        #expect(drifted.isEmpty, "\(drifted)")
    }
}

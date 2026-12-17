import Foundation
@testable import OctoKit

/// A file of the repo, found by walking up from this file to the folder holding `fixtures/`.
func repoFile(_ relative: String, from file: String = #filePath) throws -> URL {
    var dir = URL(fileURLWithPath: file).deletingLastPathComponent()
    for _ in 0..<12 {
        if FileManager.default.fileExists(atPath: dir.appendingPathComponent("fixtures").path) {
            return dir.appendingPathComponent(relative)
        }
        dir = dir.deletingLastPathComponent()
    }
    throw CocoaError(.fileNoSuchFile, userInfo: [NSFilePathErrorKey: relative])
}

/// One language's catalog, without switching the app's language.
func catalog(_ locale: OctoLocale) -> OctoCatalog { OctoStrings.shared.forLocale(locale) }

import Foundation
import Testing
@testable import OctoKit

/// The service marks the apps draw, held equal to the shared fixture the server's brand files
/// make (PLAN §4.2, §4.9, §4.14d).
@Suite struct BrandMarksTests {
    private static let services = ["spotify", "apple-music", "youtube-music", "amazon-music", "tidal", "deezer", "qobuz",
                                   "soundcloud", "pandora", "youtube", "yandex-music"]

    private func fixture() throws -> (viewBox: Double, marks: [String: [[String: String]]]) {
        let data = try Data(contentsOf: repoFile("fixtures/brand-marks.json"))
        let object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let viewBox = try #require((object["viewBox"] as? NSNumber)?.doubleValue)
        let marks = try #require(object["marks"] as? [String: [[String: String]]])
        return (viewBox, marks)
    }

    @Test func theMarksAreTheSharedFixture() throws {
        let shared = try fixture()
        #expect(BrandMarks.viewBox == shared.viewBox)
        #expect(Set(BrandMarks.marks.keys) == Set(shared.marks.keys))
        for (id, layers) in shared.marks {
            let ours = BrandMarks.layers(id).map { ["fill": $0.fill.role, "d": $0.path] }
            #expect(ours == layers, "\(id)")
        }
    }

    @Test func everyImportServiceHasAMark() {
        for id in Self.services {
            #expect(!BrandMarks.layers(id).isEmpty, "\(id)")
        }
        #expect(BrandMarks.marks.count == Self.services.count)
        #expect(BrandMarks.layers("napster").isEmpty)
    }

    @Test func everyLayerIsAnAbsoluteOutlineInsideTheBox() throws {
        for (id, layers) in BrandMarks.marks {
            for layer in layers {
                let commands = try #require(parseMarkPath(layer.path), "\(id)")
                guard case .move? = commands.first else {
                    Issue.record("\(id) does not start with a move")
                    continue
                }
                for command in commands {
                    let points: [Double] = switch command {
                    case .move(let x, let y), .line(let x, let y): [x, y]
                    case .curve(let x1, let y1, let x2, let y2, let x, let y): [x1, y1, x2, y2, x, y]
                    case .close: []
                    }
                    #expect(points.allSatisfy { $0 >= -0.5 && $0 <= BrandMarks.viewBox + 0.5 }, "\(id)")
                }
            }
        }
    }

    @Test func fillsAreABrandColourWhiteOrInk() {
        let spotify = MarkFill.brand(red: 30.0 / 255, green: 215.0 / 255, blue: 96.0 / 255)
        #expect(MarkFill(role: "#1ED760") == spotify)
        #expect(MarkFill(role: "#1ED760")?.role == "#1ED760")
        #expect(MarkFill(role: "white") == .white)
        #expect(MarkFill(role: "ink") == .ink)
        #expect(MarkFill(role: "currentColor") == nil)
        #expect(MarkFill(role: "#12345") == nil)
        #expect(MarkFill(role: "#GGGGGG") == nil)
        #expect(BrandMarks.layers("tidal").map(\.fill) == [.ink])
        #expect(BrandMarks.layers("qobuz").map(\.fill) == [.ink])
        #expect(BrandMarks.layers("youtube").map(\.fill.role) == ["#FF0000", "white"])
        #expect(BrandMarks.layers("yandex-music").map(\.fill.role) == ["#FFBC0D"])
    }

    @Test func onlyAbsoluteMoveLineCurveAndCloseParse() {
        #expect(parseMarkPath("M 1 2 L 3 4 C 5 6 7 8 9 10 Z") == [.move(x: 1, y: 2), .line(x: 3, y: 4),
                                                                  .curve(x1: 5, y1: 6, x2: 7, y2: 8, x: 9, y: 10), .close])
        #expect(parseMarkPath("") == nil)
        #expect(parseMarkPath("m 1 2") == nil)
        #expect(parseMarkPath("M 1") == nil)
        #expect(parseMarkPath("M 1 2 A 1 1 0 0 1 2 2") == nil)
        #expect(parseMarkPath("M 1 x") == nil)
    }
}

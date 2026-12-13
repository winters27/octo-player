import Foundation
import Testing
@testable import OctoKit

/// The Streaming format: who gets which, what it asks the server for, and how the answer is read.
@Suite struct StreamFormatTests {
    let flac = StreamRef(sourceId: nil, serverId: "s1", mimeType: "audio/flac", bitrate: 900_000)

    @Test func aReducedStreamStaysMp3UntilAFormatIsPickedAndANewOneIsOpus() {
        #expect(StreamPrefs().sentAs == .opus)
        #expect(StreamPrefs(mobile: .mp3(kbps: 128)).sentAs == .mp3)
        #expect(StreamPrefs(wifi: .mp3(kbps: 192)).sentAs == .mp3)
        #expect(StreamPrefs(mobile: .mp3(kbps: 128), format: .aac).sentAs == .aac)
    }

    @Test func theFirstSmallerStreamKeepsTheFormatItWasShownWith() {
        #expect(StreamPrefs().formatKept(choosing: .mp3(kbps: 128)) == .opus)
        #expect(StreamPrefs().formatKept(choosing: .original) == nil)
        #expect(StreamPrefs(wifi: .mp3(kbps: 192)).formatKept(choosing: .mp3(kbps: 128)) == nil)
        #expect(StreamPrefs(format: .aac).formatKept(choosing: .mp3(kbps: 128)) == .aac)
    }

    @Test func thePickIsStoredAndAnOlderStoreHasNone() throws {
        let kept = try JSONDecoder().decode(StreamPrefs.self, from: JSONEncoder().encode(StreamPrefs(mobile: .mp3(kbps: 128), format: .opus)))
        #expect(kept.format == .opus)
        let older = try JSONDecoder().decode(StreamPrefs.self, from: JSONEncoder().encode(StreamPrefs(mobile: .mp3(kbps: 128))))
        #expect(older.format == nil)
        #expect(older.sentAs == .mp3)
    }

    @Test func aServerThatCannotStartPartwayIsAskedForMp3() {
        #expect(startsPartway(extensions: ["transcodeOffset:1"], isOcto: false))
        #expect(startsPartway(extensions: ["octoFamily:1"], isOcto: false))
        #expect(startsPartway(extensions: [], isOcto: true))
        #expect(!startsPartway(extensions: ["formPost:1"], isOcto: false))
        #expect(DownloadFormat.opus.from(serverStartsPartway: false) == .mp3)
        #expect(DownloadFormat.opus.from(serverStartsPartway: true) == .opus)
    }

    @Test func onlyMp3AsksForItsLengthUpFront() {
        let asked = { (format: DownloadFormat) in Dictionary(uniqueKeysWithValues: flac.request(.mp3(kbps: 128), format).params) }
        #expect(asked(.mp3) == ["format": "mp3", "maxBitRate": "128", "estimateContentLength": "true"])
        #expect(asked(.opus) == ["format": "opus", "maxBitRate": "128"])
        #expect(asked(.aac) == ["format": "aac", "maxBitRate": "128"])
    }

    @Test func aStreamFromAPlaceNamesItsSecondAndNoLength() throws {
        let client = SubsonicClient(baseURL: URL(string: "http://music.test")!, credentials: Credentials(username: "u", password: "p"),
                                    device: DeviceIdentity(id: "test-device", name: "Test phone"), appVersion: "1.0")
        let asked = { (startSeconds: Int?) in
            let url = client.streamURL(serverId: "s1", request: StreamRequest(128), startSeconds: startSeconds)
            return Dictionary(uniqueKeysWithValues: URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems!.map { ($0.name, $0.value ?? "") })
        }
        #expect(asked(61)["timeOffset"] == "61")
        #expect(asked(61)["estimateContentLength"] == nil)
        #expect(asked(0)["timeOffset"] == nil)
        #expect(asked(nil)["estimateContentLength"] == "true")
    }

    @Test func aCopySavedInAnotherFormatPlaysAndTheFormatInUseIsFirst() {
        let wanted = flac.request(.mp3(kbps: 128), .opus)
        let mp3 = streamCacheKey("server:a", flac, StreamRequest(128))
        #expect(chooseRequest("server:a", flac, .mp3(kbps: 128), .opus, fullySaved: { _ in false }) == wanted)
        #expect(chooseRequest("server:a", flac, .mp3(kbps: 128), .opus, fullySaved: { $0 == mp3 }) == StreamRequest(128))
        #expect(requestVariants(flac, .opus)[1].format == .opus)
    }

    @Test func aStreamMadeAsItPlaysIsReadInOrder() {
        let opus = StreamRequest(128, format: .opus, estimate: false)
        let aac = StreamRequest(128, format: .aac, estimate: false)
        let file = StreamRequest(nil)
        #expect(streamReading(opus, contentType: "audio/ogg", lengthKnown: false) == .oggInOrder)
        #expect(streamReading(opus, contentType: "audio/ogg; codecs=opus", lengthKnown: true) == .oggInOrder)
        #expect(streamReading(aac, contentType: "audio/aac", lengthKnown: true) == .inOrder)
        #expect(streamReading(StreamRequest(128), contentType: "audio/mpeg", lengthKnown: false) == .inOrder)
        #expect(streamReading(StreamRequest(128), contentType: "audio/mpeg", lengthKnown: true) == .file)
        #expect(streamReading(file, contentType: "audio/flac", lengthKnown: true) == .file)
        #expect(streamReading(opus, contentType: "audio/flac", lengthKnown: true) == .file)
    }

    @Test func aStreamTheServerMadeSmallerItselfCanStartPartway() {
        #expect(isMadeSmaller(StreamRequest(128), headers: [:]))
        #expect(isMadeSmaller(StreamRequest(nil), headers: ["X-Octo-Stream-Mode": ["transcode"]]))
        #expect(!isMadeSmaller(StreamRequest(nil), headers: ["X-Octo-Stream-Mode": ["direct"]]))
    }
}

import Foundation
import Testing
@testable import OctoKit

/// A song from the web refused with 429 while the server's web source is rate limited: the song
/// pauses for the server's Retry-After (60 seconds without one, 1 to 900) and says how long,
/// instead of skipping song after song; every other refusal keeps the skip it has.
@Suite struct WebWaitTests {
    @Test func a429WaitsAsLongAsTheServerSaysAndEveryOtherRefusalSkips() {
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 429, retryAfter: 120), online: true) == .waitWeb(seconds: 120))
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 429), online: true) == .waitWeb(seconds: 60))
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 429, retryAfter: 4_000), online: false) == .waitWeb(seconds: 900))
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 429, retryAfter: 0), online: true) == .waitWeb(seconds: 1))
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 404), online: true) == .skipSong)
        #expect(playbackErrorAction(PlayError(.badHttpStatus, httpStatus: 503, retryAfter: 30), online: true) == .skipSong)
    }

    @Test func aRateLimitIsNotAskedAgainAtOnce() {
        #expect(refusalAction(status: 429, offset: 0, errorsInARow: 1, online: true) == .fail)
        #expect(retryAfterSeconds(" 240 ") == 240)
        #expect(retryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT") == nil)
        #expect(retryAfterSeconds(nil) == nil)
    }

    @Test func theWaitIsWordedFromTheSeconds() {
        OctoStrings.$taskLocale.withValue(.en) {
            #expect(webWaitLine(30) == "Songs from the web are paused for now. Octo tries again in a minute.")
            #expect(webWaitLine(60) == "Songs from the web are paused for now. Octo tries again in a minute.")
            #expect(webWaitLine(120) == "Songs from the web are paused for now. Octo tries again in 2 minutes.")
            #expect(webWaitLine(480) == "Songs from the web are paused for now. Octo tries again in 8 minutes.")
            #expect(webWaitLine(900) == "Songs from the web are paused for now. Octo tries again in 15 minutes.")
        }
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(webWaitLine(60) == "Треки из сети пока на паузе. Octo попробует снова через минуту.")
            #expect(webWaitLine(240) == "Треки из сети пока на паузе. Octo попробует снова через 4 минуты.")
            #expect(webWaitLine(300) == "Треки из сети пока на паузе. Octo попробует снова через 5 минут.")
        }
    }
}

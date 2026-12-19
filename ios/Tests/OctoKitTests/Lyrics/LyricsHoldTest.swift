import OctoKit
import Testing

@Suite struct LyricsHoldTest {
    @Test func aPassingHiddenOnTheSameSongKeepsWhatWasShown() {
        let hold = LyricsHold.empty.noting(.none, songId: "A").noting(.hidden, songId: "A")
        #expect(hold.shown(.hidden, songId: "A") == LyricsState.none)
    }

    @Test func aNewSongLetsGoOfTheOldSongsAnswer() {
        let hold = LyricsHold.empty.noting(.failed("A"), songId: "A").noting(.hidden, songId: "B")
        #expect(hold.shown(.hidden, songId: "B") == .hidden)
        #expect(hold.shown(.loading, songId: "B") == .loading)
    }

    @Test func theOldSongsAnswerNeverShowsWhileAnotherPlays() {
        let hold = LyricsHold.empty.noting(.failed("A"), songId: "A")
        #expect(hold.shown(.hidden, songId: "B") == .hidden)
        #expect(hold.shown(.loading, songId: "B") == .loading)
    }

    @Test func lyricsTheListenerHidAlwaysShowAsHidden() {
        let hold = LyricsHold.empty.noting(.none, songId: "A").noting(.hiddenForSong, songId: "A")
        #expect(hold.shown(.hiddenForSong, songId: "A") == .hiddenForSong)
        #expect(hold.shown(.hidden, songId: "A") == .hiddenForSong)
    }

    @Test func rapidTogglesOnOneSongSettleOnItsLatestAnswer() {
        var hold = LyricsHold.empty
        for next in [LyricsState.loading, .hidden, .loading, .hidden, .failed("A"), .hidden, .none, .hidden] {
            hold = hold.noting(next, songId: "A")
        }
        #expect(hold.shown(.hidden, songId: "A") == LyricsState.none)
    }

    @Test func nothingPlayingShowsHidden() {
        #expect(LyricsHold.empty.shown(.hidden, songId: nil) == .hidden)
    }
}

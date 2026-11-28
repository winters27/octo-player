import AVFoundation
import OctoKit

/// The audio side of the sound settings: every song plays through Octo's shaping, in order the
/// level (ReplayGain and the equalizer's preamp), the equalizer's filters, mono and balance,
/// then the limiter. Changes glide in over 30 ms, so nothing clicks.
///
/// The engine hands over decoded sound itself: each deck makes one `SoundStream` and runs its
/// buffers through it.
final class SoundProcessor: @unchecked Sendable {
    /// The settings every stream follows.
    let settings = SoundSettingsBox()
    /// The album of the last song set up, for Smart loudness, shared by every deck.
    private let albums = AlbumRun()

    func update(_ next: SoundSettings) {
        settings.set(next)
    }

    /// Decides, in the order songs are set up to play, how a song's loudness is judged: the
    /// values its source keeps, and whether it follows a song from the same album. Call it for
    /// each song as it is queued to play, in play order.
    func songSetUp(_ song: Song) -> SongSetUp {
        let album = albumKey(albumId: song.albumId, albumTitle: song.album, albumArtist: nil, artist: song.artist)
        let follows = albums.follows(song.id.isEmpty ? nil : song.id, album)
        let stored = song.replayGain.flatMap {
            ReplayGainTags.stored(trackGain: $0.trackGain, trackPeak: $0.trackPeak, albumGain: $0.albumGain, albumPeak: $0.albumPeak)
        }
        return SongSetUp(songId: song.id, stored: stored, followsSameAlbum: follows)
    }

    /// A song's ReplayGain as the decks apply it, in dB, by the settings now.
    func replayGainDb(_ song: SongLoudness?) -> Double { songGainDb(settings.read().settings, song) }

    /// How a song queued after `previous` would be judged for loudness, as `songSetUp` judges it
    /// but without moving the album run: the values its source keeps, and whether it comes from
    /// the same album; the same song again keeps the answer `previousLoudness` had.
    func queuedLoudness(_ song: Song, after previous: Song?, previousLoudness: SongLoudness? = nil) -> SongLoudness {
        queuedSongLoudness(stored: Self.stored(song), album: Self.album(song), afterAlbum: previous.flatMap(Self.album),
                           songId: song.id.isEmpty ? nil : song.id, afterSongId: previous.flatMap { $0.id.isEmpty ? nil : $0.id },
                           afterFollows: previousLoudness?.followsSameAlbum ?? false)
    }

    private static func album(_ song: Song) -> String? {
        albumKey(albumId: song.albumId, albumTitle: song.album, albumArtist: nil, artist: song.artist)
    }

    private static func stored(_ song: Song) -> ReplayGainInfo? {
        song.replayGain.flatMap {
            ReplayGainTags.stored(trackGain: $0.trackGain, trackPeak: $0.trackPeak, albumGain: $0.albumGain, albumPeak: $0.albumPeak)
        }
    }

    /// A shaping stream for one deck of an engine that runs the sound itself. While
    /// `keepActive` says so (a crossfade is possible), the stream runs even with nothing to
    /// shape, passing the sound through unchanged.
    func makeStream(keepActive: @escaping @Sendable () -> Bool = { false }) -> SoundStream {
        SoundStream(step: ShapingStep(settings: settings, keepActive: keepActive))
    }
}

/// How a song's loudness is judged, decided when it was set up to play.
struct SongSetUp: Sendable {
    let songId: String
    /// The values its source keeps, checked like tags.
    let stored: ReplayGainInfo?
    let followsSameAlbum: Bool

    /// The song's loudness, given the tags its sound carries.
    func loudness(tags: ReplayGainInfo?) -> SongLoudness {
        SongLoudness(ReplayGainTags.choose(stream: tags, stored: stored), followsSameAlbum: followsSameAlbum)
    }
}

/// One deck's sound shaping, for an engine that hands Octo its decoded sound buffer by buffer
/// (planar floats, full scale at 1). In use:
///
/// - `setNextSong` as each song is set up on the deck; it is taken up at the next `flush`.
/// - `configure` with the stream's format; whether the stream runs is decided here.
/// - `flush` when a song starts (once the one before has played out) and after every seek.
/// - `process` for each buffer, in place (the same number of frames out, a moment late) or
///   from input to output (fewer frames out while the limiter's delay fills).
/// - `endOfStream` at the end of a song, for the frames still held back.
///
/// The crossfade's own stage, when there is one, runs on what comes out.
final class SoundStream: @unchecked Sendable {
    private let step: ShapingStep

    init(step: ShapingStep) {
        self.step = step
    }

    /// The song that plays next on this deck: how it was set up (`SoundProcessor.songSetUp`)
    /// and the loudness tags its file carries, when the engine read them.
    func setNextSong(_ setUp: SongSetUp, tags: ReplayGainInfo? = nil) {
        step.setNextSong(setUp.loudness(tags: tags))
    }

    /// Sets up for a stream's format; returns whether the stream is shaped.
    @discardableResult
    func configure(sampleRate: Double, channels: Int) -> Bool {
        step.configure(sampleRate: sampleRate, channels: channels)
    }

    func flush() {
        step.flush()
    }

    /// Shapes buffers in place, the same number of frames out as in.
    func process(_ channels: [UnsafeMutablePointer<Float>], frames: Int) {
        step.process(channels, frames: frames)
    }

    /// Shapes `input` into `output` (which may be the same buffers); returns the frames written.
    func process(_ input: [UnsafeMutablePointer<Float>], frames: Int, output: [UnsafeMutablePointer<Float>]) -> Int {
        step.process(input, frames: frames, output: output)
    }

    /// Shapes a buffer of planar floats in place.
    func process(_ buffer: AVAudioPCMBuffer) {
        guard let data = buffer.floatChannelData else { return }
        let channels = (0..<Int(buffer.format.channelCount)).map { data[$0] }
        step.process(channels, frames: Int(buffer.frameLength))
    }

    /// Writes the frames still held back to `output` at the end of a song; returns how many.
    func endOfStream(into output: [UnsafeMutablePointer<Float>]) -> Int {
        step.endOfStream(into: output)
    }

    /// Whether this stream is shaped, as decided by the last `configure`.
    var isActive: Bool { step.isActive }

    /// How many frames late the shaped sound comes out.
    var latency: Int { step.latency }

    func reset() {
        step.reset()
    }
}

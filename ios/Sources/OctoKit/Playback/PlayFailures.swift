import Foundation
import OctoWords

/// Why a song would not play, in the words every app shows.
public enum PlayFailure: String, Sendable, CaseIterable {
    case missing = "That song isn't on the server any more."
    case refused = "The server wouldn't send that song."
    case unreachable = "Couldn't reach the server to play that song."
    case unsupported = "Octo can't play that kind of file."
    case damaged = "That song's file is damaged."
    case device = "The sound device stopped working. Pick another output."
    case signInPage = "A sign-in page answered instead of the server."
    case other = "That song couldn't play."

    public var words: String { rawValue }
}

/// The one line shown when a song is passed over, or when it was the last that could have played.
public func skippedLine(_ title: String, _ why: String) -> String { "Skipped \(title). \(why)" }

public func stoppedLine(_ title: String, _ why: String) -> String { "Couldn't play \(title). \(why)" }

/// What kind of error stopped a song, as the player reports it.
public enum PlayErrorCode: Sendable, Equatable {
    case badHttpStatus
    case fileNotFound
    case networkConnectionFailed
    case networkConnectionTimeout
    case timeout
    case decodingFormatUnsupported
    case decodingFormatExceedsCapabilities
    case parsingContainerUnsupported
    case parsingManifestUnsupported
    case parsingContainerMalformed
    case parsingManifestMalformed
    case decodingFailed
    case audioTrackInitFailed
    case audioTrackWriteFailed
    /// The server began sending another file for the song than the one being played, after the
    /// player had read from it: the song is opened again from where it is.
    case sourceChanged
    /// A sign-in page answered where the song was asked of the server: a web page, refused
    /// before the player read it.
    case signInPage
    /// Reading failed some other way, such as a load refused before the server was asked.
    case ioUnspecified
    case unspecified
}

/// A song that could not play: what kind of error, and for an HTTP answer its status.
public struct PlayError: Error, Sendable, Equatable {
    public var code: PlayErrorCode
    public var httpStatus: Int?
    /// The whole seconds a refusal asked the player to wait, when it said.
    public var retryAfter: Int?
    /// Said in the log, never shown.
    public var detail: String

    public init(_ code: PlayErrorCode, httpStatus: Int? = nil, retryAfter: Int? = nil, detail: String = "") {
        self.code = code
        self.httpStatus = httpStatus
        self.retryAfter = retryAfter
        self.detail = detail
    }
}

/// Which of the shared reasons an error is, from its kind and, for an HTTP answer, its status.
/// A song found online (`outside`) was never on the server, so a "not found" for it is the
/// server not sending it.
public func playFailureOf(_ code: PlayErrorCode, httpStatus: Int? = nil, outside: Bool = false) -> PlayFailure {
    switch code {
    case .badHttpStatus:
        (httpStatus == 404 || httpStatus == 410) && !outside ? .missing : .refused
    case .fileNotFound: .missing
    case .networkConnectionFailed, .networkConnectionTimeout, .timeout: .unreachable
    case .decodingFormatUnsupported, .decodingFormatExceedsCapabilities, .parsingContainerUnsupported, .parsingManifestUnsupported:
        .unsupported
    case .parsingContainerMalformed, .parsingManifestMalformed, .decodingFailed: .damaged
    case .audioTrackInitFailed, .audioTrackWriteFailed: .device
    case .signInPage: .signInPage
    case .sourceChanged, .ioUnspecified, .unspecified: .other
    }
}

public func playFailureOf(_ error: PlayError, outside: Bool = false) -> PlayFailure {
    playFailureOf(error.code, httpStatus: error.httpStatus, outside: outside)
}

/// Shown when playback pauses in place because the device lost its connection instead of skipping
/// through the rest of the queue.
public let waitingForConnectionText = "Waiting for a connection"

/// What the player does when a song fails to play.
public enum PlaybackErrorAction: Sendable, Equatable {
    /// Pause in place and resume automatically once the device is back online.
    case waitOffline
    /// Skip to the next song (or stop if none can play).
    case skipSong
    /// Too many songs from the web right now: pause in place and play again after this long.
    case waitWeb(seconds: Int)
}

/// The whole seconds of a `Retry-After` header; nil for a date or anything else.
public func retryAfterSeconds(_ header: String?) -> Int? {
    guard let header, let seconds = Int(header.trimmingCharacters(in: .whitespaces)), seconds >= 0 else { return nil }
    return seconds
}

/// The line shown while songs from the web wait, worded from the seconds the server asked for.
public func webWaitLine(_ seconds: Int) -> String {
    seconds <= 60
        ? OctoStrings.t("imports.play.rate_limited_minute")
        : OctoStrings.pGrouped("imports.play.rate_limited_minutes", count: (seconds + 59) / 60)
}

/// Whether `error` is a connection drop while the device is offline, rather than a song-specific
/// failure (404/410, sign-in page, damaged/unsupported file, missing local copy).
public func isOfflineNetworkError(_ error: PlayError, online: Bool) -> Bool {
    guard !online else { return false }
    switch error.code {
    case .networkConnectionFailed, .networkConnectionTimeout, .timeout:
        return true
    case .ioUnspecified:
        return error.detail == "No connection"
    case .badHttpStatus, .fileNotFound, .decodingFormatUnsupported, .decodingFormatExceedsCapabilities,
         .parsingContainerUnsupported, .parsingManifestUnsupported, .parsingContainerMalformed,
         .parsingManifestMalformed, .decodingFailed, .audioTrackInitFailed, .audioTrackWriteFailed,
         .sourceChanged, .signInPage, .unspecified:
        return false
    }
}

/// Octo answers 429 only for a song from the web while its web source is rate limited, with
/// the seconds to wait (60 without them, 1 to 900).
public func playbackErrorAction(_ error: PlayError, online: Bool) -> PlaybackErrorAction {
    if error.code == .badHttpStatus, error.httpStatus == 429 {
        return .waitWeb(seconds: min(900, max(1, error.retryAfter ?? 60)))
    }
    return isOfflineNetworkError(error, online: online) ? .waitOffline : .skipSong
}

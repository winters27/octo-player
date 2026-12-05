import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Add albums from covers, live rings, crash reports"

    /// Whether the card about what is new should show: once after each new version, not again
    /// for a later build of the same version (TestFlight raises the build on every upload), and
    /// not on a fresh install, which has nothing to compare with. A version that does not read as
    /// one counts as new when it differs.
    public static func due(lastSeen: String?, current: String, freshInstall: Bool) -> Bool {
        guard let lastSeen else { return !freshInstall }
        guard let seen = PlayerVersion.parse(lastSeen), let running = PlayerVersion.parse(current) else {
            return lastSeen != current
        }
        return seen < running
    }

    /// The version counted as seen. Older builds kept the build number they showed the news
    /// for instead of a version; one found means this version's news was already read.
    public static func seenVersion(stored: String?, storedBuild: Int?, current: String) -> String? {
        if let stored { return stored }
        return storedBuild == nil ? nil : current
    }

    public static let notes = """
    **Add an album right from its cover**, **live seven-stage download rings**, **animated cover washes**, and **on-device crash reports**.

    ## Playing

    - **Smooth handoff from outside songs.** When a song you started playing from outside your library finishes downloading, it hands off quietly to your library copy without interrupting playback.

    ## Your server

    - **Add an album from its cover.** Outside and partly owned album cards carry a glass plus button in the bottom-right corner that asks your Octo server for the album or its missing songs, fills a progress ring, flashes a checkmark, and fades away once it lands.
    - **Live download rings everywhere.** Song and album add buttons show every stage of the download with real progress. Needs Octo server 2026.12.05 for live YouTube byte progress.

    ## Your phone

    - **Crash reports.** Settings > About > Crash reports collects MetricKit crashes, hangs and launch loops, strips names, paths, addresses and tokens, opens a pre-filled or matching GitHub issue only when you press Report on GitHub, and can optionally send scrubbed reports to your own Octo server.

    ## Lyrics

    - Lyrics work as before.

    ## Sound

    - Sound works as before.

    ## Look

    - **Animated cover washes.** The player color wash follows an animated cover's poster frame.

    ## iPhone

    - Add buttons and progress rings carry clear VoiceOver labels for each download stage.
    """
}

import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Radio discovery slider, Fix this song, fewer crashes"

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
    **Choose how much new music radio plays**, **fix a song that came in wrong**, and **a steadier app**.

    ## Playing

    - **Discovery slider for radio.** Set how much of a station comes from your library and how much is new to you, from Library only to All new, and change it while the station plays. Needs the next Octo server update.
    - **Steadier streaming.** Songs recover from a dropped connection instead of skipping, an offline queue passes over songs that aren't downloaded, and long converted songs start sooner.

    ## Your server

    - **Fix this song.** When a song came in wrong (no vocals, the wrong version, glitchy, or wrong tags), pick what's wrong from its menu and Octo finds a better copy, with Put back if you change your mind. Shows when your Octo server offers it.
    - **Listen first counts real listening.** With the next Octo server update, time spent paused no longer counts toward a play.
    - **Family members fix their own library.** Listed Family members can fix Library health findings in their own library. Deleting from disk stays with the admin.

    ## Your phone

    - **Fewer crashes.** Octo no longer crashes when it reopens to a page you left, starts clean on Home after two quick failed launches, and keeps widget crashes out of the app's own crash reports.
    - **Memory stays flat.** Long listening, big libraries and live radio no longer make Octo grow over time.

    ## Lyrics

    - Lyrics work as before.

    ## Sound

    - Sound works as before.

    ## Look

    - The look is the same as before.

    ## iPhone

    - Playlist menus show only what your server allows, and a failed action says what went wrong instead of doing nothing.
    """
}

import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Radio starts right away, Fix this song, a new sign-in"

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
    **Radio that starts right away**, **a slider for how much new music it plays**, and **Fix this song**.

    ## Radio

    - **Radio starts right away.** With the newest Octo server, a station's first songs are in the queue almost at once, and the rest follow.
    - **Discovery slider.** On an Octo server, move it while a station plays to lean toward songs you know or songs you've never heard.

    ## Your library

    - **Fix this song.** On an Octo server that offers it, open a song's menu and pick what's wrong with it. Octo finds a better copy and swaps it in while you listen, and Put back returns the old one.
    - **Family members** can fix their own library from Library health, when your Octo server allows it.

    ## Your server

    - **Outside music follows your server.** Octo shows and saves songs found online the way your server is set: Off, Stream only, or Stream and save.
    - **A new sign-in screen**, with Octo's octopus over a lit horizon.

    ## iPhone

    - The **+** button adds songs found online again.
    - Octo no longer crashes when you open it with a link copied.
    """
}

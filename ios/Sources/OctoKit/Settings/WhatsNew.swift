import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Streaming format chooser, Tailscale cellular fix, faster UI"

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
    **Pick your streaming format**, **reliable Tailscale on cellular**, and **faster, smoother screens**.

    ## Playback

    - **Streaming format chooser.** Pick Opus, AAC, or MP3 for smaller streams on mobile data, with smooth seeking anywhere in the song.
    - **Smoother everywhere.** Faster launch, lazy scrolling on large lists and grids, and a resting player background while paused.

    ## Library

    - **Album covers fixed.** Artwork stays visible across grids, lists, and the player with faster fallback when covers update.
    - **Complete artist pages.** With the newest Octo server, open artist pages fill in more albums without moving your place.

    ## Your server

    - **Tailscale on cellular.** Fixed Tailscale addresses failing on mobile data and improved Wi-Fi to cellular handoffs.
    - **Smarter sign-in.** Octo finds HTTPS or HTTP automatically and asks before using plain HTTP over the internet.
    - **Koito and Maloja.** Send your plays straight to your own ListenBrainz-compatible server.
    """
}

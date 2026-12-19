import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Octo Connect, native iOS 26 nav, iPad & iPhone Duo layouts"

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
    **Octo Connect across your devices**, **native iOS 26 navigation**, and **full iPad and iPhone Duo layouts**.

    ## New

    - **Octo Connect & Play separately.** Open Devices in the player to see your other Octo devices signed into the same server. Control another device without moving audio, continue what's playing on this device with artwork, queue, and clear takeover feedback (even when a song takes a moment to start), or switch on **Play separately** so multiple devices can play their own music at the same time.
    - **Native iOS 26 navigation, iPad, and iPhone Duo.** Native navigation bars with edge-swipe back and translucent Queue cards while keeping Octo's floating Liquid Glass bar, wide adaptive grids and readable layouts on iPad, and fold-aware layouts on iPhone Duo.
    - **Headset resume window.** Choose how long Octo waits before headset play stops resuming (5 min, 10 min, 30 min, 1 hour, or Always) in Settings > Playback.
    - **Expanded Siri & Shortcuts actions.** New Shortcuts actions for Shazam/search/add to library, adding or removing playlist songs, managing the queue, setting a sleep timer, downloading albums, and composable play actions.

    ## Improved and fixed

    - **Redesigned Family and Bring your music flows.** Cleaner invite, remove, and leave dialogs plus clearer step-by-step TuneMyMusic import guidance.
    - **Smart and read-only server playlists.** Grouped cleanly without broken edit or delete actions.
    - **Playback and library fixes.** Fixed lyrics toggle blank and streaked frames, playlist download counts, missing album tracks filling in as they arrive, radio discovery balance, and steadier Top Charts playback under YouTube rate limits.
    - **About license viewer.** Read Octo's license directly in Settings > About.
    """
}

import Foundation

/// What this update brings: the one line the card on Home shows, and the notes the panel shows,
/// as markdown. Both are rewritten with each update.
public enum WhatsNew {
    /// The one line the card on Home shows. Kept short.
    public static let summary = "Remove waiting downloads, artists' other releases, clearer health"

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
    **Remove** for downloads that wait, **an artist's other releases** on their page, **Library health** that says who can fix it, and a lighter, steadier app.

    ## Playing

    - **Octo opens steadier.** It reads nothing from the phone before its first unlock, and a press, a link or a Siri request that starts Octo waits for your library to open.

    ## Your server

    - **Remove a download that waits.** A song you hearted that is still waiting has Remove in its row, in its swipe and in its log. It asks first and takes your heart back. Needs Octo server 2026.12.02.
    - **An artist's other releases.** A library artist's page lists the rest of their releases from your Octo server, on shelves of their own after your library's, newest first. With Library songs only on, they stay hidden.
    - **Search marks what you don't have.** Songs and albums found outside your library start under a quiet "Not in your library" divider, and artists never carry a plus.
    - **Library health says who can fix each check**, what to do by hand, and what a join left apart and why. Needs Octo server 2026.12.02.
    - The sign-in page's Advanced line reads "Sign-in page, home address and more", on one line.

    ## Your phone

    - **Memory stays flat on long listening:** covers decode at the size they show, and the library keeps only what it needs.
    - A damaged library file is opened fresh, and Octo says so.
    - A launch in the background never starts a library copy.

    ## Lyrics

    - Lyrics work as before.

    ## Sound

    - Sound works as before.

    ## Look

    - At the largest text sizes, health pages, download logs and buttons wrap their words instead of running off the screen.
    - Warning words read clearly on the light themes.

    ## iPhone

    - **Signed until.** When Octo was sideloaded, Settings > About shows the date its signing ends, and a notice comes the day before, so you know when to refresh it in AltStore or SideStore.
    - Octo asks for Siri only when its signing allows Siri.
    - **CarPlay** says why its lists are not there yet, and tries again while the car stays connected.
    - **Details for a bug report** in Settings > About > Help: one text file you can read before it leaves the phone, with addresses, names and tokens taken out.
    """
}

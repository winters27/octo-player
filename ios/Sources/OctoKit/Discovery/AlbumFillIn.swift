// An album's songs filling in while its page is open. An Octo server answers with the library's
// songs alone when its catalog lookup outlasts 80 ms, and marks the answer octoFillInPending:
// `pollAlbumFillIn` asks up to three more times, 1.5 s apart, stopping on error or cancellation
// without replacing what the page already has. The same rules as the Kotlin apps' AlbumFillIn.kt.
import Foundation

public let albumFillInTries = 3
public let albumFillInGap: Duration = .milliseconds(1_500)

/// Asks for an album's listing and, while the server marks it still filling in, asks up to
/// `tries` more times, `gap` apart. Each answer is handed to `show`; nil (offline, refused, or
/// not applicable) or cancellation stops immediately without replacing what was already shown.
public func pollAlbumFillIn<Answer>(
    tries: Int = albumFillInTries,
    gap: Duration = albumFillInGap,
    isolation: isolated (any Actor)? = #isolation,
    pending: (Answer) -> Bool,
    wait: (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
    ask: () async -> Answer?,
    show: (Answer) -> Void
) async {
    guard tries >= 0 else { return }
    for tried in 0...tries {
        if tried > 0 {
            do { try await wait(gap) } catch { return }
        }
        guard !Task.isCancelled, let answer = await ask(), !Task.isCancelled else { return }
        show(answer)
        if !pending(answer) { return }
    }
}

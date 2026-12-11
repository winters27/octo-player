import Foundation

public enum SongFixWords {
    public static let menuRow = "Fix this song"
    public static let title = "Fix this song"
    public static let chooserPrompt = "What is wrong with this song?"
    public static let done = "Done"
    public static let cancel = "Cancel"
    public static let tryAgain = "Try again"
    public static let undo = "Undo"
    public static let back = "Back"

    public static let offlineMessage = "Connect to your Octo server to fix this song."
    public static let serverUnreachable = "Could not reach your server just now."
    public static let lostConnectionCheckingAgain = "Lost connection to server. Checking again..."
    public static let pollTimedOut = "This fix is still running on your server. You can close this sheet and check back shortly."

    public static let putBackTitle = "Put back previous copy"
    public static let putBackAction = "Put back"
    public static let puttingBack = "Putting back previous copy..."
    public static let putBackDefaultSummary = "Restore the copy from before the last swap."

    public static let instrumentalTitle = "Instrumental or no vocals"
    public static let instrumentalDetail = "Plays the beat without the vocals, or is a karaoke version."
    public static let wrongVersionTitle = "Wrong version"
    public static let wrongVersionDetail = "Clean edit, live recording, remix, speed change, or a different song."
    public static let qualityGlitchTitle = "Glitchy, cut off, or low quality"
    public static let qualityGlitchDetail = "Skips, cuts off early, clips, or sounds muffled."
    public static let metadataTitle = "Wrong tags, cover art, or lyrics"
    public static let metadataDetail = "Audio sounds right, only the details, cover art, or lyrics are wrong."

    public static let mismatchClean = "Clean instead of explicit"
    public static let mismatchLiveOrAcoustic = "Live or acoustic"
    public static let mismatchRemixOrSpeed = "Remix or speed change"
    public static let mismatchDifferentSong = "Different song"

    public static let chooseSyncedLyrics = "Choose synced lyrics"
    public static let lookUpTags = "Look up tags"
    public static let fixCoverArt = "Fix cover art"
    public static let openInManage = "Open in Manage"
    public static let wrongLyricsLink = "Wrong lyrics?"

    public static let findAndReplace = "Find and replace"
    public static let requestFix = "Request fix"
    public static let pickYourself = "Pick a copy yourself"
    public static let notePlaceholder = "Optional note for the owner"

    public static let loadingOptions = "Checking this song..."
    public static let searchingCopy = "Looking for a better copy..."
    public static let sendingRequest = "Sending fix request..."
    public static let notFoundDefault = "No matching copy was found. Your current file was left untouched."
    public static let fixFailedDefault = "Could not replace this song right now. Your current file was left untouched."
    public static let requestSent = "Fix request sent. You will hear when the owner reviews it."
    public static let familyRequestBadge = "Song fix"

    private static let dot = " \u{00B7} "

    public static func issueTitle(_ issue: FixIssue) -> String {
        switch issue {
        case .instrumental: instrumentalTitle
        case .wrongVersion: wrongVersionTitle
        case .qualityGlitch: qualityGlitchTitle
        case .metadata: metadataTitle
        }
    }

    public static func issueDetail(_ issue: FixIssue) -> String {
        switch issue {
        case .instrumental: instrumentalDetail
        case .wrongVersion: wrongVersionDetail
        case .qualityGlitch: qualityGlitchDetail
        case .metadata: metadataDetail
        }
    }

    public static func wrongVersionLabel(_ kind: WrongVersionKind) -> String {
        switch kind {
        case .clean: mismatchClean
        case .liveOrAcoustic: mismatchLiveOrAcoustic
        case .remixOrSpeed: mismatchRemixOrSpeed
        case .differentSong: mismatchDifferentSong
        }
    }

    public static func issueLabel(issue: String?, mismatch: String?) -> String? {
        guard let rawIssue = issue?.trimmingCharacters(in: .whitespacesAndNewlines), !rawIssue.isEmpty else {
            return nil
        }
        switch rawIssue {
        case FixIssue.instrumental.rawValue:
            return instrumentalTitle
        case FixIssue.qualityGlitch.rawValue:
            return qualityGlitchTitle
        case FixIssue.wrongVersion.rawValue:
            if let rawMismatch = mismatch?.trimmingCharacters(in: .whitespacesAndNewlines),
               let kind = WrongVersionKind(rawValue: rawMismatch) {
                return wrongVersionTitle + dot + wrongVersionLabel(kind)
            }
            return wrongVersionTitle
        case FixIssue.metadata.rawValue:
            return metadataTitle
        default:
            return rawIssue
        }
    }

    public static func checkingCandidate(index: Int, total: Int) -> String {
        if total > 0 && index > 0 {
            return "Checking candidate \(index) of \(total)..."
        }
        return searchingCopy
    }

    public static func replacedToast(title: String) -> String {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Replaced song" : "Replaced \(trimmed)"
    }

    public static func putBackToast(title: String) -> String {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Put back previous copy" : "Put back previous copy of \(trimmed)"
    }

    public static func putBackSummary(_ info: PutBackInfo) -> String {
        if let summary = trimmedOrNil(info.summary) {
            return summary
        }
        let was = trimmedOrNil(info.wasSummary)
        let now = trimmedOrNil(info.nowSummary)
        if let was, let now {
            return "Restore \(was) (replaces \(now))"
        }
        if let was {
            return "Restore \(was)"
        }
        return putBackDefaultSummary
    }

    private static func trimmedOrNil(_ text: String?) -> String? {
        guard let text else { return nil }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    public static var allStaticCopy: [String] {
        [
            menuRow, title, chooserPrompt, done, cancel, tryAgain, undo, back,
            offlineMessage, serverUnreachable, lostConnectionCheckingAgain, pollTimedOut,
            putBackTitle, putBackAction, puttingBack, putBackDefaultSummary,
            instrumentalTitle, instrumentalDetail, wrongVersionTitle, wrongVersionDetail,
            qualityGlitchTitle, qualityGlitchDetail, metadataTitle, metadataDetail,
            mismatchClean, mismatchLiveOrAcoustic, mismatchRemixOrSpeed, mismatchDifferentSong,
            chooseSyncedLyrics, lookUpTags, fixCoverArt, openInManage, wrongLyricsLink,
            findAndReplace, requestFix, pickYourself, notePlaceholder,
            loadingOptions, searchingCopy, sendingRequest, notFoundDefault, fixFailedDefault,
            requestSent, familyRequestBadge,
        ]
    }
}

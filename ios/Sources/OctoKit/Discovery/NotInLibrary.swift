import Foundation

/// What a screen reader adds for artwork of something not in the library.
public let notInLibraryText = "Not in your library"

/// Whether a song is one found online and not in the library yet.
public func isOutsideLibrary(_ song: Song?, adopted: Set<String>) -> Bool {
    guard let song else { return false }
    return song.isExternal && !adopted.contains(song.id)
}

/// The same, from a song's id and whether the server marks it outside the library.
public func isOutsideLibrary(songId: String?, isExternal: Bool, adopted: Set<String>) -> Bool {
    guard let songId else { return false }
    return isExternal && !adopted.contains(songId)
}

/// The finds whose download has arrived in the library.
public func adoptedFinds(_ phases: [String: DownloadPhase]) -> Set<String> {
    Set(phases.filter { $0.value == .done }.keys)
}

/// How a song row says a song is not in the library: the add button at its end, only in words to
/// VoiceOver on its artwork, or not at all.
public enum AddSign: Sendable, Equatable { case button, spoken, none }

/// In a list that offers the button, a find keeps it after it is added, so the check has its
/// moment before the row turns into the library song. Elsewhere a find is said to be outside until it is
/// in the library. An account whose add does nothing (`add` none) gets no button anywhere.
public func rowAddSign(isFind: Bool, adopted: Bool, offersAdd: Bool, add: OutsideAdd = .download) -> AddSign {
    if !isFind { return .none }
    if offersAdd && add != .none { return .button }
    if adopted { return .none }
    return .spoken
}

/// What a song row's one status place, at its very end, holds: the add button for a song found
/// online that the list lets you add, the arrow for a server song kept on the phone, the cloud for
/// one that streams, or nothing (a phone file, or a find whose artwork says it). The place keeps its
/// width whatever it holds, so titles and lengths line up in every list.
public enum RowStatus: Sendable, Equatable { case add, downloaded, cloud, empty }

public func rowStatus(_ sign: AddSign, isFind: Bool, ownership: Bool, downloaded: Bool, onPhone: Bool) -> RowStatus {
    if sign == .button || (ownership && isFind) { return .add }
    if isFind { return .empty }
    if downloaded { return .downloaded }
    if onPhone { return .empty }
    return .cloud
}

/// What a screen reader says for a picture, with the note for one not in the library.
public func artworkDescription(_ description: String?, outside: Bool) -> String? {
    if !outside { return description }
    guard let description, !description.isEmpty else { return notInLibraryText }
    return "\(description), \(notInLibraryText.lowercased())"
}

/// The quiet line on an album page from the server, beside its add button, where the big cover
/// says nothing. Only for an album partly in the library: the button already says the rest is
/// not.
public func albumLibraryNote(songs: Int, outside: Int) -> String? {
    if outside <= 0 || outside >= songs { return nil }
    return "\(songs - outside) of \(songs) in your library"
}

/// The words for adding the songs of an album the library lacks.
public func addMissingLabel(_ count: Int) -> String { count == 1 ? "Add the missing song" : "Add the \(count) missing songs" }

/// How long a find's row keeps its check once the song is in the library, from when the check
/// starts drawing: the draw and a short hold.
public let checkHoldMs = 1_200

/// How long the row's words and artwork take to fade into the library song's.
public let swapFadeDurationMs = 300

/// What a row for a song found online shows: the find, the check saying it is now in the library,
/// or the library song it became.
public enum FindFace: Sendable, Equatable { case find, check, library }

/// The face a find's row moves to, given whether its song is in the library (nil while that is
/// not known yet). A row that opens on a song already in the library shows the library song
/// straight away. One whose song arrives while it is shown has the check's moment first, where the
/// row has the add button; elsewhere it turns at once.
public func nextFindFace(_ face: FindFace?, adopted: Bool?, offersAdd: Bool, add: OutsideAdd = .download) -> FindFace? {
    guard let adopted else { return face }
    guard let face else { return adopted ? .library : .find }
    if face == .find && adopted { return offersAdd && add != .none ? .check : .library }
    return face
}

/// The face once the check has had its moment.
public func afterCheck(_ face: FindFace?) -> FindFace? { face == .check ? .library : face }

/// How long the turn into the library song fades. Only a row that showed the find fades; one that
/// opened on the library song, or with reduced motion, swaps at once.
public func swapFadeMs(sawFind: Bool, calm: Bool) -> Int { sawFind && !calm ? swapFadeDurationMs : 0 }

/// The album a row names. A song found online often has its own title for an album, which says
/// nothing new, so that is left off.
public func rowAlbum(_ song: Song) -> String {
    let album = song.album ?? ""
    if song.isExternal && album.trimmingCharacters(in: .whitespacesAndNewlines)
        .caseInsensitiveCompare(song.title.trimmingCharacters(in: .whitespacesAndNewlines)) == .orderedSame {
        return ""
    }
    return album
}

/// "Artist • Album" under a song's title.
public func songSubtitle(_ song: Song) -> String {
    [song.byline, rowAlbum(song)].filter { !$0.isEmpty }.joined(separator: " • ")
}

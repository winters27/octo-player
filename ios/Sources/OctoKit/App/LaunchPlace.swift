import Foundation

/// Where the launch picture ends on a screen `screen` points tall: the picture `picture` points tall
/// is centered on the whole screen, as the system's launch screen centers it, so the shell's words
/// start under it.
public func launchPictureEnd(screen: Double, picture: Double) -> Double {
    (screen + picture) / 2
}

/// The space under the launch shell's pinned button: the screen's bottom inset (the home indicator's
/// room) and 12 points more, so the button never sits on the indicator and a phone with no inset
/// still leaves room.
public func launchButtonBottom(safeBottom: Double) -> Double {
    safeBottom + 12
}

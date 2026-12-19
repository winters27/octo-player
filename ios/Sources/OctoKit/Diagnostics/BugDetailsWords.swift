import Foundation
import OctoWords

/// Every word of the "Details for a bug report" row, its search entry and its sheet. Each value
/// equals the key of the same name in the shared bug-details/words.json, which both phones' tests
/// read.
public enum BugDetailsWords {
    public static var group: String { OctoStrings.t("about.help") }
    public static let rowTitle = "Details for a bug report"
    public static var rowHelper: String { OctoStrings.t("about.bug_details_row_helper") }
    public static let searchId = "bug_details"
    public static let searchHelper = "Version, memory and how Octo started and stopped lately, to share in an issue"
    public static let keywords = ["bug", "issue", "report", "logs", "version", "copy", "support", "share", "diagnostics", "crash"]
    public static let heading = "Details for a bug report"
    /// Holds <device> once, replaced by the device word.
    public static let paragraphOne = "These details help find what went wrong. They hold Octo's version, this <device>'s model and system version, "
        + "memory use, how Octo started and stopped lately, and the settings below."
    public static let deviceAndroid = "phone"
    public static let deviceIphone = "iPhone"
    public static let paragraphTwo = "They never hold your server's address, your user name, passwords, what you listened to, or song titles."
    public static let notReady = "Some details weren't ready and are left out."
    public static let cannotWrite = "Octo couldn't make the file. You can copy the text below."
    public static let showEverything = "Show everything"
    public static var share: String { OctoStrings.t("action.share") }
    public static let cancel = "Cancel"
    public static let shareTitle = "Octo details for a bug report"
    /// Holds <yyyy-MM-dd-HHmm> once, replaced by the local time.
    public static let fileName = "octo-details-<yyyy-MM-dd-HHmm>.txt"

    public static func paragraphOne(device: String) -> String {
        Self.paragraphOne.replacingOccurrences(of: "<device>", with: device)
    }

    public static func fileName(stamp: String) -> String {
        Self.fileName.replacingOccurrences(of: "<yyyy-MM-dd-HHmm>", with: stamp)
    }
}

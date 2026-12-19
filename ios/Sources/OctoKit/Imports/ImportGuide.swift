import Foundation
import OctoWords

// The heads-up sheet a service's tile opens before TuneMyMusic: where it goes, the four steps
// that name the service, what to bring back and how on this phone, and its two buttons. The
// words are the shared `imports.guide.*` ones every Octo surface uses.

/// The steps for one service, in the language shown.
public struct ImportGuide: Sendable, Equatable {
    public var serviceId: String
    public var title: String
    public var line: String
    public var steps: [String]
    public var back: String
    public var open: String
    public var notNow: String

    public init(_ service: ImportServiceLink) {
        let names = ["service": service.name, "tile": service.shownTile]
        serviceId = service.id
        title = OctoStrings.t("imports.guide.title", names)
        line = OctoStrings.t("imports.guide.line", names)
        steps = [
            OctoStrings.t("imports.guide.step_pick", names),
            OctoStrings.t("imports.guide.step_sign_in", names),
            OctoStrings.t("imports.guide.step_export", names),
            OctoStrings.t("imports.guide.step_save", names),
        ]
        back = OctoStrings.t("imports.guide.back_ios", names)
        open = OctoStrings.t("imports.guide.open", names)
        notNow = OctoStrings.t("imports.guide.not_now", names)
    }
}

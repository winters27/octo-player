import Foundation
import OctoWords

// A member's Getting started checklist at the top of Family: in the family, bring your music,
// Octo on the other devices. Worked out from the server's answer about the account and its
// devices; the same on every app, with the web's own last step.

/// Where the checklist shows: an app (a device of its own) or the family web page.
public enum StartSurface: Sendable {
    case app, web
}

/// The checklist's three items, in order.
public enum StartItem: String, CaseIterable, Sendable {
    case joined, music, devices
}

/// One item: whether it is done, its words, and the action that does it (nil for none).
public struct StartStep: Sendable, Equatable {
    public var item: StartItem
    public var done: Bool
    public var title: String
    public var line: String?
    public var action: String?

    public init(item: StartItem, done: Bool, title: String, line: String? = nil, action: String? = nil) {
        self.item = item
        self.done = done
        self.title = title
        self.line = line
        self.action = action
    }
}

/// The checklist while something is left: its steps, the first one not done (which carries the
/// highlight and its action), and whether only the devices step is left, when it folds to one
/// line with a way to close it.
public struct GettingStarted: Sendable, Equatable {
    public var steps: [StartStep]
    public var current: StartItem
    public var collapsed: Bool

    /// The one line the folded checklist shows, before its action.
    public var collapsedLine: String { OctoStrings.t("family.ios.start.collapsed") }
    /// The folded checklist's action.
    public var collapsedAction: String? { steps.first { $0.item == .devices }?.action }
}

/// The checklist for `me`, or nil: none for the owner, an account the family does not manage,
/// one hidden on this device, or once every step is done. Bring your music shows only when the
/// account may bring it, and is done once a list is in and no song of it waits to play; a
/// server that does not say how many lists there are counts as none yet.
public func gettingStarted(me: FamilyMe, devices: [FamilyDevice], hidden: Bool, surface: StartSurface = .app) -> GettingStarted? {
    guard me.managed, me.role != .owner, !hidden else { return nil }
    var steps: [StartStep] = []
    let owner = me.ownerName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    steps.append(StartStep(item: .joined, done: true,
                           title: owner.isEmpty ? OctoStrings.t("family.ios.start.joined") : OctoStrings.t("family.start.joined_named", ["owner": owner])))
    if me.abilities.importPlaylists {
        let lists = me.listsImported ?? 0
        let waiting = max(0, me.songsWaiting)
        if lists > 0 && waiting > 0 {
            let line = me.abilities.cleanOnly
                ? (owner.isEmpty ? OctoStrings.t("family.start.ask_owner") : OctoStrings.t("family.start.music_kid_named", ["owner": owner]))
                : OctoStrings.t("family.start.turn_on_web")
            steps.append(StartStep(item: .music, done: false, title: OctoStrings.pGrouped("family.start.waiting", count: waiting),
                                   line: line, action: OctoStrings.t("imports.bring_button")))
        } else {
            steps.append(StartStep(item: .music, done: lists > 0, title: OctoStrings.t("family.start.bring_title"),
                                   line: OctoStrings.t("family.start.bring_desc"), action: OctoStrings.t("imports.bring_button")))
        }
    }
    switch surface {
    case .app:
        steps.append(StartStep(item: .devices, done: devices.count >= 2, title: OctoStrings.t("family.start.devices"),
                               line: OctoStrings.t("family.start.devices_line"), action: OctoStrings.t("family.start.devices_button")))
    case .web:
        steps.append(StartStep(item: .devices, done: devices.count >= 1, title: OctoStrings.t("family.start.web_devices"),
                               line: OctoStrings.t("family.start.web_devices_line"), action: OctoStrings.t("family.start.web_devices_action")))
    }
    guard let current = steps.first(where: { !$0.done })?.item else { return nil }
    return GettingStarted(steps: steps, current: current, collapsed: current == .devices)
}

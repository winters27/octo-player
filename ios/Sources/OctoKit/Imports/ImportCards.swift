import Foundation
import OctoWords

// The cards at the top of Bring your music on a version 3 server: Keep copies here (keeping
// copies of songs not on this server, in bulk), Play them now (lists made before they played
// from the web), and the result once a file or text is read. Each is worked out here from the
// overview, so every case is tested, and the view only draws it. A match never promises a song
// plays: the result says a song is in, and plays from the web when pressed.

/// What a Keep copies here button does.
public enum KeepAction: Sendable, Equatable {
    case keepAll, pickLists, ask, stop, pause, resume
}

public struct KeepButton: Sendable, Equatable {
    public var action: KeepAction
    public var label: String

    public init(_ action: KeepAction, _ label: String) {
        self.action = action
        self.label = label
    }
}

/// Which case the Keep copies here card is in.
public enum KeepStage: Sendable, Equatable {
    case streamOnly, off, full, progress, approval, asked, ready, done
}

/// The Keep copies here card: its case, title, lines and buttons, the first button the main one.
public struct KeepCard: Sendable, Equatable {
    public var stage: KeepStage
    public var title: String
    public var lines: [String]
    public var buttons: [KeepButton]
    public var fraction: Double?
    public var status: String?

    public init(stage: KeepStage, title: String, lines: [String], buttons: [KeepButton], fraction: Double? = nil, status: String? = nil) {
        self.stage = stage
        self.title = title
        self.lines = lines
        self.buttons = buttons
        self.fraction = fraction
        self.status = status
    }
}

/// The Keep copies here card in the order every app follows: nil before version 3; Done once
/// nothing is left to keep (nil when no list keeps); then songs found online off, stream only
/// (nil for a clean-only account), nil for an account whose adds are kept as links only, and the
/// keeping stages.
public func keepCard(_ overview: ImportOverview, mode: OutsideMusic, family: ImportFamily?, streams: Bool) -> KeepCard? {
    guard streams, let totals = overview.totals else { return nil }
    let kid = family?.cleanOnly == true
    let title = OctoStrings.t("imports.keep.title")
    let n = { (value: Int) in formatCount(value) }
    let keeping = overview.lists.contains { $0.getMissing }
    guard totals.keepable > 0 || totals.saving > 0 else {
        guard keeping else { return nil }
        let line = totals.noCopy > 0
            ? OctoStrings.t("imports.keep.done", ["onServer": n(totals.onServer), "noCopy": n(totals.noCopy)])
            : OctoStrings.t("imports.keep.done_all", ["onServer": n(totals.onServer)])
        return KeepCard(stage: .done, title: title, lines: [line], buttons: [])
    }
    switch mode {
    case .off:
        return KeepCard(stage: .off, title: title, lines: [OctoStrings.t("imports.keep.outside_off")], buttons: [])
    case .streamOnly:
        guard !kid else { return nil }
        return KeepCard(stage: .streamOnly, title: title, lines: [OctoStrings.t("imports.keep.stream_only")], buttons: [])
    case .streamAndSave, .unreported: break
    }
    guard family?.addToLibrary != .saveOnly else { return nil }
    let owner = family?.ownerName
    if overview.trickle.perHour == 0 || overview.trickle.stage == .off {
        var lines = [kid ? OctoStrings.t("imports.keep.keeping_off_no_web") : OctoStrings.t("imports.keep.keeping_off")]
        if family?.member == true {
            lines.append(owner.map { OctoStrings.t("imports.keep.keeping_off_ask", ["owner": $0]) } ?? OctoStrings.t("imports.keep.keeping_off_ask_unnamed"))
        }
        return KeepCard(stage: .off, title: title, lines: lines, buttons: [])
    }
    let used = formatSize(totals.spaceUsedBytes)
    let limit = formatSize(totals.spaceLimitBytes)
    if totals.saving > 0 {
        let paused = overview.trickle.stage == .paused
        var line = OctoStrings.t("imports.keep.progress", ["saving": n(totals.saving)])
        if !paused, let left = totals.etaHoursLeft {
            line += OctoStrings.t("imports.count.separator") + OctoStrings.t("imports.keep.progress_eta", ["eta": etaWords(left)])
        }
        let done = overview.trickle.done
        let total = done + totals.saving
        let frac = total > 0 ? Double(done) / Double(total) : 0
        let quiet = overview.trickle.stage == .running || overview.trickle.stage == .idle
        let status = quiet ? nil : overview.trickle.title()
        return KeepCard(stage: .progress, title: title, lines: [line],
                        buttons: [paused ? KeepButton(.resume, OctoStrings.t("imports.keep.resume")) : KeepButton(.pause, OctoStrings.t("imports.keep.pause")),
                                  KeepButton(.stop, OctoStrings.t("imports.keep.stop"))],
                        fraction: frac, status: status)
    }
    if totals.spaceFull {
        let line = owner.map { OctoStrings.t("imports.keep.full", ["used": used, "limit": limit, "owner": $0]) }
            ?? OctoStrings.t("imports.keep.full_unnamed", ["used": used, "limit": limit])
        return KeepCard(stage: .full, title: title, lines: [line], buttons: [])
    }
    if let approval = overview.approval, approval.needed {
        let approver = approval.approver
        if let asked = approval.askedUtc {
            let date = epochMs(asked).map { formatDay(Date(timeIntervalSince1970: Double($0) / 1_000)) } ?? asked
            let line = approver.map { OctoStrings.t("imports.keep.asked", ["approver": $0, "date": date]) }
                ?? OctoStrings.t("imports.keep.asked_unnamed", ["date": date])
            return KeepCard(stage: .asked, title: title, lines: [line], buttons: [KeepButton(.stop, OctoStrings.t("imports.keep.stop"))])
        }
        let line = approver.map { OctoStrings.t("imports.keep.approval", ["approver": $0]) } ?? OctoStrings.t("imports.keep.approval_unnamed")
        let ask = approver.map { OctoStrings.t("imports.keep.ask", ["approver": $0]) } ?? OctoStrings.t("imports.keep.ask_unnamed")
        return KeepCard(stage: .approval, title: title, lines: [line], buttons: [KeepButton(.ask, ask)])
    }
    var lines: [String] = []
    if totals.shared {
        lines.append(OctoStrings.t("imports.keep.shared"))
    } else if totals.spaceLimitBytes > 0, let room = totals.roomFor {
        lines.append(OctoStrings.pGrouped("imports.keep.own", count: room, ["used": used, "limit": limit]))
    } else {
        lines.append(OctoStrings.t("imports.keep.own_no_limit"))
    }
    if let hours = totals.etaHoursIfAll {
        lines.append(OctoStrings.pGrouped("imports.keep.eta", count: overview.trickle.perHour, ["eta": etaWords(hours)]))
    }
    return KeepCard(stage: .ready, title: title, lines: lines,
                    buttons: [KeepButton(.keepAll, OctoStrings.pGrouped("imports.keep.keep_all", count: totals.keepable)),
                              KeepButton(.pickLists, OctoStrings.t("imports.keep.pick_lists"))])
}

/// The Play them now card: songs in lists that do not play from the web yet.
public struct WebCard: Sendable, Equatable {
    public var title: String
    public var line: String
    public var button: String
}

/// The Play them now card, or nil: only on version 3, where songs from the web play, for an
/// account they play for, while a list with songs not on this server does not play from the web.
public func webCard(_ overview: ImportOverview, mode: OutsideMusic, family: ImportFamily?, streams: Bool) -> WebCard? {
    guard streams, let totals = overview.totals, mode.showsOutside, family?.cleanOnly != true, totals.waiting > 0,
          overview.lists.contains(where: { !$0.streamWithoutDownloading && !$0.gone && $0.missing > 0 })
    else { return nil }
    return WebCard(title: OctoStrings.pGrouped("imports.web_card.title", count: totals.waiting),
                   line: OctoStrings.t("imports.web_card.line"),
                   button: OctoStrings.t("imports.play_them_now"))
}

/// The result once the server read a file or text.
public struct ImportResult: Sendable, Equatable {
    public var title: String
    public var line: String?
    /// Who approves keeping copies, while that waits.
    public var notice: String?
    /// The biggest list the import made that plays from the web, for Play and Open the list.
    public var playList: ImportListSummary?
}

/// The result card: when the import's lists play from the web, how many songs came and how many
/// are on this server; otherwise the server's own words. Never "ready to play".
public func importResult(_ sent: ImportSent, overview: ImportOverview?, mode: OutsideMusic, family: ImportFamily?, streams: Bool) -> ImportResult {
    let kid = family?.cleanOnly == true
    let lists = (overview?.lists ?? []).filter { sent.listIds.contains($0.id) }
    let playing = lists.filter { $0.playsFromWeb(mode, cleanOnly: kid) }
    let n = { (value: Int) in formatCount(value) }
    var result: ImportResult
    if streams && !playing.isEmpty {
        let total = lists.reduce(0) { $0 + $1.total }
        let onServer = lists.reduce(0) { $0 + $1.onServer }
        let rest = max(0, total - onServer)
        result = ImportResult(title: OctoStrings.pGrouped("imports.result.title", count: total),
                              line: rest > 0 ? OctoStrings.t("imports.result.line", ["a": n(onServer), "b": n(rest)]) : nil)
        result.playList = playing.filter { $0.streamingPlaylistId != nil }.max { $0.total < $1.total }
    } else {
        result = ImportResult(title: sent.words.shown("imports.sent"))
    }
    if let approval = overview?.approval, approval.needed {
        let noWeb = playing.isEmpty
        result.notice = switch (approval.approver, noWeb) {
        case (let approver?, true): OctoStrings.t("imports.keep.sent_no_web", ["approver": approver])
        case (let approver?, false): OctoStrings.t("imports.keep.sent", ["approver": approver])
        case (nil, true): OctoStrings.t("imports.keep.sent_no_web_unnamed")
        case (nil, false): OctoStrings.t("imports.keep.sent_unnamed")
        }
    }
    return result
}

/// The line that stands where the keeping controls are on a server that keeps no copies of songs
/// found online, nil while they show.
public func keepingNote(_ mode: OutsideMusic) -> String? {
    switch mode {
    case .streamOnly: OctoStrings.t("imports.keep.stream_only")
    case .off: OctoStrings.t("imports.off_note")
    case .streamAndSave, .unreported: nil
    }
}

import OctoKit
import SwiftUI

// Taking a member out of the family, leaving it, and the member's Getting started card: the two
// sheets that ask for the name typed before anything goes, and the checklist at the top of Family.

/// Remove a member: what becomes of their own songs, whether their account stays, the username
/// typed to confirm, and the red button. While the server works the sheet stays.
struct RemoveSheetView: View {
    let model: FamilyModel
    let sheet: RemoveSheet
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        let name = sheet.name
        VStack(spacing: 0) {
            SheetHeader(name: name, title: language.t("family.remove.title", ["name": name]), subtitle: roleLabel(name: sheet.member.roleName),
                        clock: false, closeEnabled: !sheet.working, close: model.closeRemove)
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(language.t("family.remove.sub")).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    SheetSection(label: language.t("family.remove.their_songs")) {
                        SoftCard {
                            ForEach(Array(MemberFiles.allCases.enumerated()), id: \.element) { index, choice in
                                if index > 0 { SoftHairline() }
                                filesRow(choice)
                            }
                        }
                    }
                    SoftCard {
                        Button { model.setRemoveKeepAccount(!sheet.keepAccount) } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(language.t("family.remove.keep_account")).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                                    Text(language.t("family.remove.keep_account_help")).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                OctoSwitch(isOn: .constant(sheet.keepAccount)).allowsHitTesting(false).accessibilityHidden(true)
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(sheet.working)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(language.t("family.remove.keep_account"))
                        .accessibilityValue(sheet.keepAccount ? language.t("family.switch.on") : language.t("family.switch.off"))
                        .accessibilityAddTraits(.isToggle)
                    }
                    ConfirmField(username: sheet.member.username, typed: sheet.typed, enabled: !sheet.working, set: model.setRemoveTyped)
                    if let error = sheet.error {
                        SheetProblem(words: error.text(), retry: sheet.retry, again: model.confirmRemove)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 6)
            }
            SoftHairline()
            HStack(spacing: 10) {
                GlazeButton(language.t("family.remove.button", ["name": name]), size: .medium, tint: OctoColor.destructive,
                            enabled: sheet.confirmed && !sheet.working, loading: sheet.working, fillWidth: true, lines: 2,
                            action: model.confirmRemove)
                GlazeButton(language.t("action.cancel"), size: .medium, enabled: !sheet.working, fillWidth: true, lines: 2,
                            action: model.closeRemove)
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
        .interactiveDismissDisabled(sheet.working)
    }

    private func filesRow(_ choice: MemberFiles) -> some View {
        let chosen = sheet.files == choice
        return Button { model.setRemoveFiles(choice) } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(choice.label).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                    Text(choice.line).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if chosen {
                    Image(systemName: "checkmark").font(.system(size: 15, weight: .semibold)).foregroundStyle(OctoColor.textPrimary)
                        .accessibilityHidden(true)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(sheet.working)
        .accessibilityAddTraits(chosen ? [.isSelected, .isButton] : .isButton)
    }
}

/// Leave the family: what goes and what stays, the username typed to confirm, and the red
/// button. While the server works the sheet stays.
struct LeaveSheetView: View {
    let model: FamilyModel
    let sheet: LeaveSheet
    let ownerName: String?
    let username: String
    let downloadsGo: Bool
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        VStack(spacing: 0) {
            SheetHeader(title: language.t("family.ios.leave.title"), subtitle: username, clock: false, closeEnabled: !sheet.working,
                        close: model.closeLeave)
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    SoftCard {
                        VStack(alignment: .leading, spacing: 10) {
                            ForEach(Array(leaveLines(ownerName: ownerName, downloadsGo: downloadsGo).enumerated()), id: \.offset) { _, line in
                                HStack(alignment: .firstTextBaseline, spacing: 10) {
                                    Circle().fill(OctoColor.textMuted).frame(width: 5, height: 5).accessibilityHidden(true)
                                    Text(line).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                        }
                        .padding(14)
                    }
                    ConfirmField(username: username, typed: sheet.typed, enabled: !sheet.working, set: model.setLeaveTyped)
                    if let error = sheet.error {
                        SheetProblem(words: error.text(), retry: sheet.retry, again: model.confirmLeave)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 6)
            }
            SoftHairline()
            HStack(spacing: 10) {
                GlazeButton(language.t("family.section.leave"), size: .medium, tint: OctoColor.destructive,
                            enabled: model.leaveConfirmed && !sheet.working, loading: sheet.working, fillWidth: true, lines: 2,
                            action: model.confirmLeave)
                GlazeButton(language.t("action.cancel"), size: .medium, enabled: !sheet.working, fillWidth: true, lines: 2,
                            action: model.closeLeave)
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
        .interactiveDismissDisabled(sheet.working)
    }
}

/// The username typed to confirm: what to type, over the field.
private struct ConfirmField: View {
    let username: String
    let typed: String
    let enabled: Bool
    let set: (String) -> Void
    @State private var language = LanguageState.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(language.t("family.remove.type_to_confirm", ["username": username])).font(.octoFormName).foregroundStyle(OctoColor.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            GlassInput(username, text: Binding(get: { typed }, set: set))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .disabled(!enabled)
                .accessibilityLabel(language.t("family.remove.type_to_confirm", ["username": username]))
        }
    }
}

/// What the server said no to, in the sheet: with Try again when a second try may work.
private struct SheetProblem: View {
    let words: String
    let retry: Bool
    let again: () -> Void

    var body: some View {
        if retry {
            ProblemCard(words: words, retry: again)
        } else {
            Text(words).font(.octoCaption).foregroundStyle(OctoColor.error).fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// A member's Getting started: the steps with the first one not done carrying its action, or,
/// with only the devices step left, one line with its action and a way to close it for good.
struct GettingStartedCard: View {
    let start: GettingStarted
    let act: (StartItem) -> Void
    let hide: () -> Void
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        Group {
            if start.collapsed {
                HStack(spacing: 12) {
                    Text(start.collapsedLine).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if let action = start.collapsedAction {
                        GlazeButton(action, size: .small, lines: 2) { act(.devices) }
                    }
                    Button(action: hide) {
                        Image(systemName: "xmark").font(.system(size: 14, weight: .semibold)).foregroundStyle(OctoColor.textMuted)
                            .frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(language.t("action.close"))
                }
                .padding(.leading, 14)
                .padding(.trailing, 2)
                .padding(.vertical, 4)
                .background(AccountColor.fill, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(OctoColor.hairline))
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    SoftCard {
                        ForEach(Array(start.steps.enumerated()), id: \.element.item) { index, step in
                            if index > 0 { SoftHairline() }
                            stepRow(step, number: index + 1)
                        }
                    }
                    Button(action: hide) {
                        Text(language.t("family.start.hide"))
                            .font(.octoCaption)
                            .foregroundStyle(OctoColor.textMuted)
                            .padding(.vertical, 6)
                            .padding(.horizontal, 4)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }

    private func stepRow(_ step: StartStep, number: Int) -> some View {
        let current = step.item == start.current
        return HStack(alignment: .top, spacing: 12) {
            Group {
                if step.done {
                    Image(systemName: "checkmark").font(.system(size: 11, weight: .semibold)).foregroundStyle(OctoColor.onAccent)
                        .frame(width: 22, height: 22)
                        .background(OctoColor.accent, in: Circle())
                } else if current {
                    Text("\(number)").font(.system(size: 12, weight: .semibold)).foregroundStyle(OctoColor.textPrimary)
                        .frame(width: 22, height: 22)
                        .overlay(Circle().strokeBorder(OctoColor.accent, lineWidth: 2))
                } else {
                    Text("\(number)").font(.system(size: 12, weight: .semibold)).foregroundStyle(OctoColor.textMuted)
                        .frame(width: 22, height: 22)
                        .overlay(Circle().strokeBorder(OctoColor.textMuted.opacity(0.5), lineWidth: 1.5))
                }
            }
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(step.title).font(current ? Font.octoBody : Font.octoBodySmall)
                    .foregroundStyle(step.done ? OctoColor.textSecondary : OctoColor.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                if current, let line = step.line {
                    Text(line).font(.octoCaption).foregroundStyle(OctoColor.textMuted).fixedSize(horizontal: false, vertical: true)
                }
                if current, let action = step.action {
                    AccentButton(action, size: .small, lines: 2) { act(step.item) }.padding(.top, 4)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(step.done ? .isSelected : [])
    }
}

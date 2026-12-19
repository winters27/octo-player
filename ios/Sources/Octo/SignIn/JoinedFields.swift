import OctoKit
import SwiftUI
import UIKit

// The sign-in page's main fields, joined on one panel of Apple's glass: each row an icon, a small
// name and the words typed in, the row being typed in a step lighter. The page's one main button is
// here too. Their sizes and colors are HorizonScene's.

/// The panel the joined rows sit on.
struct JoinedFields<Rows: View>: View {
    @ViewBuilder let rows: Rows
    @Environment(\.octoPalette) private var palette

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: CGFloat(HorizonForm.panelRadius), style: .continuous)
        let film = palette.glassTinted ? nil : Color(HorizonLook.of(light: palette.light).panelFilm)
        VStack(alignment: .leading, spacing: 0) { rows }
            .frame(maxWidth: .infinity, alignment: .leading)
            .clipShape(shape)
            .octoGlass(shape, film: film)
    }
}

/// The hairline over a joined row, starting under the rows' words.
struct JoinedDivider: View {
    @Environment(\.displayScale) private var scale
    @Environment(\.octoPalette) private var palette
    @ScaledMetric(relativeTo: .body) private var icon = CGFloat(HorizonForm.iconSize)

    var body: some View {
        Rectangle()
            .fill(Color(HorizonLook.of(light: palette.light).divider))
            .frame(height: 1 / scale)
            .padding(.leading, CGFloat(HorizonForm.wordsLeft(icon: Double(icon))))
    }
}

/// What a joined row stands in: its icon at the left, its content, and the room around them.
struct JoinedRow<Content: View, Trailing: View>: View {
    let icon: OctoIcon
    var focused = false
    var edge = CGFloat(HorizonForm.rowPadding)
    var tapped: (() -> Void)?
    @ViewBuilder let content: Content
    @ViewBuilder let trailing: Trailing
    @Environment(\.octoPalette) private var palette
    @Environment(\.motionScale) private var motion
    @ScaledMetric(relativeTo: .body) private var iconSize = CGFloat(HorizonForm.iconSize)

    var body: some View {
        HStack(spacing: 0) {
            IconView(icon, size: min(iconSize, CGFloat(HorizonForm.iconLimit)), color: focused ? OctoColor.textPrimary : OctoColor.textMuted)
                .padding(.trailing, CGFloat(HorizonForm.iconGap))
                .allowsHitTesting(false)
            content.frame(maxWidth: .infinity, alignment: .leading)
            trailing
        }
        .padding(.leading, CGFloat(HorizonForm.rowPadding))
        .padding(.trailing, edge)
        .padding(.vertical, 10)
        .frame(minHeight: CGFloat(HorizonForm.rowHeight))
        .background {
            Rectangle()
                .fill(Color(HorizonLook.of(light: palette.light).focusedRow).opacity(focused ? 1 : 0))
                .animation(.octoTween(OctoDuration.hover, scale: motion), value: focused)
                .contentShape(Rectangle())
                .onTapGesture { tapped?() }
                .accessibilityHidden(true)
        }
    }
}

/// A field of the panel: its icon, its name (with the Optional tag), the words typed in, and a line
/// under them that never moves them as it comes and goes. A tap anywhere on the row starts typing in
/// it. `after` sits at the words' end (the address's scheme); a secret has an eye at the row's end.
/// VoiceOver reads the field by its name, the tag merged in.
struct JoinedFieldRow<After: View>: View {
    let icon: OctoIcon
    let title: String
    let optional: Bool
    let description: String?
    let value: String
    let onChange: (String) -> Void
    let placeholder: String
    let secret: Bool
    let contentType: UITextContentType?
    let keyboardType: UIKeyboardType
    let submitLabel: SubmitLabel
    let capitalization: TextInputAutocapitalization
    let autocorrect: Bool
    let after: After
    let onSubmit: (() -> Void)?
    let focus: FocusState<SignInView.Field?>.Binding
    let field: SignInView.Field
    let readOnly: Bool
    @State private var revealed = false
    @Environment(\.dynamicTypeSize) private var size

    init(icon: OctoIcon, title: String, optional: Bool = false, description: String? = nil, value: String,
         onChange: @escaping (String) -> Void, placeholder: String = "", secret: Bool = false, contentType: UITextContentType? = nil,
         keyboardType: UIKeyboardType = .default, submitLabel: SubmitLabel = .done,
         capitalization: TextInputAutocapitalization = .never, autocorrect: Bool = false,
         @ViewBuilder after: () -> After, onSubmit: (() -> Void)? = nil,
         focus: FocusState<SignInView.Field?>.Binding, field: SignInView.Field, readOnly: Bool = false) {
        self.icon = icon
        self.title = title
        self.optional = optional
        self.description = description
        self.value = value
        self.onChange = onChange
        self.placeholder = placeholder
        self.secret = secret
        self.contentType = contentType
        self.keyboardType = keyboardType
        self.submitLabel = submitLabel
        self.capitalization = capitalization
        self.autocorrect = autocorrect
        self.after = after()
        self.onSubmit = onSubmit
        self.focus = focus
        self.field = field
        self.readOnly = readOnly
    }

    var body: some View {
        JoinedRow(icon: icon, focused: focus.wrappedValue == field, edge: secret ? eyeEdge : CGFloat(HorizonForm.rowPadding),
                  tapped: readOnly ? nil : { focus.wrappedValue = field }) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(title)
                        .font(.octoJoinedLabel)
                        .foregroundStyle(OctoColor.textMuted)
                        .fixedSize(horizontal: false, vertical: true)
                    if optional { OptionalTag() }
                }
                .accessibilityHidden(true)
                .allowsHitTesting(false)
                entryLayout {
                    if secret {
                        SecretField(label: name, value: value, onChange: onChange, placeholder: placeholder, revealed: revealed,
                                    contentType: contentType, submitLabel: submitLabel, onSubmit: onSubmit, focus: focus, field: field,
                                    font: .octoJoinedValue)
                    } else {
                        PlainEntry(label: name, value: value, onChange: onChange, placeholder: placeholder, contentType: contentType,
                                   keyboardType: keyboardType, submitLabel: submitLabel, capitalization: capitalization,
                                   autocorrect: autocorrect, onSubmit: onSubmit, focus: focus, field: field, readOnly: readOnly,
                                   font: .octoJoinedValue)
                    }
                    after
                }
                if let description {
                    Text(description)
                        .font(.octoFormDescription)
                        .foregroundStyle(OctoColor.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .allowsHitTesting(false)
                }
            }
        } trailing: {
            if secret { eye }
        }
    }

    /// What comes after the words sits at their end, or under them at the accessibility sizes, where it
    /// would leave them no room.
    private var entryLayout: AnyLayout {
        size.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 0))
    }

    private var eye: some View {
        Button { revealed.toggle() } label: {
            IconView(revealed ? .hidden : .visible, size: CGFloat(HorizonForm.iconSize), color: OctoColor.textMuted)
                .frame(width: CGFloat(HorizonForm.touch), height: CGFloat(HorizonForm.touch))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(revealed ? OctoStrings.t("signin.secret.hide") : OctoStrings.t("signin.secret.show"))
    }

    /// The eye's touch area reaches past its icon, so the icon itself ends on the rows' own edge.
    private var eyeEdge: CGFloat {
        CGFloat(HorizonForm.rowPadding - (HorizonForm.touch - HorizonForm.iconSize) / 2)
    }

    /// The field's name as VoiceOver reads it, the tag merged in.
    private var name: String { optional ? SignInWords.optionalName(title) : title }
}

extension JoinedFieldRow where After == EmptyView {
    init(icon: OctoIcon, title: String, optional: Bool = false, description: String? = nil, value: String,
         onChange: @escaping (String) -> Void, placeholder: String = "", secret: Bool = false, contentType: UITextContentType? = nil,
         keyboardType: UIKeyboardType = .default, submitLabel: SubmitLabel = .done,
         capitalization: TextInputAutocapitalization = .never, autocorrect: Bool = false, onSubmit: (() -> Void)? = nil,
         focus: FocusState<SignInView.Field?>.Binding, field: SignInView.Field, readOnly: Bool = false) {
        self.init(icon: icon, title: title, optional: optional, description: description, value: value, onChange: onChange,
                  placeholder: placeholder, secret: secret, contentType: contentType, keyboardType: keyboardType,
                  submitLabel: submitLabel, capitalization: capitalization, autocorrect: autocorrect, after: { EmptyView() },
                  onSubmit: onSubmit, focus: focus, field: field, readOnly: readOnly)
    }
}

/// The sign-in page's one main button: full width, white on a dark theme and deep ink on a light one,
/// an arrow after its words. Off and loading read as `AccentButton`'s do: half strength, and a
/// spinner in the words' place.
struct SignInButton: View {
    let text: String
    var enabled = true
    var loading = false
    let action: () -> Void
    @Environment(\.octoPalette) private var palette
    @ScaledMetric(relativeTo: .body) private var arrow: CGFloat = 19

    init(_ text: String, enabled: Bool = true, loading: Bool = false, action: @escaping () -> Void) {
        self.text = text
        self.enabled = enabled
        self.loading = loading
        self.action = action
    }

    var body: some View {
        let look = HorizonLook.of(light: palette.light)
        let ink = Color(look.buttonInk)
        Button(action: action) {
            ZStack {
                HStack(spacing: 9) {
                    Text(text).font(.octoSignInButton).multilineTextAlignment(.center)
                    IconView(.forward, size: arrow, color: ink)
                }
                .foregroundStyle(ink)
                .opacity(loading ? 0 : 1)
                if loading { Spinner(size: 20, color: ink) }
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: CGFloat(HorizonForm.buttonHeight))
            .background {
                Capsule().fill(LinearGradient(colors: [Color(look.buttonTop), Color(look.buttonBottom)], startPoint: .top, endPoint: .bottom))
            }
            .background {
                Capsule().inset(by: 12)
                    .fill(Color(look.buttonShadow))
                    .blur(radius: 14)
                    .offset(y: 15)
                    .opacity(enabled ? 1 : 0)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(PressScale())
        .opacity(enabled ? 1 : OctoInkColor.disabled)
        .disabled(!enabled || loading)
    }
}

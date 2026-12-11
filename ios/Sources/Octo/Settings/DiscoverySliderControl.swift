import OctoKit
import SwiftUI

/// Continuous 0% to 100% radio discovery slider (5% snaps) paired with 4 quick-mode pills
/// (`Library 0%`, `Balanced 50%`, `Discovery 75%`, `All New 100%`) and a 2-line reserved
/// plain-English ratio description so the layout never jumps as the thumb moves.
struct DiscoverySliderControl: View {
    let title: String
    let percent: Int
    var enabled: Bool = true
    var helperOverride: String? = nil
    var onCommit: (Int) -> Void

    @State private var previewPercent: Int?
    @Environment(\.octoPalette) private var palette

    private var shownPercent: Int {
        enabled ? (previewPercent ?? clampDiscoveryPercent(percent)) : 0
    }

    private var selectedMode: RadioDiscoveryMode? {
        RadioDiscoveryMode.matching(shownPercent)
    }

    var body: some View {
        let accent = palette.color(.accent)
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(title)
                    .font(.octoBody)
                    .foregroundStyle(palette.color(enabled ? .textPrimary : .textMuted))
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text("\(shownPercent)%")
                    .font(.octoBodySmall.monospacedDigit())
                    .foregroundStyle(enabled ? accent : palette.color(.textMuted))
                    .fixedSize()
            }

            JewelSlider(
                fraction: Double(shownPercent) / 100.0,
                label: title,
                valueText: "\(shownPercent)%, \(discoveryRatioCopy(shownPercent))",
                step: 0.05,
                onSeek: { frac in
                    guard enabled else { return }
                    previewPercent = snapDiscoveryPercent(Int((frac * 100.0).rounded()))
                },
                onCommit: { frac in
                    guard enabled else { return }
                    let snapped = snapDiscoveryPercent(Int((frac * 100.0).rounded()))
                    previewPercent = nil
                    onCommit(snapped)
                },
                onCancel: {
                    previewPercent = nil
                }
            )
            .disabled(!enabled)
            .opacity(enabled ? 1 : 0.45)

            HStack(spacing: 6) {
                ForEach(RadioDiscoveryMode.allCases, id: \.self) { mode in
                    let active = enabled && selectedMode == mode
                    Button {
                        guard enabled else { return }
                        previewPercent = nil
                        onCommit(mode.percent)
                    } label: {
                        Text(mode.label)
                            .font(.octoCaption)
                            .fontWeight(active ? .semibold : .regular)
                            .foregroundStyle(active ? palette.color(.onAccentFill) : palette.color(enabled ? .textSecondary : .textMuted))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 7)
                            .padding(.horizontal, 6)
                            .background(
                                Capsule().fill(active ? palette.color(.accentFill) : palette.color(.textPrimary).opacity(0.08))
                            )
                    }
                    .buttonStyle(.plain)
                    .disabled(!enabled)
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }

            Text(helperOverride ?? discoveryRatioCopy(shownPercent))
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textMuted)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 32, alignment: .topLeading)
        }
        .onChange(of: percent) { _, _ in
            if previewPercent != nil && !enabled { previewPercent = nil }
        }
    }
}

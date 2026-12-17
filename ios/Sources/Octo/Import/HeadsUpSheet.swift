import OctoKit
import SwiftUI

/// The heads-up a service's tile opens before anything leaves the app: the service's mark and
/// where TuneMyMusic goes, the four numbered steps, what to bring back and how, then Open
/// TuneMyMusic and Not now, always in view under the scrolling steps at every text size.
struct HeadsUpSheet: View {
    let guide: ImportGuide
    let open: () -> Void
    let notNow: () -> Void
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 12) {
                    if BrandMarkView.has(guide.serviceId) { BrandMarkView(guide.serviceId, size: 32) }
                    Text(guide.title)
                        .font(.octoHeadline)
                        .foregroundStyle(OctoColor.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                }
                Text(guide.line)
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                VStack(alignment: .leading, spacing: 14) {
                    ForEach(Array(guide.steps.enumerated()), id: \.offset) { index, step in
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            Text(formatCount(index + 1))
                                .font(.octoLabel)
                                .monospacedDigit()
                                .foregroundStyle(OctoColor.accent)
                                .frame(minWidth: 16, alignment: .leading)
                            Text(step)
                                .font(.octoBody)
                                .foregroundStyle(OctoColor.textPrimary)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .raisedPanel()
                Text(guide.back)
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, 20)
            .padding(.top, 24)
            .padding(.bottom, 12)
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 8) {
                AccentButton(guide.open, size: .medium, bright: true, fillWidth: true, lines: 2, action: open)
                GlazeButton(guide.notNow, size: .medium, fillWidth: true, lines: 2, action: notNow)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 12)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}

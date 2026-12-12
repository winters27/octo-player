import OctoKit
import SwiftUI

/// Live radio discovery sheet opened from Now Playing's radio pill or QueueSheet's Radio Mix bar.
/// Adjusts only the active radio session (never overwriting Settings silently), shows any honest
/// shortfall notice, and offers a 1-tap "Save as default" action when the session differs from
/// the listener's global Settings default.
struct RadioMixSheet: View {
    @Environment(Player.self) private var player
    @Environment(\.dismiss) private var dismiss
    @State private var settings = AppSettings.shared

    var body: some View {
        let prefs = settings.player
        let session = player.activeRadio
        let activePercent = player.activeRadioEffectivePercent ?? prefs.radioDiscoveryPercent
        let lock = discoveryHelperCause(player.session.outsideMusic, choice: prefs.libraryOnlyChoice)
        let locked = lock != nil
        let differsFromDefault = !locked && session != nil && activePercent != prefs.radioDiscoveryPercent

        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(session?.sourceName ?? "Radio mix")
                        .font(.octoSection)
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    Text("This radio: \(activePercent)%")
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textMuted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if player.retuningRadio {
                    ProgressView()
                        .tint(.white)
                        .scaleEffect(0.85)
                }
            }

            DiscoverySliderControl(
                title: "Discovery",
                percent: activePercent,
                enabled: !locked,
                helperOverride: discoveryLockLine(lock)
            ) { newPercent in
                player.retuneActiveRadio(to: newPercent)
            }

            if let notice = session?.shownNotice {
                Text(notice)
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textSecondary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(.white.opacity(0.08)))
            }

            if differsFromDefault {
                Button {
                    player.saveActiveRadioAsDefault()
                } label: {
                    Text("Save as default (\(activePercent)%)")
                        .font(.octoBodySmall.weight(.semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .octoGlass(Capsule(), interactive: true)
                }
                .buttonStyle(PressScale())
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 24)
        .padding(.bottom, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .onChange(of: player.activeRadio == nil) { _, ended in
            if ended { dismiss() }
        }
    }
}

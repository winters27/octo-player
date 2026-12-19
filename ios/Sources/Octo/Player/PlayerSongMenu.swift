import AVKit
import OctoKit
import SwiftUI
import UIKit

/// What the player's More menu adds to the song's own menu: where the music plays (AirPlay) and
/// how it sounds, each with its state under it.
struct PlayerMenuExtras: View {
    let airPlay: AirPlayTrigger
    /// Opens Devices & AirPlay, on a server with Octo Connect.
    var openDevices: (() -> Void)?
    /// Closes the player, then opens a page.
    let leave: (Route) -> Void
    @Environment(SoundStore.self) private var sound
    @Environment(ConnectBridge.self) private var connect
    @State private var route = AudioRoute()

    var body: some View {
        if let openDevices, connect.state.supported {
            let words = OctoStrings.shared.forLocale(LanguageState.shared.locale)
            let view = connect.state.view
            let activeOther = view.active.flatMap { $0.deviceId != view.selfDeviceId && $0.online && $0.playing ? $0 : nil }
            let elsewhere = (activeOther ?? view.others.first(where: { $0.online && $0.playing }))?.name
            Button(action: openDevices) {
                Label {
                    Text(words.get("connect.devices"))
                    Text(elsewhere.map { words.get("connect.playing_on", ["device": $0]) } ?? words.get("connect.ready_here"))
                } icon: { Image(systemName: OctoIcon.castConnected.symbol) }
            }
        }
        Button { airPlay.open() } label: {
            Label {
                Text("AirPlay")
                Text(route.elsewhere.map { "Playing on \($0)" } ?? "Playing on this iPhone")
            } icon: { Image(systemName: OctoIcon.cast.symbol) }
        }
        Button { leave(.sound) } label: {
            Label {
                Text("Sound")
                Text(sound.current.eqEnabled ? "Equalizer on" : "Equalizer off")
            } icon: { Image(systemName: OctoIcon.sound.symbol) }
        }
    }
}

/// Opens the system's list of AirPlay speakers, TVs and headphones from anywhere, through a
/// shared route picker attached after the player's opening frame settles (or on demand if tapped earlier).
@MainActor
final class AirPlayTrigger {
    fileprivate weak var host: UIView?

    func open() {
        let picker = HiddenRoutePicker.ensurePicker(in: host)
        picker.subviews.compactMap { $0 as? UIButton }.first?.sendActions(for: .touchUpInside)
    }
}

/// Hosts one reusable `AVRoutePickerView` invisibly, deferring its first-ever allocation past the
/// player's opening animation frame.
struct HiddenRoutePicker: UIViewRepresentable {
    @MainActor private static var pooledPicker: AVRoutePickerView?

    let trigger: AirPlayTrigger

    func makeUIView(context: Context) -> PickerHost {
        let view = PickerHost()
        view.isUserInteractionEnabled = false
        view.backgroundColor = .clear
        trigger.host = view
        return view
    }

    func updateUIView(_ view: PickerHost, context: Context) {
        trigger.host = view
        view.scheduleAttach()
    }

    static func dismantleUIView(_ view: PickerHost, coordinator: ()) {
        view.detach()
    }

    @MainActor
    fileprivate static func ensurePicker(in container: UIView?) -> AVRoutePickerView {
        let picker: AVRoutePickerView
        if let pooledPicker {
            picker = pooledPicker
        } else {
            let created = AVRoutePickerView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
            created.prioritizesVideoDevices = false
            created.delegate = RouteChoice.shared
            created.alpha = 0.011
            created.isUserInteractionEnabled = false
            pooledPicker = created
            picker = created
        }
        let target: UIView? = (container?.window != nil ? container : nil)
            ?? UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first?.windows.first { $0.isKeyWindow }
        if let target, picker.superview !== target {
            picker.frame = CGRect(x: 0, y: 0, width: 1, height: 1)
            target.addSubview(picker)
            picker.layoutIfNeeded()
        }
        return picker
    }

    final class PickerHost: UIView {
        private var attachTask: Task<Void, Never>?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window != nil {
                scheduleAttach()
            } else {
                detach()
            }
        }

        func scheduleAttach() {
            guard window != nil else { return }
            if let pooled = HiddenRoutePicker.pooledPicker {
                if pooled.superview !== self {
                    _ = HiddenRoutePicker.ensurePicker(in: self)
                }
                return
            }
            guard attachTask == nil else { return }
            attachTask = Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(350))
                guard let self else { return }
                self.attachTask = nil
                guard !Task.isCancelled, self.window != nil else { return }
                _ = HiddenRoutePicker.ensurePicker(in: self)
            }
        }

        func detach() {
            attachTask?.cancel()
            attachTask = nil
            if let pooled = HiddenRoutePicker.pooledPicker, pooled.superview === self {
                pooled.removeFromSuperview()
            }
        }
    }
}

/// The rating under the song's title: one small star a point, nothing when unrated.
struct RatingStars: View {
    let rating: Int

    var body: some View {
        if rating > 0 {
            HStack(spacing: 2) {
                ForEach(0..<min(rating, 5), id: \.self) { _ in
                    IconView(.starFilled, size: 12, color: OctoColor.textMuted)
                }
            }
            .accessibilityElement()
            .accessibilityLabel(rating == 1 ? "Rated 1 star" : "Rated \(rating) stars")
        }
    }
}

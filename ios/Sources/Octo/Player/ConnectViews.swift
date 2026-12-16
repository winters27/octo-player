// Octo Connect on screen: the Devices pill in the full player, the Devices & AirPlay sheet with
// its four states, the strip above the bar while another device is controlled, and the small and
// full player for that device. Device names wrap; nothing here is cut short.
import OctoKit
import SwiftUI

private func platformIcon(_ platform: String) -> OctoIcon {
    switch platform {
    case "ios", "android": .phone
    case "web": .globe
    default: .computer
    }
}

/// "This device", or the device being controlled, above the switches; it opens Devices & AirPlay.
/// Hidden on a server without Octo Connect.
struct DevicesPill: View {
    let ink: Color
    let open: () -> Void
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared

    var body: some View {
        if connect.state.supported {
            let words = OctoStrings.shared.forLocale(language.locale)
            let controlled = connect.shown?.device
            Button(action: open) {
                HStack(spacing: 5) {
                    Image(systemName: (controlled == nil ? OctoIcon.cast : OctoIcon.castConnected).symbol)
                        .font(.system(size: 11, weight: .semibold))
                    Text(controlled?.name ?? words.get("connect.this_device"))
                        .font(.octoCaption.weight(.semibold))
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .foregroundStyle(ink)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .octoGlass(Capsule(), film: .clear, interactive: true)
            }
            .buttonStyle(PressScale())
            .accessibilityLabel(words.get("connect.devices"))
            .accessibilityValue(controlled.map { words.get("connect.controlling_device", ["device": $0.name]) } ?? words.get("connect.this_device"))
        }
    }
}

/// Octo devices above this phone's AirPlay outputs. The Octo part shows one of four states: the
/// devices, no other device, offline, or Remote control off; a server without Octo Connect shows
/// only AirPlay.
struct DevicesSheet: View {
    @Environment(ConnectBridge.self) private var connect
    @Environment(\.dismiss) private var dismiss
    @State private var language = LanguageState.shared
    @State private var airPlay = AirPlayTrigger()
    @State private var route = AudioRoute()

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(words.get("connect.devices"))
                        .font(.octoSection)
                        .foregroundStyle(OctoColor.textPrimary)
                    Text(statusLine(words))
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if connect.state.supported {
                    section(words.get("connect.octo_devices")) { octoDevices(words) }
                }
                section("AirPlay") {
                    Button { airPlay.open() } label: {
                        row(icon: .cast, name: "AirPlay", detail: route.elsewhere.map { words.get("connect.playing_on", ["device": $0]) }
                                ?? words.get("connect.playing_on_this_iphone"),
                            badge: nil)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.white.opacity(0.06)))
                    }
                    .buttonStyle(PressScale())
                }
            }
            .padding(20)
        }
        .background(HiddenRoutePicker(trigger: airPlay).frame(width: 1, height: 1).accessibilityHidden(true))
    }

    private func statusLine(_ words: OctoCatalog) -> String {
        let view = connect.state.view
        if let active = view.active, active.deviceId != view.selfDeviceId, active.playing {
            return words.get("connect.playing_on", ["device": active.name])
        }
        return words.get("connect.ready_here")
    }

    @ViewBuilder
    private func octoDevices(_ words: OctoCatalog) -> some View {
        switch connect.state.listState {
        case .disabled:
            notice(words.get("connect.off_title"), words.get("connect.off_detail"), action: words.get("connect.turn_on")) {
                AppSettings.shared.setRemoteControl(true)
            }
        case .offline(let connecting, let reason):
            if reason == .signedOut {
                notice(words.get("connect.signed_out_title"), words.get("connect.signed_out_detail"))
            } else if reason == .revoked {
                notice(words.get("connect.removed_title"), words.get("connect.removed_detail"))
            } else if connecting {
                notice(words.get("connect.connecting_title"), words.get("connect.connecting_detail"))
            } else {
                notice(words.get("connect.offline_title"), words.get("connect.offline_detail"), action: words.get("connect.retry")) {
                    connect.state.reconnect()
                }
            }
        case .devices(let me, let others, _):
            VStack(spacing: 8) {
                if let me { deviceRow(me, words: words, isMe: true) }
                if others.isEmpty {
                    Text(words.get("connect.alone"))
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 4)
                }
                ForEach(others) { deviceRow($0, words: words, isMe: false) }
                if connect.state.target != nil {
                    Button { connect.state.stopControlling() } label: {
                        Text(words.get("connect.stop_controlling"))
                            .font(.octoBodySmall.weight(.semibold))
                            .foregroundStyle(OctoColor.textPrimary)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .octoGlass(Capsule(), interactive: true)
                    }
                    .buttonStyle(PressScale())
                }
            }
        }
    }

    @ViewBuilder
    private func deviceRow(_ device: ConnectDevice, words: OctoCatalog, isMe: Bool) -> some View {
        let choice = connect.state.choice(for: device)
        let action: String? = switch choice.hint {
        case .control: words.get("connect.control")
        case .moveHere: words.get("connect.move_here")
        case .moveTo: words.get("connect.move_to", ["device": device.name])
        case .none, .controlling, .playingHere: nil
        }
        let status: String? = switch choice.hint {
        case .controlling: words.get("connect.controlling")
        case .playingHere: words.get("connect.playing_here")
        case .none, .control, .moveHere, .moveTo: nil
        }
        let face = row(icon: platformIcon(device.platform), name: device.name, detail: ConnectWords.subtitle(words, device), status: status,
                       action: action, badge: isMe ? words.get("connect.this_device") : nil, lit: choice.hint == .controlling,
                       playing: device.online && device.playing, busy: connect.state.moving == device.name)
        if choice.tap == .choose {
            VStack(alignment: .leading, spacing: 0) {
                face
                HStack(spacing: 8) {
                    Button { connect.state.control(device.deviceId); dismiss() } label: { chip(words.get("connect.control"), strong: true) }
                        .buttonStyle(PressScale())
                    Button { connect.state.moveTo(device.deviceId); dismiss() } label: { chip(words.get("connect.move_there"), strong: false) }
                        .buttonStyle(PressScale())
                }
                .padding(.leading, 52)
                .padding(.bottom, 12)
            }
            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.white.opacity(0.06)))
        } else {
            Button {
                switch choice.tap {
                case .none, .choose: return
                case .control: connect.state.control(device.deviceId)
                case .moveThere: connect.state.moveTo(device.deviceId)
                case .moveHere: connect.state.moveHere()
                }
                dismiss()
            } label: {
                face.background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.white.opacity(0.06)))
            }
            .buttonStyle(PressScale())
            .disabled(choice.tap == .none)
            .opacity(device.online || isMe ? 1 : 0.6)
        }
    }

    private func chip(_ words: String, strong: Bool) -> some View {
        Text(words)
            .font(.octoCaption.weight(.semibold))
            .foregroundStyle(strong ? OctoColor.textPrimary : OctoColor.textSecondary)
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Capsule().fill(.white.opacity(strong ? 0.14 : 0.07)))
    }

    private func row(icon: OctoIcon, name: String, detail: String, status: String? = nil, action: String? = nil, badge: String?,
                     lit: Bool = false, playing: Bool = false, busy: Bool = false) -> some View {
        HStack(alignment: .top, spacing: 12) {
            IconView(icon, size: 20, color: lit || playing ? OctoColor.accent : OctoColor.textPrimary)
                .frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(name)
                        .font(.octoBodySmall.weight(.semibold))
                        .foregroundStyle(OctoColor.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    if let badge {
                        Text(badge)
                            .font(.octo(11, .semibold, .caption2))
                            .foregroundStyle(OctoColor.textSecondary)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 1)
                            .background(Capsule().fill(.white.opacity(0.10)))
                    }
                }
                Text(detail)
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                if let status {
                    Text(status)
                        .font(.octoCaption.weight(.semibold))
                        .foregroundStyle(lit ? OctoColor.accent : OctoColor.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let action {
                    chip(action, strong: true)
                        .padding(.top, 6)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if busy {
                ProgressView().tint(.white)
                    .frame(width: 28, height: 28)
            } else if playing {
                IconView(.check, size: 16, color: OctoColor.accent)
                    .frame(width: 28, height: 28)
            }
        }
        .padding(12)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private func section<Content: View>(_ title: String, @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.octoCaption.weight(.semibold))
                .foregroundStyle(OctoColor.textSecondary)
                .accessibilityAddTraits(.isHeader)
            content()
        }
    }

    private func notice(_ title: String, _ detail: String, action: String? = nil, perform: (() -> Void)? = nil) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.octoBodySmall.weight(.semibold))
                .foregroundStyle(OctoColor.textPrimary)
            Text(detail)
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            if let action, let perform {
                Button(action: perform) {
                    Text(action)
                        .font(.octoBodySmall.weight(.semibold))
                        .foregroundStyle(OctoColor.textPrimary)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .octoGlass(Capsule(), interactive: true)
                }
                .buttonStyle(PressScale())
                .padding(.top, 4)
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.white.opacity(0.06)))
    }
}

/// While another device is controlled: its name above the bar, collapsed or not, with Move
/// playback here and Stop controlling.
struct ControllingStrip: View {
    let remote: RemotePlayback
    let openDevices: () -> Void
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) {
                heading(words, wraps: false)
                moveHere(words)
                close(words)
            }
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 6) {
                    heading(words, wraps: true)
                    moveHere(words).padding(.leading, 23)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                close(words)
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .padding(.vertical, 6)
        .octoGlass(RoundedRectangle(cornerRadius: 20, style: .continuous), interactive: true)
    }

    private func heading(_ words: OctoCatalog, wraps: Bool) -> some View {
        Button(action: openDevices) {
            HStack(alignment: .top, spacing: 8) {
                IconView(.castConnected, size: 15, color: OctoColor.accent)
                Text(words.get(remote.reconnecting ? "connect.controlling_reconnecting" : "connect.controlling_device", ["device": remote.device.name]))
                    .font(.octoCaption.weight(.semibold))
                    .foregroundStyle(OctoColor.textPrimary)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: !wraps, vertical: true)
            }
            .frame(maxWidth: wraps ? .infinity : nil, alignment: .leading)
        }
        .buttonStyle(NoHighlight())
    }

    private func moveHere(_ words: OctoCatalog) -> some View {
        Button { connect.state.moveHere() } label: {
            Text(words.get("connect.move_here"))
                .font(.octoCaption.weight(.semibold))
                .foregroundStyle(OctoColor.textPrimary)
                .fixedSize()
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(Capsule().fill(.white.opacity(0.12)))
        }
        .buttonStyle(PressScale())
    }

    private func close(_ words: OctoCatalog) -> some View {
        Button { connect.state.stopControlling() } label: {
            IconView(.close, size: 13, color: OctoColor.textSecondary)
                .frame(width: 28, height: 28)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressScale())
        .accessibilityLabel(words.get("connect.stop_controlling"))
        .help(words.get("connect.stop_controlling"))
    }
}

/// The small player while another device is controlled: its song, and Previous, Play or Pause
/// and Next acting there.
struct RemoteMiniPill: View {
    let remote: RemotePlayback
    let open: () -> Void
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        let device = remote.device
        let current = device.current
        let live = current?.kind == ConnectTrackKind.radio
        let title = live ? (current?.stationName ?? current?.title ?? "") : (current?.title ?? words.get("connect.idle"))
        let prefix = words.get("connect.controlling_device", ["device": device.name]) + ". "
        HStack(spacing: 0) {
            Cover(id: current?.coverArtId, size: 36, radius: 18)
                .frame(width: MiniPillInsets.coverFrame, height: MiniPillInsets.coverFrame)
                .overlay(alignment: .bottomTrailing) {
                    IconView(.castConnected, size: 9, color: .white)
                        .frame(width: 15, height: 15)
                        .background(Circle().fill(Color.black.opacity(0.72)))
                }
            VStack(alignment: .leading, spacing: 0) {
                Text(title)
                    .font(.octoLabel)
                    .foregroundStyle(OctoColor.textPrimary)
                    .lineLimit(1)
                Text(device.name)
                    .font(.octo(11, .regular, .caption1))
                    .foregroundStyle(OctoColor.accent)
                    .lineLimit(1)
            }
            .padding(.horizontal, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityLabel(prefix + title)
            if !live {
                transport(.previous, "Previous") { connect.state.previous() }
            }
            transport(device.playing ? (live ? .stop : .pause) : .play, device.playing ? (live ? "Stop" : "Pause") : "Play", prefix: prefix) {
                connect.state.togglePlay()
            }
            if !live {
                transport(.next, "Next") { connect.state.next() }
            }
        }
        .padding(.leading, MiniPillInsets.leading)
        .padding(.trailing, MiniPillInsets.trailing)
        .contentShape(Capsule())
        .onTapGesture(perform: open)
        .accessibilityAction(named: "Open player", open)
    }

    private func transport(_ icon: OctoIcon, _ label: String, prefix: String = "", action: @escaping () -> Void) -> some View {
        Button(action: action) {
            IconView(icon, size: 20, color: OctoColor.textPrimary)
                .frame(width: 40, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(NoHighlight())
        .accessibilityLabel(prefix + label)
    }
}

/// The full player while another device is controlled: that device's song, place, transport,
/// volume, shuffle and repeat, and Devices. Pull down to close it, as the player closes.
struct RemotePlayerView: View {
    let dismiss: () -> Void
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared
    @State private var showsDevices = false
    @State private var scrub: Double?
    @State private var pull: CGFloat = 0

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        let ink = Color.white
        let muted = Color.white.opacity(0.72)
        GeometryReader { box in
            if let remote = connect.shown {
                let device = remote.device
                let current = device.current
                let live = current?.kind == ConnectTrackKind.radio
                let side = min(box.size.width - 48, box.size.height * 0.42)
                VStack(spacing: 0) {
                    Text(words.get("connect.playing_on", ["device": device.name]))
                        .font(.octoCaption.weight(.semibold))
                        .foregroundStyle(muted)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 12)
                    Spacer(minLength: 12)
                    Cover(id: current?.coverArtId, size: side, radius: 16)
                        .frame(width: side, height: side)
                        .accessibilityHidden(true)
                    Spacer(minLength: 16)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(live ? (current?.stationName ?? current?.title ?? "") : (current?.title ?? words.get("connect.idle")))
                            .font(.octo(22, .bold, .title2))
                            .foregroundStyle(ink)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(live ? (current?.title ?? "") : (current?.artist ?? ""))
                            .font(.octoBodySmall)
                            .foregroundStyle(muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel(words.get("connect.controlling_device", ["device": device.name]) + ". "
                                        + [current?.title, current?.artist].compactMap { $0 }.joined(separator: ", "))
                    if !live { progress(remote, ink: ink, muted: muted) }
                    transport(device, live: live, ink: ink)
                        .padding(.top, 14)
                    PlayerVolume(ink: ink, muted: muted)
                        .padding(.top, 10)
                    DevicesPill(ink: ink) { showsDevices = true }
                        .padding(.top, 18)
                    if !live {
                        HStack(spacing: 20) {
                            PlayerSwitch(icon: .shuffle, label: "Shuffle", lit: device.shuffle, ink: ink) { connect.state.setShuffle(!device.shuffle) }
                            PlayerSwitch(icon: device.repeatMode == ConnectRepeat.one ? .repeatOne : .repeatAll, label: "Repeat",
                                         lit: device.repeatMode != ConnectRepeat.off, ink: ink) { connect.state.cycleRepeat() }
                        }
                        .padding(.top, 8)
                    }
                    Spacer(minLength: 12)
                }
                .padding(.horizontal, 24)
                .frame(width: box.size.width, height: box.size.height)
            }
        }
        .background { Rectangle().fill(OctoColor.background).ignoresSafeArea() }
        .offset(y: max(0, pull))
        .gesture(DragGesture(minimumDistance: 12).onChanged { pull = $0.translation.height }.onEnded { drag in
            if drag.translation.height > 120 || drag.predictedEndTranslation.height > 260 { dismiss() }
            withAnimation(.octoSpring(0.8, 400)) { pull = 0 }
        })
        .accessibilityAction(.escape, dismiss)
        .sheet(isPresented: $showsDevices) {
            DevicesSheet()
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    private func progress(_ remote: RemotePlayback, ink: Color, muted: Color) -> some View {
        let place = RemoteProgress(lengthMs: remote.device.current?.durationMs, positionMs: remote.positionMs)
        return VStack(spacing: 4) {
            OctoSlider(value: scrub ?? place.fraction, onChange: { scrub = place.seekable ? $0 : nil }, color: ink.opacity(0.85),
                       trackColor: ink.opacity(0.24))
                .simultaneousGesture(DragGesture(minimumDistance: 0).onEnded { _ in
                    if let target = scrub.flatMap(place.seekTarget) { connect.state.seek(toMs: target) }
                    scrub = nil
                })
                .disabled(!place.seekable)
                .accessibilityLabel("Position")
            HStack {
                Text(clock(place.elapsedMs(scrubbing: scrub))).monospacedDigit()
                Spacer()
                if let total = place.totalMs { Text(clock(total)).monospacedDigit() }
            }
            .font(.octo(11, .regular, .caption1))
            .foregroundStyle(muted)
        }
        .padding(.top, 14)
    }

    private func transport(_ device: ConnectDevice, live: Bool, ink: Color) -> some View {
        HStack(spacing: 44) {
            if !live {
                bigButton(.previous, "Previous", size: 30, ink: ink) { connect.state.previous() }
            }
            bigButton(device.playing ? (live ? .stop : .pause) : .play, device.playing ? (live ? "Stop" : "Pause") : "Play", size: 44,
                      ink: ink) { connect.state.togglePlay() }
            if !live {
                bigButton(.next, "Next", size: 30, ink: ink) { connect.state.next() }
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func bigButton(_ icon: OctoIcon, _ label: String, size: CGFloat, ink: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            IconView(icon, size: size, color: ink)
                .frame(width: size + 24, height: size + 24)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressScale())
        .accessibilityLabel(label)
    }

    private func clock(_ ms: Int64) -> String {
        let seconds = max(0, Int(ms / 1_000))
        return String(format: "%d:%02d", seconds / 60, seconds % 60)
    }
}

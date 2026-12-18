// Octo Connect on screen: the Devices pill in the full player and the Devices button on the
// tabs, the Devices & AirPlay sheet with its four states and the Earlier places, the strip above
// the bar that says where the music is or was with one tap to take it, the strip while another
// device is controlled, and the small and full player for that device. Device names and song
// titles wrap; nothing here is cut short.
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
    @State private var settings = AppSettings.shared
    @State private var language = LanguageState.shared

    var body: some View {
        if connect.state.supported {
            let words = OctoStrings.shared.forLocale(language.locale)
            let controlled = connect.shown?.device
            let separateOn = settings.player.remoteControl && !settings.player.remotePauseElsewhere
                && connect.state.stopReason != .signedOut && connect.state.stopReason != .revoked
            let look = ConnectStripWords.pill(connect.state.view, controlled: controlled?.name, movingTo: connect.state.moving,
                                              starting: connect.state.offers.starting, localPlaying: connect.state.localPlaying,
                                              playSeparately: separateOn, words)
            Button(action: open) {
                HStack(spacing: 5) {
                    Image(systemName: (look.lit ? OctoIcon.castConnected : OctoIcon.cast).symbol)
                        .font(.system(size: 11, weight: .semibold))
                    Text(look.text)
                        .font(.octoCaption.weight(.semibold))
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .foregroundStyle(look.lit && controlled == nil ? AnyShapeStyle(OctoColor.accent) : AnyShapeStyle(ink))
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .octoGlass(Capsule(), film: .clear, interactive: true)
            }
            .buttonStyle(PressScale())
            .accessibilityLabel(words.get("connect.devices"))
            .accessibilityValue(controlled.map { words.get("connect.controlling_device", ["device": $0.name]) } ?? look.text)
        }
    }
}

/// Devices one tap away on every tab's title row and beside Search's field: lit while another of
/// the person's devices plays; it opens Devices & AirPlay. Hidden on a server without Octo Connect.
struct DevicesButton: View {
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared
    @State private var open = false

    var body: some View {
        if connect.state.supported {
            let words = OctoStrings.shared.forLocale(language.locale)
            let look = ConnectStripWords.pill(connect.state.view, controlled: connect.shown?.device.name, movingTo: connect.state.moving,
                                              starting: connect.state.offers.starting, words)
            Button { open = true } label: {
                IconView(look.lit ? .castConnected : .cast, size: 18, color: look.lit ? OctoColor.accent : OctoColor.textPrimary)
                    .frame(width: 40, height: 40)
                    .octoGlass(Circle(), film: .clear, interactive: true)
                    .contentShape(Circle())
            }
            .buttonStyle(PressScale())
            .accessibilityLabel(words.get("connect.devices"))
            .accessibilityValue(look.text)
            .sheet(isPresented: $open) {
                DevicesSheet()
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }
}

/// Where the person's music is or was, above the bar on every screen: playing on another device
/// (Move here, Control), paused or last played there with how long ago (Resume), the queue saved
/// on the server (Resume), a move on its way, or a controlled device gone (Play here from its
/// place). Not now hides that listening session; the words after a refused tap show under it.
struct ConnectOfferStrip: View {
    let offer: ConnectOffer
    let openDevices: () -> Void
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        TimelineView(.periodic(from: .now, by: 60)) { _ in
            strip(words)
        }
    }

    private var offers: ConnectOffers { connect.state.offers }

    private func savedAgeMs() -> Int64? {
        guard case .saved(let saved) = offer else { return nil }
        let input = offers.input()
        return max(0, (input.serverNowMs ?? input.nowMs) - saved.changedMs)
    }

    private var bodyTakesDirectly: Bool {
        switch offer {
        case .resume, .saved: true
        case .lost(let lost): lost.canPlayHere
        case .playing, .moving, .none: false
        }
    }

    private func strip(_ words: OctoCatalog) -> some View {
        let lines = ConnectStripWords.lines(offer, words, savedAgeMs: savedAgeMs(), starting: offers.starting)
        let notice = offers.notice.map { ConnectStripWords.notice($0, words, here: connect.state.deviceName()) }
        let bodyAction: () -> Void = bodyTakesDirectly ? { _ = offers.tap() } : openDevices
        return HStack(alignment: lines == nil ? .center : .top, spacing: 12) {
            Button(action: bodyAction) { leading }
                .buttonStyle(NoHighlight())
                .disabled(offer == .none || offer.kind == "moving")
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Button(action: bodyAction) {
                    VStack(alignment: .leading, spacing: 2) {
                        if let title = lines?.title {
                            Text(title)
                                .font(.octoCaption.weight(.semibold))
                                .foregroundStyle(OctoColor.textPrimary)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        if let detail = lines?.detail {
                            Text(detail)
                                .font(.octoCaption)
                                .foregroundStyle(OctoColor.textSecondary)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        if let notice {
                            Text(notice)
                                .font(.octoCaption)
                                .foregroundStyle(OctoColor.textPrimary)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.top, lines == nil ? 0 : 2)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(NoHighlight())
                .disabled(offer == .none || offer.kind == "moving")
                actions(words)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if case .moving = offer {
                ProgressView()
                    .tint(OctoColor.textSecondary)
                    .frame(width: 44, height: 44)
            } else {
                Button { offers.notNow() } label: {
                    IconView(.close, size: 13, color: OctoColor.textSecondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressScale())
                .accessibilityLabel(words.get(offer == .none ? "action.close" : "connect.not_now"))
            }
        }
        .onChange(of: notice) { _, announced in
            if let announced, !announced.isEmpty {
                UIAccessibility.post(notification: .announcement, argument: announced)
            }
        }
        .padding(.leading, 10)
        .padding(.trailing, 4)
        .padding(.vertical, 10)
        .octoGlass(RoundedRectangle(cornerRadius: OctoRadius.panel, style: .continuous), interactive: bodyTakesDirectly)
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder
    private var leading: some View {
        switch offer {
        case .playing(let place), .resume(let place, _, _):
            Cover(id: place.current?.coverArtId, size: 40, radius: OctoRadius.artM,
                  online: place.current?.kind == ConnectTrackKind.outside,
                  fallback: place.current?.kind == ConnectTrackKind.radio ? .radio : .songs)
                .frame(width: 40, height: 40)
                .accessibilityHidden(true)
        case .saved(let saved):
            Cover(id: saved.coverArtId, size: 40, radius: OctoRadius.artM, fallback: .songs)
                .frame(width: 40, height: 40)
                .accessibilityHidden(true)
        case .moving, .lost:
            IconView(.castConnected, size: 18, color: OctoColor.accent)
                .frame(width: 40, height: 40)
                .accessibilityHidden(true)
        case .none:
            IconView(.castConnected, size: 18, color: OctoColor.textSecondary)
                .frame(width: 40, height: 40)
                .accessibilityHidden(true)
        }
    }

    @ViewBuilder
    private func actions(_ words: OctoCatalog) -> some View {
        switch offer {
        case .playing(let place):
            FlowRow(spacing: 8) {
                chip(words.get("connect.move_here"), strong: true) { _ = offers.tap() }
                if let deviceId = place.deviceId {
                    chip(words.get("connect.control"), strong: false) { connect.state.control(deviceId) }
                }
            }
            .padding(.top, 6)
        case .resume, .saved:
            FlowRow(spacing: 8) {
                chip(words.get("connect.resume"), strong: true) { _ = offers.tap() }
            }
            .padding(.top, 6)
        case .lost(let lost):
            if lost.canPlayHere {
                FlowRow(spacing: 8) {
                    chip(words.get("connect.play_here_from", ["place": ConnectStripWords.place(lost.positionMs ?? 0)]), strong: true) { _ = offers.tap() }
                }
                .padding(.top, 6)
            }
        case .moving(nil):
            FlowRow(spacing: 8) {
                chip(words.get("action.cancel"), strong: false) { offers.cancel() }
            }
            .padding(.top, 6)
        case .moving, .none:
            EmptyView()
        }
    }

    private func chip(_ label: String, strong: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.octoCaption.weight(.semibold))
                .foregroundStyle(strong ? OctoColor.textPrimary : OctoColor.textSecondary)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(Capsule().fill(strong ? OctoColor.chipStrong : OctoColor.chip))
        }
        .buttonStyle(PressScale())
    }
}

/// Octo devices above this phone's AirPlay outputs. The Octo part shows one of four states: the
/// devices, no other device, offline, or Remote control off; a server without Octo Connect shows
/// only AirPlay.
struct DevicesSheet: View {
    @Environment(ConnectBridge.self) private var connect
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var settings = AppSettings.shared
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
                    let earlier = connect.state.offers.earlier
                    if !earlier.isEmpty {
                        section(words.get("connect.earlier")) { earlierRows(earlier, words: words) }
                    }
                }
                section("AirPlay") {
                    Button { airPlay.open() } label: {
                        row(icon: .cast, name: "AirPlay", detail: route.elsewhere.map { words.get("connect.playing_on", ["device": $0]) }
                                ?? words.get("connect.playing_on_this_iphone"),
                            badge: nil)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(OctoColor.surfaceRaised))
                    }
                    .buttonStyle(PressScale())
                }
            }
            .padding(20)
        }
        .background(HiddenRoutePicker(trigger: airPlay).frame(width: 1, height: 1).accessibilityHidden(true))
    }

    private func playSeparatelyRow(_ words: OctoCatalog) -> some View {
        let separate = !settings.player.remotePauseElsewhere
        let binding = Binding(get: { separate }, set: { settings.setRemotePauseElsewhere(!$0) })
        let label = VStack(alignment: .leading, spacing: 2) {
            Text(words.get("connect.play_separately"))
                .font(.octoBodySmall.weight(.semibold))
                .foregroundStyle(OctoColor.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            Text(words.get("connect.play_separately_note"))
                .font(.octoCaption)
                .foregroundStyle(OctoColor.textMuted)
                .fixedSize(horizontal: false, vertical: true)
        }
        let toggle = Toggle("", isOn: binding)
            .labelsHidden()
            .tint(OctoColor.accent)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        return Group {
            if textSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 10) {
                    label.frame(maxWidth: .infinity, alignment: .leading)
                    toggle
                }
            } else {
                HStack(alignment: .center, spacing: 12) {
                    label.frame(maxWidth: .infinity, alignment: .leading)
                    toggle
                }
            }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(OctoColor.surfaceRaised))
        .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .onTapGesture { settings.setRemotePauseElsewhere(separate) }
        .sensoryFeedback(.selection, trigger: separate)
        .accessibilityRepresentation {
            Toggle(isOn: binding) { label }
        }
    }

    private func divider() -> some View {
        Rectangle()
            .fill(OctoColor.hairline)
            .frame(height: 1)
            .padding(.vertical, 4)
    }

    /// Where each other device last had the music and stopped, newest first, each with Resume here.
    private func earlierRows(_ places: [ConnectPlace], words: OctoCatalog) -> some View {
        let input = connect.state.offers.input()
        let serverNow = input.serverNowMs ?? input.nowMs
        return VStack(spacing: 8) {
            ForEach(places, id: \.baseDeviceId) { place in
                let lines = ConnectStripWords.earlier(place, serverNowMs: serverNow, words)
                Button {
                    connect.state.offers.takeEarlier(place)
                    dismiss()
                } label: {
                    row(icon: platformIcon(place.platform), name: lines.title, detail: lines.detail ?? "", action: words.get("connect.resume_here"),
                        badge: nil)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(OctoColor.surfaceRaised))
                }
                .buttonStyle(PressScale())
            }
        }
    }

    private func statusLine(_ words: OctoCatalog) -> String {
        let separateOn = settings.player.remoteControl && !settings.player.remotePauseElsewhere
            && connect.state.stopReason != .signedOut && connect.state.stopReason != .revoked
        if connect.state.localPlaying {
            return words.get(separateOn ? "connect.playing_separately" : "connect.playing_here")
        }
        let view = connect.state.view
        let activeOther = view.active.flatMap { $0.deviceId != view.selfDeviceId && $0.online ? $0 : nil }
        if let playing = (activeOther?.playing == true ? activeOther : nil) ?? view.others.first(where: { $0.online && $0.playing }) {
            return words.get("connect.playing_on", ["device": playing.name])
        }
        if let activeOther, activeOther.current != nil {
            return words.get("connect.paused_on", ["device": activeOther.name])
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
            } else {
                VStack(spacing: 8) {
                    if connecting {
                        notice(words.get("connect.connecting_title"), words.get("connect.connecting_detail"))
                    } else {
                        notice(words.get("connect.offline_title"), words.get("connect.offline_detail"), action: words.get("connect.retry")) {
                            connect.state.reconnect()
                        }
                    }
                    divider()
                    playSeparatelyRow(words)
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
                divider()
                playSeparatelyRow(words)
                if connect.state.target != nil {
                    Button {
                        connect.state.stopControlling()
                        dismiss()
                    } label: {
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
        let sounding = isMe ? connect.state.localPlaying : (device.online && device.playing)
        let separatePlaying = isMe && !settings.player.remotePauseElsewhere && sounding
        let separateMoveHere = choice.tap == .moveHere && separatePlaying
        let action: String? = if separateMoveHere {
            nil
        } else {
            switch choice.hint {
            case .control: words.get("connect.control")
            case .moveHere: words.get("connect.move_here")
            case .moveTo: words.get("connect.move_to", ["device": device.name])
            case .none, .controlling, .playingHere: nil
            }
        }
        let status: String? = if separatePlaying {
            words.get("connect.playing_separately")
        } else {
            switch choice.hint {
            case .controlling: words.get("connect.controlling")
            case .playingHere: words.get("connect.playing_here")
            case .none, .control, .moveHere, .moveTo: nil
            }
        }
        let highlighted = choice.hint == .controlling || choice.hint == .playingHere || separatePlaying
        let cardFill = highlighted ? OctoColor.accentSelected : OctoColor.surfaceRaised
        let externalChips = choice.tap == .choose || separateMoveHere
        let face = row(icon: platformIcon(device.platform), name: device.name, detail: ConnectWords.subtitle(words, device), status: status,
                       action: action, badge: isMe ? words.get("connect.this_device") : nil, lit: choice.hint == .controlling || separatePlaying,
                       playing: sounding, busy: connect.state.moving == device.name, bottomPadding: externalChips ? 8 : 12)
        if choice.tap == .choose {
            VStack(alignment: .leading, spacing: 0) {
                face
                HStack(spacing: 8) {
                    Button { connect.state.control(device.deviceId); dismiss() } label: { chip(words.get("connect.control"), strong: true) }
                        .buttonStyle(PressScale())
                    Button { connect.state.moveTo(device.deviceId, from: connect.state.view.selfDeviceId); dismiss() } label: { chip(words.get("connect.move_there"), strong: false) }
                        .buttonStyle(PressScale())
                }
                .padding(.leading, 52)
                .padding(.bottom, 12)
            }
            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(cardFill))
        } else if separateMoveHere {
            VStack(alignment: .leading, spacing: 0) {
                face
                Button { connect.state.moveHere(); dismiss() } label: { chip(words.get("connect.move_here"), strong: true) }
                    .buttonStyle(PressScale())
                    .padding(.leading, 52)
                    .padding(.bottom, 12)
            }
            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(cardFill))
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
                face.background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(cardFill))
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
            .background(Capsule().fill(strong ? OctoColor.chipStrong : OctoColor.chip))
    }

    private func row(icon: OctoIcon, name: String, detail: String, status: String? = nil, action: String? = nil, badge: String?,
                     lit: Bool = false, playing: Bool = false, busy: Bool = false, bottomPadding: CGFloat = 12) -> some View {
        HStack(alignment: .top, spacing: 12) {
            IconView(icon, size: 20, color: lit || playing ? OctoColor.accent : OctoColor.textPrimary)
                .frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 2) {
                FlowRow(spacing: 6) {
                    Text(name)
                        .font(.octoBodySmall.weight(.semibold))
                        .foregroundStyle(OctoColor.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    if let badge {
                        Text(badge)
                            .font(.octo(11, .semibold, .caption2))
                            .foregroundStyle(OctoColor.tagWords)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 1)
                            .background(Capsule().fill(OctoColor.tagFill))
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
                ProgressView().tint(OctoColor.textSecondary)
                    .frame(width: 28, height: 28)
            } else if playing {
                IconView(.check, size: 16, color: OctoColor.accent)
                    .frame(width: 28, height: 28)
            }
        }
        .padding(.top, 12)
        .padding(.horizontal, 12)
        .padding(.bottom, bottomPadding)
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
        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(OctoColor.surfaceRaised))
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
        .octoGlass(RoundedRectangle(cornerRadius: OctoRadius.panel, style: .continuous), interactive: true)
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
    var shown: Bool = true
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
            Cover(id: current?.coverArtId, size: 36, radius: 18,
                  online: current?.kind == ConnectTrackKind.outside,
                  fallback: live ? .radio : .songs)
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
                transport(.previous, words.get("player.previous")) { connect.state.previous() }
            }
            transport(device.playing ? (live ? .stop : .pause) : .play,
                      words.get(device.playing ? (live ? "player.stop" : "player.pause") : "player.play"), prefix: prefix) {
                connect.state.togglePlay()
            }
            if !live {
                transport(.next, words.get("player.next")) { connect.state.next() }
            }
        }
        .padding(.leading, MiniPillInsets.leading)
        .padding(.trailing, MiniPillInsets.trailing)
        .contentShape(Capsule())
        .onTapGesture(perform: open)
        .focusable(shown)
        .onKeyPress(.return) { open(); return .handled }
        .onKeyPress(.space) { open(); return .handled }
        .accessibilityAction(named: words.get("player.open"), open)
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
    var openDevices: () -> Void = {}
    @Environment(ConnectBridge.self) private var connect
    @Environment(\.layoutDirection) private var layoutDirection
    @State private var language = LanguageState.shared
    @State private var scrub: Double?
    @State private var pull: CGFloat = 0
    @GestureState private var pulling = false

    var body: some View {
        let words = OctoStrings.shared.forLocale(language.locale)
        let ink = Color.white
        let muted = Color.white.opacity(0.72)
        GeometryReader { outer in
            let insets = outer.safeAreaInsets
            GeometryReader { box in
                if let remote = connect.shown {
                    let device = remote.device
                    let current = device.current
                    let live = current?.kind == ConnectTrackKind.radio
                    let layoutSize = LayoutSize(width: Double(box.size.width), height: Double(box.size.height))
                    let layoutInsets = LayoutInsets(
                        top: Double(insets.top),
                        leading: Double(insets.leading),
                        bottom: Double(insets.bottom),
                        trailing: Double(insets.trailing)
                    )
                    let fold = FoldReader.read(from: box, size: layoutSize)
                    let split = PlayerSplitLayout.resolve(
                        size: layoutSize,
                        insets: layoutInsets,
                        fold: fold,
                        horizontalPadding: 24,
                        topChromeHeight: 64,
                        isRTL: layoutDirection == .rightToLeft
                    )
                    let sideways = split.isSideBySide
                    let horizontalFold = !sideways && split.stackedArtMaxHeight != nil
                    let usableHeight = max(1, box.size.height - insets.top - insets.bottom)
                    let side = sideways
                        ? min(CGFloat(split.artMaxSide), max(160, usableHeight - 48))
                        : min(CGFloat(split.artMaxSide), max(160, usableHeight * 0.42))
                    let stageLayout: AnyLayout = sideways
                        ? AnyLayout(HStackLayout(alignment: .center, spacing: CGFloat(split.horizontalGap)))
                        : AnyLayout(VStackLayout(spacing: CGFloat(split.verticalFoldGap)))
                    stageLayout {
                        VStack(spacing: 0) {
                            if !sideways {
                                Text(words.get("connect.playing_on", ["device": device.name]))
                                    .font(.octoCaption.weight(.semibold))
                                    .foregroundStyle(muted)
                                    .multilineTextAlignment(.center)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .padding(.top, 12)
                                Spacer(minLength: 12)
                            }
                            Cover(id: current?.coverArtId, size: side, radius: 16,
                                  online: current?.kind == ConnectTrackKind.outside,
                                  fallback: live ? .radio : .songs)
                                .frame(width: side, height: side)
                                .accessibilityHidden(true)
                            if !sideways {
                                Spacer(minLength: 16)
                            }
                        }
                        .frame(
                            minWidth: sideways ? split.leadingPaneWidth.map { CGFloat($0) } : nil,
                            maxWidth: sideways ? (split.leadingPaneWidth.map { CGFloat($0) } ?? .infinity) : nil,
                            minHeight: horizontalFold ? split.stackedArtMaxHeight.map { CGFloat($0) } : nil,
                            maxHeight: horizontalFold ? split.stackedArtMaxHeight.map { CGFloat($0) } : nil
                        )

                        VStack(spacing: 0) {
                            if sideways {
                                Spacer(minLength: 0)
                                Text(words.get("connect.playing_on", ["device": device.name]))
                                    .font(.octoCaption.weight(.semibold))
                                    .foregroundStyle(muted)
                                    .multilineTextAlignment(.center)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .padding(.bottom, 12)
                            }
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
                            DevicesPill(ink: ink, open: openDevices)
                                .padding(.top, 18)
                            if !live {
                                HStack(spacing: 20) {
                                    PlayerSwitch(icon: .shuffle, label: words.get("player.shuffle"), lit: device.shuffle, ink: ink) { connect.state.setShuffle(!device.shuffle) }
                                    PlayerSwitch(icon: device.repeatMode == ConnectRepeat.one ? .repeatOne : .repeatAll, label: words.get("player.repeat"),
                                                 lit: device.repeatMode != ConnectRepeat.off, ink: ink) { connect.state.cycleRepeat() }
                                }
                                .padding(.top, 8)
                            }
                            Spacer(minLength: sideways ? 0 : 12)
                        }
                        .frame(
                            minWidth: sideways ? split.trailingPaneWidth.map { CGFloat($0) } : nil,
                            maxWidth: sideways ? (split.trailingPaneWidth.map { CGFloat($0) } ?? .infinity) : .infinity,
                            maxHeight: horizontalFold ? .infinity : nil
                        )
                    }
                    .padding(.horizontal, 24)
                    .padding(.top, insets.top)
                    .padding(.bottom, insets.bottom)
                    .padding(.leading, insets.leading)
                    .padding(.trailing, insets.trailing)
                    .frame(width: box.size.width, height: box.size.height)
                }
            }
            .ignoresSafeArea()
        }
        .background { Rectangle().fill(OctoColor.background).ignoresSafeArea() }
        .offset(y: max(0, pull))
        .gesture(
            DragGesture(minimumDistance: 12)
                .updating($pulling) { _, active, _ in active = true }
                .onChanged { value in
                    guard abs(value.translation.height) > abs(value.translation.width) else { return }
                    pull = max(0, value.translation.height)
                }
                .onEnded { drag in
                    if abs(drag.translation.height) > abs(drag.translation.width),
                       drag.translation.height > 120 || drag.predictedEndTranslation.height > 260 {
                        dismiss()
                    }
                    withAnimation(.octoSpring(0.8, 400)) { pull = 0 }
                }
        )
        .onChange(of: pulling) { _, active in
            if !active && pull != 0 {
                withAnimation(.octoSpring(0.8, 400)) { pull = 0 }
            }
        }
        .accessibilityAction(.escape, dismiss)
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
                .accessibilityLabel(OctoStrings.shared.forLocale(language.locale).get("player.position"))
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

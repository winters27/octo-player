@preconcurrency import Darwin
import Foundation
import OctoKit
import os
import UIKit

/// The footprint (what jetsam judges) and the memory left to the app, in whole MB.
enum MemoryReading {
    static func footprintMb() -> Int64? {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        let result = withUnsafeMutablePointer(to: &info) { pointer in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        guard result == KERN_SUCCESS else { return nil }
        return Int64(info.phys_footprint / 1_048_576)
    }

    /// Nil when the system knows no limit for the app (it answers 0).
    static func availableMb() -> Int64? {
        let bytes = os_proc_available_memory()
        return bytes > 0 ? Int64(bytes / 1_048_576) : nil
    }
}

/// The memory warning's fan-out to every picture cache, with the footprint before it and 2 s
/// after; and the memory line every 5 minutes, at each background entry and for the bug report.
/// Made in the launch before the parts exist: until the player is attached the line's playing
/// and tap fields are unread and a warning clears nothing, since no cache exists yet.
@MainActor
final class MemoryRelief {
    static let shared = MemoryRelief()
    static let sampleSeconds = 300.0
    static let warningAfterSeconds = 2.0

    private weak var player: Player?
    private var sampler: Task<Void, Never>?
    private var watchers: [NSObjectProtocol] = []
    private var reliefHandlers: [@MainActor () async -> Void] = []

    private init() {}

    func startSampling() {
        guard sampler == nil else { return }
        sampler = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(Self.sampleSeconds))
                self?.sample()
            }
        }
        let center = NotificationCenter.default
        watchers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { _ = self?.sample() }
        })
        watchers.append(center.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.warned() }
        })
    }

    /// The parts exist: the line reads the player and the playing deck's held tap.
    func attach(player: Player) {
        self.player = player
    }

    /// Registers an app-level cache handler cleared on a memory warning.
    func onMemoryWarning(_ handler: @escaping @MainActor () async -> Void) {
        reliefHandlers.append(handler)
    }

    private func clearAppCaches() async {
        for handler in reliefHandlers { await handler() }
    }

    /// Reads memory now, writes the memory line, and answers its fields from footprint on.
    @discardableResult
    func sample() -> [DetailField] {
        let footprint = MemoryReading.footprintMb()
        let available = MemoryReading.availableMb()
        let app = Self.appWord()
        let playing = player.map { $0.isPlaying }
        let tap = player.map { Int64($0.engine.deck.processor.heldHops) }
        let readouts = CatalogReadouts.current()
        let extra = HealthLines.iphoneMemoryFields(statements: readouts?.statements, missedColumns: readouts?.missedColumns,
                                                   artworkBytes: ArtworkCache.ledgerBytes(), coverBytes: Covers.ledgerBytes(),
                                                   pendingBytes: SavedCopyWriter.pendingBytes())
        let line = HealthLines.memory(time: HealthTime.stamp(HealthTime.nowMs()), min: Diagnostics.shared.upMinutes, footprintMb: footprint,
                                      availableMb: available, app: app, playing: playing, tapHops: tap, extra: extra)
        Diagnostics.shared.memory(line: line, footprintMb: footprint)
        return HealthLines.memoryFields(footprintMb: footprint, availableMb: available, app: app, playing: playing, tapHops: tap, extra: extra)
    }

    /// The reading the bug report's Memory now shows, which is also the newest memory line.
    func detailsReading() -> [DetailField] {
        sample()
    }

    /// `front` unless the app is in the background.
    static func appWord() -> String {
        UIApplication.shared.applicationState == .background ? "back" : "front"
    }

    private func warned() {
        let before = MemoryReading.footprintMb()
        let attached = player != nil
        Task { @MainActor in
            if attached { await clearPictureCaches() }
            if attached { await clearAppCaches() }
            try? await Task.sleep(for: .seconds(Self.warningAfterSeconds))
            Diagnostics.shared.memoryWarning(beforeMb: before, afterMb: MemoryReading.footprintMb())
        }
    }
}

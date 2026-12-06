import Foundation
import OctoKit
import UIKit

/// The one device-wide switch, on unless turned off. Read only after the unlock gate opens.
enum CrashSwitch {
    static let key = "crash.send"
    static var isOn: Bool { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
    static func set(_ on: Bool) { UserDefaults.standard.set(on, forKey: key) }
}

/// What the keep-or-send rule reads, from the stored list alone.
enum CrashServers {
    static func facts(_ server: StoredServer) -> ServerFacts {
        ServerFacts(label: server.name, signedIn: !server.signedOut, apiKey: server.mode == .apiKey, octo: server.runsOcto)
    }

    static func inUse() -> (id: String, facts: ServerFacts)? {
        let list = Session.storedList()
        guard let id = list.activeId, let server = list.servers.first(where: { $0.id == id }) else { return nil }
        return (id, facts(server))
    }

    static func facts(forId id: String) -> ServerFacts? {
        Session.storedList().servers.first { $0.id == id }.map(facts)
    }
}

final class PhoneCrashClient: CrashClient, @unchecked Sendable {
    let client: SubsonicClient
    let home: URL?
    let session: URLSession

    init(client: SubsonicClient, home: URL?, session: URLSession) {
        self.client = client
        self.home = home
        self.session = session
    }

    func letGo() { session.finishTasksAndInvalidate() }
}

/// A client built from the stored server alone: the keychain's secret, the saved headers and certificate, a session of its own
/// (`ServerTrust.ownSession`, so pins apply), independent of the session in use.
struct PhoneCrashClients: CrashClients {
    let deviceName: @Sendable () -> String

    func open(_ serverId: String) -> ClientOpen {
        guard let server = Session.storedList().servers.first(where: { $0.id == serverId }) else { return .noPassword }
        let secret: String
        switch Keychain.lookup(for: Session.secretAccount(server.id)) {
        case .failed: return .unreadable
        case .missing: return .noPassword
        case .found(let data): secret = String(decoding: data, as: UTF8.self)
        }
        guard let headers = Session.savedHeaders(of: server) else { return .unreadable }
        let scope = ServerScope(main: server.address, home: server.homeAddress)
        switch serverRestore(signedOut: server.signedOut, hasSecret: !secret.isEmpty, headers: headers, scope: scope) {
        case .leave, .signOut: return .noPassword
        case .needsHttps: return .needsHttps
        case .signIn: break
        }
        guard case .id(let install) = Session.installIdRead(),
              let session = try? ServerTrust.shared.ownSession(main: server.address, home: server.homeAddress,
                                                               certificate: Session.savedCertificate(server.id), seconds: 60) else {
            return .unreadable
        }
        let client = SubsonicClient(baseURL: server.address, credentials: Credentials(username: server.username, password: secret, mode: server.mode),
                                    device: DeviceIdentity(id: install, name: deviceName()), appVersion: Session.appVersion, customHeaders: headers,
                                    session: session, scope: scope)
        return .ready(PhoneCrashClient(client: client, home: server.homeAddress, session: session))
    }
}

/// The upload: the main address first, then the home address on a connect failure that is not a certificate failure, as the session's
/// own `reach` does.
struct PhoneCrashPoster: CrashPoster {
    func post(_ client: CrashClient, json: String) async throws -> CrashAnswer {
        guard let phone = client as? PhoneCrashClient else { throw URLError(.badURL) }
        do {
            return try await CrashUpload.post(base: phone.client.baseURL, json: json, client: phone.client, send: CrashUpload.exchange(phone.client))
        } catch let error as URLError where phone.home != nil && !CrashSend.isTls(error) {
            let atHome = phone.client.at(phone.home!)
            return try await CrashUpload.post(base: phone.home!, json: json, client: atHome, send: CrashUpload.exchange(atHome))
        }
    }
}

/// The text of a report's details: the header from the payload's own metadata (never this process's), the launches up to the launch
/// whose pid is the payload's, the memory log of that run alone, and the crash section from `CrashRender`.
enum CrashDetailsBuilder {
    static func text(_ request: DetailsRequest, needles: ScrubNeedles, appInfo: (version: String, build: String, system: String) = ("unknown", "", "")) -> String {
        switch request {
        case .crash(let payload, let rendered, _), .hang(let payload, let rendered, _, _):
            let launches = LaunchRecord.read(DiagnosticsFiles.launch) ?? []
            let match = payload.pid.flatMap { pid in launches.firstIndex { $0.pid == pid } }
            let upTo = match.map { Array(launches[...$0]) } ?? launches
            let window = match.flatMap {
                CrashLogWindow.lines(RollingLog(folder: DiagnosticsFiles.logs).lastLines(2_000), startedAtStamp: HealthTime.stamp(launches[$0].startedAtMs))
            }
            let input = BugDetailsInput(version: payload.appVersion, build: payload.build, system: system(payload), upMinutes: nil, memoryNow: [],
                                        settings: [], launches: upTo.map(\.facts), exits: [], logLines: window ?? [CrashWords.rolledPast],
                                        crash: rendered.text, needles: needles, leftOut: [.upTime, .memoryNow, .settings, .exits])
            return BugDetails.text(input)
        case .launch(let launches):
            let version = appInfo.version.isEmpty || appInfo.version == "unknown" ? nil : appInfo.version
            let build = appInfo.build.isEmpty ? nil : appInfo.build
            let system = appInfo.system.isEmpty ? nil : appInfo.system
            let input = BugDetailsInput(version: version, build: build, system: system, upMinutes: nil, memoryNow: [], settings: [],
                                        launches: launches.map(\.facts), exits: [], logLines: [], crash: nil, needles: needles,
                                        leftOut: [.upTime, .memoryNow, .settings, .exits, .memoryLog, .crash])
            return BugDetails.text(input)
        }
    }

    static func system(_ payload: CrashPayload) -> String {
        let parts = [payload.osVersion, payload.deviceType].compactMap { $0 }.filter { !$0.isEmpty }
        return parts.isEmpty ? DeviceFacts.systemName : parts.joined(separator: ", ")
    }
}

/// The collector and the sender for the app: made on first use, doing nothing until the unlock gate answers `.unlocked`.
final class CrashCollectorHost: @unchecked Sendable {
    static let shared = CrashCollectorHost()

    let collector: CrashCollector
    let send: CrashSend
    let store: CrashReportStore
    private let expired = ExpiryFlag()
    private let lock = NSLock()
    private var name = "iPhone"

    private init() {
        let logs = DiagnosticsFiles.logs
        let store = CrashReportStore.at(logsDir: logs)
        self.store = store
        let device = NameBox()
        let factsBox = AppInfoBox()
        let removedStore = RemovedCrashNeedles(folder: logs)
        self.removed = removedStore
        let send = CrashSend(store: store, clients: PhoneCrashClients(deviceName: { device.value }), poster: PhoneCrashPoster(),
                             facts: { CrashServers.facts(forId: $0) }, switchOn: { CrashSwitch.isOn })
        self.send = send
        box = device
        infoBox = factsBox
        let symbols = URL.applicationSupportDirectory.appending(path: "symbols", directoryHint: .isDirectory)
        let ownBinary = Bundle.main.executableURL?.lastPathComponent ?? "Octo"
        let needles: @Sendable () -> ScrubNeedles = {
            let list = Session.storedList().servers
            let base = BugDetails.needles(from: list, packageName: DeviceFacts.bundleId)
            let past = removedStore.load(nowMs: HealthTime.nowMs())
            let info = factsBox.value
            return ScrubNeedles(
                servers: base.servers + past.servers,
                users: base.users + past.users,
                packageName: DeviceFacts.bundleId,
                devices: [device.value],
                model: info.model,
            )
        }
        let deps = CollectorDeps(
            logs: logs, files: DiagnosticsFiles.crashFolder, launchFile: DiagnosticsFiles.launch, own: OwnSymbols(folder: symbols), ownBinary: ownBinary,
            pid: ProcessInfo.processInfo.processIdentifier, clock: { HealthTime.nowMs() },
            installId: { if case .id(let id) = Session.installIdRead() { return id }; return nil },
            server: { CrashServers.inUse() }, switchOn: { CrashSwitch.isOn }, scrub: { needles().config },
            details: { CrashDetailsBuilder.text($0, needles: needles(), appInfo: factsBox.appInfo) }, system: { CrashDetailsBuilder.system($0) },
            demangle: { SwiftDemangle.runtime() },
            runningImage: {
                guard let url = Bundle.main.executableURL, let data = try? Data(contentsOf: url, options: .alwaysMapped) else { return nil }
                return MachOImage.parse(data)
            },
            send: { _ = await send.pass() })
        var shaped = deps
        shaped.expired = expired
        shaped.appInfo = { factsBox.appInfo }
        shaped.ownBundleId = DeviceFacts.bundleId
        collector = CrashCollector(shaped, store: store)
    }

    private let box: NameBox
    private let infoBox: AppInfoBox
    private let removed: RemovedCrashNeedles

    func recordRemoved(_ server: StoredServer) {
        let base = BugDetails.needles(from: [server], packageName: DeviceFacts.bundleId)
        removed.record(servers: base.servers, users: base.users, nowMs: HealthTime.nowMs())
    }

    func unlock(_ answer: UnlockAnswer) {
        collector.unlock(answer)
        requestRun()
    }

    /// Asks for a run inside a background task, ended when the run is over; the task's expiry sets the flag the table build checks.
    func requestRun() {
        Task { @MainActor in
            box.value = UIDevice.current.name
            infoBox.value = DeviceFacts.current
            expired.clear()
            var id = UIBackgroundTaskIdentifier.invalid
            id = UIApplication.shared.beginBackgroundTask(withName: "crash-reports") { [expired] in
                expired.set()
                if id != .invalid {
                    UIApplication.shared.endBackgroundTask(id)
                    id = .invalid
                }
            }
            collector.requestRun()
            await collector.idle()
            if id != .invalid {
                UIApplication.shared.endBackgroundTask(id)
                id = .invalid
            }
        }
    }
}

final class NameBox: @unchecked Sendable {
    private let lock = NSLock()
    private var stored = "iPhone"
    var value: String {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }
}

final class AppInfoBox: @unchecked Sendable {
    private let lock = NSLock()
    private var stored = DeviceFacts(
        version: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
        build: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String,
        systemVersion: "",
        model: "",
        packageName: DeviceFacts.bundleId,
    )
    var value: DeviceFacts {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }
    var appInfo: (version: String, build: String, system: String) {
        let f = value
        return (f.version ?? "unknown", f.build ?? "", f.systemVersion.isEmpty ? DeviceFacts.systemName : f.system)
    }
}

final class RemovedCrashNeedles: @unchecked Sendable {
    static let keptMs: Int64 = 30 * 86_400_000
    private let lock = NSLock()
    private let file: URL

    init(folder: URL) {
        file = folder.appending(path: "removed-needles.tsv")
    }

    func record(servers: [String], users: [String], nowMs: Int64) {
        let entries = servers.filter { !$0.isEmpty }.map { "s:\($0)" } + users.filter { !$0.isEmpty }.map { "u:\($0)" }
        guard !entries.isEmpty else { return }
        lock.withLock {
            var kept = readEntries(nowMs: nowMs)
            for entry in entries { kept[entry] = nowMs }
            let text = kept.map { "\($0.value)\t\($0.key.replacingOccurrences(of: "\n", with: " ").replacingOccurrences(of: "\t", with: " "))" }.joined(separator: "\n")
            try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? Data(text.utf8).write(to: file, options: .atomic)
        }
    }

    func load(nowMs: Int64) -> (servers: [String], users: [String]) {
        lock.withLock {
            var servers: [String] = []
            var users: [String] = []
            for key in readEntries(nowMs: nowMs).keys {
                if key.hasPrefix("s:") { servers.append(String(key.dropFirst(2))) }
                else if key.hasPrefix("u:") { users.append(String(key.dropFirst(2))) }
            }
            return (servers, users)
        }
    }

    private func readEntries(nowMs: Int64) -> [String: Int64] {
        guard let raw = try? String(contentsOf: file, encoding: .utf8) else { return [:] }
        var out: [String: Int64] = [:]
        for line in raw.split(separator: "\n") {
            let parts = line.split(separator: "\t", maxSplits: 1)
            guard parts.count == 2, let at = Int64(parts[0]), nowMs - at <= Self.keptMs else { continue }
            let value = String(parts[1])
            if !value.isEmpty { out[value] = at }
        }
        return out
    }
}

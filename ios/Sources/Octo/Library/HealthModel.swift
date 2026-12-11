import Foundation
import Observation
import OctoKit

/// What a check page's sheet shows. Each fix is planned as it opens, so what it shows is what it
/// does, even if the library changes meanwhile.
enum HealthSheet {
    /// One set of copies put right, keeping `keep` (nil for the best).
    case duplicate(title: String, group: DuplicateGroup<SourceTrack>, keep: SourceTrack?)
    /// Every finding's fix, shown before it runs. `findings`: how many the check found, which its
    /// words follow (one song to fill in has no others to look up).
    case fixAll(HealthCheck, FixPreview, findings: Int)
    /// One split album joined.
    case join(title: String, words: String, steps: [FixStep])
    /// Songs with no length, asked of Find higher quality.
    case upgrade([LibraryTrack])
    /// Songs looked up, then what was found, to pick from.
    case lookUp
    /// Steps on their way to the server.
    case running
    /// How it went; `server` is the one the run went to, where its Undo goes too.
    case done(FixOutcome, server: String?)

    var isRunningOrDone: Bool {
        switch self {
        case .running, .done: true
        default: false
        }
    }
}

/// One song looked up: the library song, its id on the server, and what came back, or why nothing
/// did.
struct LookedUp {
    var track: LibraryTrack
    var serverId: String
    var lookup: SongLookup?
    var problem: String?

    /// What it would change, each picked or not to begin with.
    var changes: [(TagChange, Bool)] { lookup.flatMap { $0.found ? $0.changes() : nil } ?? [] }
}

/// Songs being looked up: those done so far, out of how many. Each look-up is a new `round`, so
/// what was ticked in the last one is forgotten.
struct Lookups {
    var songs: [LookedUp] = []
    var total = 0
    var finished = false
    var round = 0
}

/// Library health on the phone: the checks, run again whenever the library changes, and the fixes
/// the signed-in Octo server allows, which run there one song at a time.
@MainActor
@Observable
final class HealthModel {
    /// Nil until the first check is done.
    private(set) var health: PhoneHealth?
    /// Each library song's id on the server, for those it has.
    private(set) var serverIds: [String: String] = [:]
    /// Cached personal-library song ids on the server, for O(1) lookups when a Family member
    /// can edit only their own personal library.
    private(set) var personalServerIds: [String: String] = [:]
    /// Cached merged track ids with at least one non-personal copy on the signed-in server.
    private(set) var nonPersonalServerIds: Set<String> = []
    private(set) var sheet: HealthSheet?
    /// Bumped each time the sheet shows something new.
    private(set) var sheetRevision = 0
    private(set) var lookups = Lookups()

    /// The wait for the server's answer about what the listener may do is over, so a check with
    /// songs on the server says what it can without it.
    private(set) var waited = false

    @ObservationIgnored private(set) var files: LibraryFiles?
    @ObservationIgnored private var actions: LibraryActions?
    @ObservationIgnored private var looking: Task<Void, Never>?
    @ObservationIgnored private var waiting: Task<Void, Never>?
    @ObservationIgnored private var gone = false
    /// How long a check with songs on the server waits for the server's answer. Settable so a
    /// test can shorten it.
    @ObservationIgnored var actionsWait: Duration = .seconds(5)

    func attach(_ actions: LibraryActions) {
        guard self.actions == nil else { return }
        self.actions = actions
        files = actions.state.files
        // An admin may have changed what the server allows since sign-in.
        Task { await actions.state.files.refresh() }
        startWaiting()
    }

    /// Starts the wait for the server's answer again, as for a page that has just opened.
    private func startWaiting() {
        waiting?.cancel()
        waited = false
        waiting = Task { [weak self] in
            guard let wait = self?.actionsWait else { return }
            try? await Task.sleep(for: wait)
            if !Task.isCancelled { self?.waited = true }
        }
    }

    private var upgradeAllowedByPlan: Bool {
        guard let state = actions?.state else { return true }
        return upgradeAllowed(state.session.family ? state.family?.model.me : nil, mode: state.session.outsideMusic)
    }

    var offers: HealthOffers { healthOffers(files?.actions, upgradeAllowed: upgradeAllowedByPlan) }
    var source: String? { files?.source }
    var personalOnly: Bool { files?.actions?.personalOnly == true }
    var fixServerIds: [String: String] { personalOnly ? personalServerIds : serverIds }

    /// The read as the check pages go by it: nil while its answer may still come.
    var settledRead: ActionsRead? { settleRead(files?.read ?? .notRead, waited: waited) }

    /// How the server groups albums, once it said.
    var albumRule: AlbumRule? { files?.actions?.albumRule }

    /// Why a check's findings on the server cannot be fixed from here; nil when they can, when the
    /// check has no song there, when the server is not Octo, and while the answer may still come.
    func refusal(_ check: HealthCheck, _ health: PhoneHealth) -> HealthRefusal? {
        guard health.serverRows(check, serverIds: serverIds).hasServer, let read = settledRead else { return nil }
        let raw = healthRefusal(check, read: read)
        if personalOnly, check != .noLength, raw == nil {
            let counts = health.personalFixCounts(check, source: source, serverIds: serverIds,
                                                  crossLibrary: check == .splitAlbums ? crossLibrary(health) : [],
                                                  personalIds: personalServerIds,
                                                  nonPersonalIds: nonPersonalServerIds)
            if counts.personal == 0, counts.shared > 0 { return .ownerOnly }
        }
        return raw
    }

    /// Whether a Family member can fix some findings in their personal library while shared
    /// findings are also listed on this check.
    func showsPersonalOnlyNote(_ check: HealthCheck, _ health: PhoneHealth) -> Bool {
        guard personalOnly, check != .noLength, health.serverRows(check, serverIds: serverIds).hasServer,
              let read = settledRead, healthRefusal(check, read: read) == nil else { return false }
        let counts = health.personalFixCounts(check, source: source, serverIds: serverIds,
                                              crossLibrary: check == .splitAlbums ? crossLibrary(health) : [],
                                              personalIds: personalServerIds,
                                              nonPersonalIds: nonPersonalServerIds)
        return counts.personal > 0 && counts.shared > 0
    }

    /// What a check's page offers: nothing under a refusal.
    func offers(for check: HealthCheck, _ health: PhoneHealth) -> HealthOffers {
        healthOffers(files?.actions, refusal: refusal(check, health), upgradeAllowed: upgradeAllowedByPlan)
    }

    /// The split albums, by place in the report, the server keeps in different libraries.
    func crossLibrary(_ health: PhoneHealth) -> Set<Int> {
        health.crossLibraryAlbums(serverIds: serverIds, notes: files?.actions?.splitNotes ?? [])
    }

    /// Checks the library again, away from the main thread.
    func check(_ library: Library) async {
        let tracks = await library.tracks()
        let albums = await library.albums()
        let store = library.store
        // Only copies in the library: another kept server's are not.
        var copies: [SourceTrack] = []
        for id in (try? await store.sourceIds()) ?? [] {
            copies += ((try? await store.sourceTracks(id)) ?? []).filter { !$0.mergedId.isEmpty }
        }
        let found = copies
        let shown = await Task.detached(priority: .userInitiated) { phoneHealth(tracks, albums: albums, copies: found) }.value
        health = shown
        serverIds = serverSongIds(shown.copies, sourceId: files?.activeSource)
        personalServerIds = serverSongIds(shown.copies, sourceId: files?.activeSource, personalOnly: true)
        nonPersonalServerIds = nonPersonalServerTrackIds(shown.copies, sourceId: files?.activeSource)
    }

    /// Another server in use: a plan or a look-up holds the last one's song ids, so it closes; a
    /// run already sent says how it went.
    func serverChanged() {
        looking?.cancel()
        startWaiting()
        lookups = Lookups(round: lookups.round + 1)
        if let sheet, !sheet.isRunningOrDone { self.sheet = nil }
        if let health {
            serverIds = serverSongIds(health.copies, sourceId: files?.activeSource)
            personalServerIds = serverSongIds(health.copies, sourceId: files?.activeSource, personalOnly: true)
            nonPersonalServerIds = nonPersonalServerTrackIds(health.copies, sourceId: files?.activeSource)
        }
    }

    func open(_ next: HealthSheet) {
        sheet = next
        sheetRevision += 1
    }

    /// Closing stops a look-up; a run already sent carries on and says how it went once done.
    func close() {
        looking?.cancel()
        sheet = nil
    }

    /// The page went away: how a run goes is said in a line from now on.
    func leave() { gone = true }

    /// Sends the steps, showing how far they have got, then how it went. They go to the server
    /// `on` they were planned on: the one signed in to now, or for an Undo, the one the run it
    /// puts back went to.
    func run(_ steps: [FixStep], undo: Bool = false, on: String? = nil) {
        guard !steps.isEmpty, let files else { return }
        open(.running)
        let server = on ?? files.server()
        files.launch(steps, undo: undo, on: server) { [weak self] outcome in
            guard let self, !self.gone, case .running = self.sheet else { return false }
            self.open(.done(outcome, server: server))
            return true
        }
    }

    func stop() { files?.stop() }

    /// Puts back the last fix or delete, and says how that went.
    func undoLast() {
        guard let files, canRunAll(files.actions, files.lastUndo) else { return }
        run(files.lastUndo, undo: true)
    }

    /// Looks the songs up one at a time, at most a batch, for one review.
    func lookUp(_ songs: [(LibraryTrack, String)]) {
        looking?.cancel()
        guard !songs.isEmpty, let files else { return }
        lookups = Lookups(total: songs.count, round: lookups.round + 1)
        open(.lookUp)
        looking = Task {
            for (track, serverId) in songs {
                if Task.isCancelled { return }
                let found: LookedUp
                do {
                    found = LookedUp(track: track, serverId: serverId, lookup: try await files.lookUp(serverId))
                } catch {
                    if isCancellation(error) { return }
                    found = LookedUp(track: track, serverId: serverId, problem: userMessage(error))
                }
                lookups.songs.append(found)
            }
            lookups.finished = true
        }
    }

    /// Stops looking up; what was found so far can still be written.
    func stopLookUp() {
        looking?.cancel()
        lookups.finished = true
    }

    /// The songs among these a higher quality copy could replace.
    func upgradable(_ songs: [LibraryTrack]) -> [LibraryTrack] { songs.filter { actions?.canUpgrade($0) == true } }

    func upgrade(_ songs: [LibraryTrack]) {
        actions?.findHigherQuality(songs)
        sheet = nil
    }

    /// Plays a check's songs from the one tapped.
    func play(_ songs: [LibraryTrack], from track: LibraryTrack) {
        var seen = Set<String>()
        let once = songs.filter { seen.insert($0.id).inserted }
        actions?.play(once, from: once.firstIndex { $0.id == track.id } ?? 0, source: "Library health")
    }
}

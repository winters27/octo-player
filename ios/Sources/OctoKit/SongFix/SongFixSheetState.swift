import Foundation

public struct SongFixTarget: Sendable, Equatable {
    public var songId: String
    public var title: String
    public var artist: String
    public var entryId: String?
    public var isFind: Bool

    public init(
        songId: String,
        title: String,
        artist: String = "",
        entryId: String? = nil,
        isFind: Bool = false
    ) {
        self.songId = songId
        self.title = title
        self.artist = artist
        self.entryId = entryId
        self.isFind = isFind
    }

    public var versionsSong: VersionsSong {
        VersionsSong(entryId: entryId, songId: songId, title: title, artist: artist)
    }
}

public enum SongFixPhase: Sendable, Equatable {
    case closed
    case offline
    case loadingOptions
    case optionsFailed(message: String)
    case streamPicker
    case chooser
    case submitting(action: SongFixAction)
    case running
    case manualPickReady(searchId: String)
    case requested
    case done
    case notFound(message: String)
    case failed(message: String)
}

public enum SongFixEvent: Sendable, Equatable {
    case open(SongFixTarget, online: Bool)
    case openLegacyStreamVersions(SongFixTarget, online: Bool)
    case optionsLoaded(SongFixOptions)
    case optionsFailed(message: String?)
    case retryOptions(online: Bool)
    case selectIssue(FixIssue)
    case selectMismatch(WrongVersionKind)
    case setRequestNote(String)
    case submitPutBack
    case submitPrimary
    case submitManualPick
    case fixAccepted(SongFixSnapshot)
    case fixFailed(message: String)
    case pollTick(elapsedSeconds: Double)
    case pollUpdated(SongFixSnapshot)
    case pollFailed(message: String?)
    case consumeReload
    case backToChooser
    case streamVersions(StreamVersionsEvent)
    case close
}

public struct SongFixSheetState: Sendable, Equatable {
    public static let pollIntervalSeconds: Double = 1.2
    public static let maxPollDurationSeconds: Double = 300
    public static let maxPollAttempts: Int = 250

    public var phase: SongFixPhase
    public var target: SongFixTarget?
    public var options: SongFixOptions?
    public var selectedIssue: FixIssue?
    public var selectedMismatch: WrongVersionKind?
    public var requestNote: String
    public var snapshot: SongFixSnapshot?
    public var streamVersions: StreamVersionsSheetState
    public var pollNotice: String?
    public var pollAttempts: Int
    public var elapsedPollSeconds: Double
    public var shouldReloadPlayback: Bool
    public var reloadConsumed: Bool
    public var errorMessage: String?

    public static let closed = SongFixSheetState()

    public init(
        phase: SongFixPhase = .closed,
        target: SongFixTarget? = nil,
        options: SongFixOptions? = nil,
        selectedIssue: FixIssue? = nil,
        selectedMismatch: WrongVersionKind? = nil,
        requestNote: String = "",
        snapshot: SongFixSnapshot? = nil,
        streamVersions: StreamVersionsSheetState = .closed,
        pollNotice: String? = nil,
        pollAttempts: Int = 0,
        elapsedPollSeconds: Double = 0,
        shouldReloadPlayback: Bool = false,
        reloadConsumed: Bool = false,
        errorMessage: String? = nil
    ) {
        self.phase = phase
        self.target = target
        self.options = options
        self.selectedIssue = selectedIssue
        self.selectedMismatch = selectedMismatch
        self.requestNote = requestNote
        self.snapshot = snapshot
        self.streamVersions = streamVersions
        self.pollNotice = pollNotice
        self.pollAttempts = pollAttempts
        self.elapsedPollSeconds = elapsedPollSeconds
        self.shouldReloadPlayback = shouldReloadPlayback
        self.reloadConsumed = reloadConsumed
        self.errorMessage = errorMessage
    }

    public var isOpen: Bool { phase != .closed }

    public var isPolling: Bool {
        guard phase == .running, let snapshot, snapshot.isActive else { return false }
        guard trimmedNonEmpty(snapshot.fixId) != nil else { return false }
        return pollAttempts < Self.maxPollAttempts && elapsedPollSeconds < Self.maxPollDurationSeconds
    }

    public var canPutBack: Bool {
        phase == .chooser && options?.canReplace == true && options?.putBack?.available == true
    }

    public var needsMismatchChoice: Bool {
        selectedIssue == .wrongVersion && selectedMismatch == nil
    }

    public var primaryAction: SongFixAction? {
        guard phase == .chooser, let options, let issue = selectedIssue, issue.isAudioIssue, !needsMismatchChoice else {
            return nil
        }
        if options.canReplace { return .replace }
        if options.canRequestFix { return .requestFix }
        return nil
    }

    public var canSubmitPrimary: Bool { primaryAction != nil }

    public var canPickManually: Bool {
        guard options?.canPickManually == true else { return false }
        switch phase {
        case .chooser:
            if let issue = selectedIssue, !issue.isAudioIssue { return false }
            return !needsMismatchChoice
        case .notFound, .failed:
            return true
        default:
            return false
        }
    }

    public var showsMetadataActions: Bool {
        phase == .chooser && selectedIssue == .metadata && (options?.metadataPaths.hasAny == true || options?.canEditMetadata == true)
    }

    public var pendingReloadMode: FixReloadMode? {
        guard shouldReloadPlayback, !reloadConsumed, let mode = snapshot?.reloadMode, mode != .none else {
            return nil
        }
        return mode
    }

    public var shouldEvictCaches: Bool {
        phase == .done && !reloadConsumed
    }

    public var progressLine: String? {
        switch phase {
        case .offline:
            return SongFixWords.offlineMessage
        case .loadingOptions:
            return SongFixWords.loadingOptions
        case .submitting(let action):
            switch action {
            case .putBack: return SongFixWords.puttingBack
            case .replace: return SongFixWords.searchingCopy
            case .requestFix: return SongFixWords.sendingRequest
            }
        case .running:
            if let stage = trimmedNonEmpty(snapshot?.stageText) { return stage }
            if let index = snapshot?.candidateIndex, let total = snapshot?.candidateTotal, index > 0, total > 0 {
                return SongFixWords.checkingCandidate(index: index, total: total)
            }
            return SongFixWords.searchingCopy
        case .requested:
            return trimmedNonEmpty(snapshot?.detail) ?? SongFixWords.requestSent
        case .notFound(let message):
            return message
        case .failed(let message):
            return message
        case .optionsFailed(let message):
            return message
        default:
            return nil
        }
    }

    public func on(_ event: SongFixEvent) -> SongFixSheetState {
        var next = self
        switch event {
        case .open(let target, let online):
            return SongFixSheetState(
                phase: online ? .loadingOptions : .offline,
                target: target
            )
        case .openLegacyStreamVersions(let target, let online):
            if !online {
                return SongFixSheetState(phase: .offline, target: target)
            }
            return SongFixSheetState(
                phase: .streamPicker,
                target: target,
                streamVersions: StreamVersionsSheetState.closed.on(.open(target.versionsSong))
            )
        case .optionsLoaded(let loaded):
            guard phase == .loadingOptions, let target else { return self }
            guard loaded.id.isEmpty || loaded.id == target.songId else { return self }
            next.options = loaded
            next.errorMessage = nil
            next.pollNotice = nil
            if loaded.origin == .stream {
                next.phase = .streamPicker
                next.streamVersions = StreamVersionsSheetState.closed.on(.open(target.versionsSong))
                return next
            }
            if let active = loaded.activeFix, active.isActive, trimmedNonEmpty(active.fixId) != nil {
                next.snapshot = active
                next.selectedIssue = active.issue
                next.selectedMismatch = active.mismatch
                next.phase = .running
                next.pollAttempts = 0
                next.elapsedPollSeconds = 0
                return next
            }
            next.phase = .chooser
            return next
        case .optionsFailed(let message):
            guard phase == .loadingOptions else { return self }
            let reason = trimmedNonEmpty(message) ?? SongFixWords.serverUnreachable
            next.phase = .optionsFailed(message: reason)
            next.errorMessage = reason
            return next
        case .retryOptions(let online):
            guard target != nil else { return self }
            switch phase {
            case .offline, .optionsFailed:
                next.phase = online ? .loadingOptions : .offline
                next.errorMessage = nil
                return next
            default:
                return self
            }
        case .selectIssue(let issue):
            guard phase == .chooser else { return self }
            next.selectedIssue = issue
            if issue != .wrongVersion {
                next.selectedMismatch = nil
            }
            next.errorMessage = nil
            return next
        case .selectMismatch(let kind):
            guard phase == .chooser else { return self }
            next.selectedIssue = .wrongVersion
            next.selectedMismatch = kind
            next.errorMessage = nil
            return next
        case .setRequestNote(let note):
            guard phase == .chooser else { return self }
            next.requestNote = note
            return next
        case .submitPutBack:
            guard canPutBack else { return self }
            next.phase = .submitting(action: .putBack)
            next.errorMessage = nil
            next.pollNotice = nil
            next.shouldReloadPlayback = false
            next.reloadConsumed = false
            return next
        case .submitPrimary:
            guard let action = primaryAction else { return self }
            next.phase = .submitting(action: action)
            next.errorMessage = nil
            next.pollNotice = nil
            next.shouldReloadPlayback = false
            next.reloadConsumed = false
            return next
        case .submitManualPick:
            guard canPickManually else { return self }
            next.phase = .submitting(action: .replace)
            next.errorMessage = nil
            next.pollNotice = nil
            next.shouldReloadPlayback = false
            next.reloadConsumed = false
            return next
        case .fixAccepted(let snap):
            switch phase {
            case .submitting(let action):
                next.pollAttempts = 0
                next.elapsedPollSeconds = 0
                next.applySnapshot(snap, submittedAction: action)
                return next
            case .running:
                next.pollAttempts = 0
                next.elapsedPollSeconds = 0
                next.applySnapshot(snap)
                return next
            default:
                return self
            }
        case .fixFailed(let message):
            switch phase {
            case .submitting, .running:
                let reason = trimmedNonEmpty(message) ?? SongFixWords.serverUnreachable
                next.phase = .failed(message: reason)
                next.errorMessage = reason
                next.pollNotice = nil
                next.shouldReloadPlayback = false
                return next
            default:
                return self
            }
        case .pollTick(let elapsedSeconds):
            guard phase == .running else { return self }
            next.pollAttempts += 1
            next.elapsedPollSeconds += max(0, elapsedSeconds)
            if next.pollAttempts >= Self.maxPollAttempts || next.elapsedPollSeconds >= Self.maxPollDurationSeconds {
                next.pollNotice = SongFixWords.pollTimedOut
            }
            return next
        case .pollUpdated(let snap):
            guard phase == .running else { return self }
            if let currentId = snapshot?.fixId, !currentId.isEmpty, !snap.fixId.isEmpty, snap.fixId != currentId {
                return self
            }
            next.pollNotice = nil
            next.applySnapshot(snap)
            return next
        case .pollFailed(let message):
            guard phase == .running else { return self }
            next.pollNotice = trimmedNonEmpty(message) ?? SongFixWords.lostConnectionCheckingAgain
            return next
        case .consumeReload:
            next.reloadConsumed = true
            next.shouldReloadPlayback = false
            return next
        case .backToChooser:
            guard options != nil else { return self }
            switch phase {
            case .notFound, .failed, .done, .requested, .manualPickReady:
                next.phase = .chooser
                next.errorMessage = nil
                next.pollNotice = nil
                return next
            default:
                return self
            }
        case .streamVersions(let streamEvent):
            guard phase == .streamPicker else { return self }
            let updated = streamVersions.on(streamEvent)
            if updated == .closed {
                return .closed
            }
            next.streamVersions = updated
            return next
        case .close:
            return .closed
        }
    }

    private mutating func applySnapshot(_ snap: SongFixSnapshot, submittedAction: SongFixAction? = nil) {
        snapshot = snap
        if let searchId = trimmedNonEmpty(snap.searchId) {
            phase = .manualPickReady(searchId: searchId)
            pollNotice = nil
            errorMessage = nil
            shouldReloadPlayback = false
        } else if snap.isRequested || (submittedAction == .requestFix && snap.isDone) {
            phase = .requested
            pollNotice = nil
            errorMessage = nil
            shouldReloadPlayback = false
        } else if snap.isDone {
            phase = .done
            pollNotice = nil
            errorMessage = nil
            shouldReloadPlayback = !reloadConsumed && snap.reloadMode != .none
        } else if snap.isNotFound {
            let reason = trimmedNonEmpty(snap.detail) ?? SongFixWords.notFoundDefault
            phase = .notFound(message: reason)
            pollNotice = nil
            errorMessage = nil
            shouldReloadPlayback = false
        } else if snap.isActive, trimmedNonEmpty(snap.fixId) != nil {
            phase = .running
            errorMessage = nil
            shouldReloadPlayback = false
        } else {
            let reason = trimmedNonEmpty(snap.detail) ?? SongFixWords.fixFailedDefault
            phase = .failed(message: reason)
            pollNotice = nil
            errorMessage = reason
            shouldReloadPlayback = false
        }
    }
}

private func trimmedNonEmpty(_ text: String?) -> String? {
    guard let text else { return nil }
    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? nil : trimmed
}

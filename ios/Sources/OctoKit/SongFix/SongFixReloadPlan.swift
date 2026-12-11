import Foundation

public struct SongFixQueueEntry: Sendable, Equatable {
    public var id: String
    public var entryId: String
    public var songId: String
    public var sourceId: String?
    public var uri: String
    public var mimeType: String?
    public var bitrate: Int?

    public init(
        id: String,
        entryId: String,
        songId: String,
        sourceId: String? = nil,
        uri: String,
        mimeType: String? = nil,
        bitrate: Int? = nil
    ) {
        self.id = id
        self.entryId = entryId
        self.songId = songId
        self.sourceId = sourceId
        self.uri = uri
        self.mimeType = mimeType
        self.bitrate = bitrate
    }

    public init(queueItem: QueueItem, sourceId: String? = nil, resolvedSongId: String? = nil) {
        let parsed = parseStreamUri(queueItem.uri)
        let songId: String = if let resolvedSongId, !resolvedSongId.isEmpty {
            resolvedSongId
        } else if let parsed {
            parsed.serverId
        } else if let song = queueItem.song {
            findServerId(song.id)
        } else {
            findServerId(queueItem.trackId)
        }
        self.id = queueItem.id
        self.entryId = queueItem.entryId ?? queueItem.id
        self.songId = songId
        self.sourceId = parsed?.sourceId ?? sourceId
        self.uri = queueItem.uri
        self.mimeType = parsed?.mimeType ?? queueItem.fileMime ?? queueItem.mimeType
        self.bitrate = parsed?.bitrate ?? queueItem.song?.bitRate
    }

    public var isFileUri: Bool {
        uri.lowercased().hasPrefix("file://")
    }

    public var isStreamUri: Bool {
        parseStreamUri(uri) != nil
    }

    public static func derivedSourceId(for trackId: String) -> String? {
        if trackId.hasPrefix("device:") || isOpenedFile(trackId) {
            return deviceSource
        }
        guard trackId.hasPrefix("server:") else { return nil }
        let rest = trackId.dropFirst("server:".count)
        guard let firstColon = rest.firstIndex(of: ":") else { return nil }
        let host = rest[..<firstColon]
        guard !host.isEmpty else { return nil }
        let afterHost = rest[rest.index(after: firstColon)...]
        if let secondColon = afterHost.firstIndex(of: ":") {
            let maybePort = afterHost[..<secondColon]
            if !maybePort.isEmpty && maybePort.allSatisfy({ $0.isASCII && $0.isNumber }) {
                return "server:\(host):\(maybePort)"
            }
        }
        return "server:\(host)"
    }

    public static func matchOfflineDownload(
        fileUri: String,
        sourceId: String,
        downloads: [KeptDownload],
        offlineFolderPath: String,
        candidateServerIds: [String]
    ) -> String? {
        guard !sourceId.isEmpty, let url = URL(string: fileUri), url.isFileURL else { return nil }
        let filePath = url.standardizedFileURL.path
        if let match = downloads.first(where: {
            $0.sourceId == sourceId
                && !$0.path.isEmpty
                && URL(fileURLWithPath: $0.path).standardizedFileURL.path == filePath
        }) {
            return match.serverId
        }
        let normalizedFolder = URL(fileURLWithPath: offlineFolderPath).standardizedFileURL.path
        let folderPrefix = normalizedFolder.hasSuffix("/") ? normalizedFolder : normalizedFolder + "/"
        guard filePath.hasPrefix(folderPrefix) else { return nil }
        let stem = url.deletingPathExtension().lastPathComponent
        for candidate in candidateServerIds where !candidate.isEmpty {
            let tag = String(Hashes.sha1Hex("\(sourceId)|\(candidate)").prefix(8))
            if stem.hasSuffix("[\(tag)]") || stem.hasSuffix("[\(tag)~s]") {
                return candidate
            }
        }
        return nil
    }

    public static func resolve(
        queueItems: [QueueItem],
        sourceId: String?,
        offlineServerIdsByEntryId: [String: String] = [:]
    ) -> [SongFixQueueEntry] {
        queueItems.compactMap { item in
            if let parsed = parseStreamUri(item.uri) {
                return SongFixQueueEntry(
                    queueItem: item,
                    sourceId: parsed.sourceId,
                    resolvedSongId: parsed.serverId
                )
            }
            let entryKey = item.entryId ?? item.id
            if item.uri.lowercased().hasPrefix("file://") {
                if let offlineSongId = offlineServerIdsByEntryId[entryKey], !offlineSongId.isEmpty {
                    return SongFixQueueEntry(
                        queueItem: item,
                        sourceId: sourceId ?? derivedSourceId(for: item.trackId),
                        resolvedSongId: offlineSongId
                    )
                }
                let derived = derivedSourceId(for: item.trackId)
                guard let derived, derived != deviceSource, sourceId == nil || derived == sourceId else {
                    return nil
                }
                return SongFixQueueEntry(
                    queueItem: item,
                    sourceId: derived,
                    resolvedSongId: nil
                )
            }
            return SongFixQueueEntry(
                queueItem: item,
                sourceId: derivedSourceId(for: item.trackId),
                resolvedSongId: nil
            )
        }
    }
}

public struct SongFixQueueRewrite: Sendable, Equatable {
    public var entryId: String
    public var songId: String
    public var previousUri: String
    public var updatedRef: StreamRef
    public var updatedUri: String

    public init(
        entryId: String,
        songId: String,
        previousUri: String,
        updatedRef: StreamRef,
        updatedUri: String
    ) {
        self.entryId = entryId
        self.songId = songId
        self.previousUri = previousUri
        self.updatedRef = updatedRef
        self.updatedUri = updatedUri
    }
}

public struct SongFixReloadPlan: Sendable, Equatable {
    public var rewrittenEntries: [SongFixQueueRewrite]
    public var rewrittenEntryIds: [String]
    public var forgetReadsEntryIds: [String]
    public var invalidateSpareDeck: Bool
    public var refreshFollowing: Bool
    public var reloadCurrent: Bool
    public var currentEntryToReload: String?
    public var preservePlaybackState: Bool
    public var preservePosition: Bool
    public var dropCacheSongIds: Set<String>
    public var refetchOfflineSongIds: Set<String>

    public init(
        rewrittenEntries: [SongFixQueueRewrite],
        rewrittenEntryIds: [String],
        forgetReadsEntryIds: [String],
        invalidateSpareDeck: Bool,
        refreshFollowing: Bool,
        reloadCurrent: Bool,
        currentEntryToReload: String?,
        preservePlaybackState: Bool,
        preservePosition: Bool,
        dropCacheSongIds: Set<String>,
        refetchOfflineSongIds: Set<String>
    ) {
        self.rewrittenEntries = rewrittenEntries
        self.rewrittenEntryIds = rewrittenEntryIds
        self.forgetReadsEntryIds = forgetReadsEntryIds
        self.invalidateSpareDeck = invalidateSpareDeck
        self.refreshFollowing = refreshFollowing
        self.reloadCurrent = reloadCurrent
        self.currentEntryToReload = currentEntryToReload
        self.preservePlaybackState = preservePlaybackState
        self.preservePosition = preservePosition
        self.dropCacheSongIds = dropCacheSongIds
        self.refetchOfflineSongIds = refetchOfflineSongIds
    }

    public static func plan(
        queue: [SongFixQueueEntry],
        currentEntryId: String?,
        nextEntryId: String? = nil,
        preloadedEntryId: String? = nil,
        wasPlaying: Bool,
        fixedSongIds: Set<String>,
        reloadMode: FixReloadMode,
        sourceId: String? = nil,
        keptOfflineSongIds: Set<String>? = nil
    ) -> SongFixReloadPlan {
        let preservePosition = reloadMode == .keepPosition
        guard !fixedSongIds.isEmpty else {
            return SongFixReloadPlan(
                rewrittenEntries: [],
                rewrittenEntryIds: [],
                forgetReadsEntryIds: [],
                invalidateSpareDeck: false,
                refreshFollowing: false,
                reloadCurrent: false,
                currentEntryToReload: nil,
                preservePlaybackState: wasPlaying,
                preservePosition: preservePosition,
                dropCacheSongIds: [],
                refetchOfflineSongIds: []
            )
        }

        var rewrittenEntries: [SongFixQueueRewrite] = []
        var rewrittenEntryIds: [String] = []
        var currentMatchesFixed = false

        for entry in queue {
            let parsed = parseStreamUri(entry.uri)
            if let sourceId {
                if let parsed {
                    let entrySource = parsed.sourceId ?? entry.sourceId
                    if let entrySource, entrySource != sourceId {
                        continue
                    }
                } else if entry.isFileUri {
                    guard entry.sourceId == sourceId else {
                        continue
                    }
                } else {
                    continue
                }
            }

            let matchedSongId: String?
            if let parsed, fixedSongIds.contains(parsed.serverId) {
                matchedSongId = parsed.serverId
            } else if fixedSongIds.contains(entry.songId) {
                matchedSongId = entry.songId
            } else {
                matchedSongId = nil
            }
            guard let matchedSongId else { continue }

            let updatedRef: StreamRef
            if let parsed {
                updatedRef = parsed.restarted()
            } else if entry.isFileUri {
                updatedRef = StreamRef(
                    sourceId: entry.sourceId ?? sourceId,
                    serverId: matchedSongId,
                    mimeType: entry.mimeType,
                    bitrate: entry.bitrate,
                    pinned: nil,
                    size: nil,
                    restarts: 0
                ).restarted()
            } else {
                continue
            }

            let rewrite = SongFixQueueRewrite(
                entryId: entry.entryId,
                songId: matchedSongId,
                previousUri: entry.uri,
                updatedRef: updatedRef,
                updatedUri: streamUri(updatedRef)
            )
            rewrittenEntries.append(rewrite)
            rewrittenEntryIds.append(entry.entryId)
            if entry.entryId == currentEntryId {
                currentMatchesFixed = true
            }
        }

        let rewrittenSet = Set(rewrittenEntryIds)
        let nonCurrentRewritten = Set(rewrittenEntryIds.filter { $0 != currentEntryId })
        let preloadedHit = preloadedEntryId.map { rewrittenSet.contains($0) } ?? false
        let nextHit = nextEntryId.map { (reloadMode == .none ? rewrittenSet : nonCurrentRewritten).contains($0) } ?? false
        let invalidateSpareDeck = preloadedHit || nextHit
        let reloadCurrent = currentMatchesFixed && reloadMode != .none
        let refetchIds = keptOfflineSongIds.map { fixedSongIds.intersection($0) } ?? fixedSongIds

        return SongFixReloadPlan(
            rewrittenEntries: rewrittenEntries,
            rewrittenEntryIds: rewrittenEntryIds,
            forgetReadsEntryIds: rewrittenEntryIds,
            invalidateSpareDeck: invalidateSpareDeck,
            refreshFollowing: invalidateSpareDeck,
            reloadCurrent: reloadCurrent,
            currentEntryToReload: reloadCurrent ? currentEntryId : nil,
            preservePlaybackState: wasPlaying,
            preservePosition: preservePosition,
            dropCacheSongIds: fixedSongIds,
            refetchOfflineSongIds: refetchIds
        )
    }

    @discardableResult
    public func applyCacheEviction(
        sourceId: String,
        index: inout StreamCacheIndex,
        fence: inout StreamWriteFence
    ) -> [String] {
        var droppedKeys: [String] = []
        for songId in dropCacheSongIds.sorted() {
            fence.bump(sourceId: sourceId, serverId: songId)
            droppedKeys.append(contentsOf: index.dropSong(sourceId: sourceId, serverId: songId))
        }
        return droppedKeys
    }

    @discardableResult
    public func invalidateOfflineDownloads(
        sourceId: String,
        in catalog: CatalogStore
    ) async throws -> [String] {
        var stalePaths: [String] = []
        var updatedRows: [KeptDownload] = []
        for songId in refetchOfflineSongIds.sorted() {
            guard var kept = try await catalog.download(sourceId, songId) else { continue }
            if !kept.path.isEmpty {
                stalePaths.append(kept.path)
            }
            kept.path = ""
            kept.sizeBytes = 0
            kept.fileSize = nil
            kept.state = .queued
            kept.progress = 0
            updatedRows.append(kept)
        }
        if !updatedRows.isEmpty {
            try await catalog.upsertDownloads(updatedRows)
        }
        return stalePaths
    }
}

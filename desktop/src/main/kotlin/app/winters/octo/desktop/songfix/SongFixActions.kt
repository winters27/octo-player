package app.winters.octo.desktop.songfix

import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.NoticeAction
import app.winters.octo.desktop.audio.LOCAL_PREFIX
import app.winters.octo.desktop.audio.genreOf
import app.winters.octo.desktop.audio.serverSongId
import app.winters.octo.desktop.catchUp
import app.winters.octo.desktop.library.evictCoverCaches
import app.winters.octo.desktop.library.isOutsideSong
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.desktop.system.isOpenedFile
import app.winters.octo.desktop.versions.filesChanged
import app.winters.octo.desktop.versions.listsStreamVersions
import app.winters.octo.playback.isRadio
import app.winters.octo.songfix.SongFixSheetState
import app.winters.octo.songfix.SongFixTarget
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.songfix.offersSongFix
import app.winters.octo.songfix.songFixReloadDecision
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.LIBRARY_ACTION_COVER
import app.winters.octo.subsonic.LIBRARY_ACTION_REMOVE
import app.winters.octo.subsonic.LIBRARY_ACTION_RESTORE
import app.winters.octo.subsonic.LIBRARY_ACTION_RETAG
import app.winters.octo.subsonic.LIBRARY_ACTION_UNDO
import app.winters.octo.subsonic.LibraryActionState
import app.winters.octo.subsonic.LibraryActions
import app.winters.octo.subsonic.ReloadMode
import app.winters.octo.subsonic.SONG_FIX_ACTION_PUT_BACK
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SongTag
import app.winters.octo.subsonic.SubsonicException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val OCTO_MANAGE_EXTENSION = "octoManage"

const val ADMIN_ACTION_EDIT_TAGS = "Edit tags..."
const val ADMIN_ACTION_FIX_COVER = "Fix cover art"
const val ADMIN_ACTION_MOVE_TO_TRASH = "Move to Trash"

val AppState.listsSongFix: Boolean
    get() = connection?.supports(SONG_FIX_EXTENSION) == true

val AppState.listsOctoManage: Boolean
    get() = connection?.supports(OCTO_MANAGE_EXTENSION) == true

fun isOctoLibraryAdmin(
    supportsManage: Boolean,
    familyRole: FamilyRole?,
    healthActions: LibraryActions?,
    userAdminRole: Boolean?,
): Boolean {
    if (!supportsManage) return false
    val isAdmin = when {
        userAdminRole != null -> userAdminRole
        healthActions != null && healthActions.adminKnown -> healthActions.admin
        else -> false
    }
    if (!isAdmin) return false
    return familyRole == null || familyRole == FamilyRole.Owner || familyRole == FamilyRole.Unmanaged
}

val AppState.isOctoLibraryAdmin: Boolean
    get() = isOctoLibraryAdmin(
        supportsManage = listsOctoManage,
        familyRole = family.me?.role,
        healthActions = health.actions,
        userAdminRole = serverFacts.user?.adminRole,
    )

fun AppState.offersSongFixFor(song: Song?, outsideHint: Boolean? = null): Boolean {
    if (song == null || connection == null) return false
    if (isOpenedFile(song.id) || song.id.startsWith(LOCAL_PREFIX)) return false
    if (isRadio(song.id)) return false
    val landed = fetches?.landedId(song.id)
    val outside = outsideHint ?: isOutsideSong(song, library?.index, canFetch = fetches != null)
    val isFind = outside && landed == null
    return offersSongFix(
        hasServerCopy = !isFind,
        isFind = isFind,
        isLiveRadio = false,
        familyMe = family.me,
        hasSongFixExtension = listsSongFix,
        hasStreamVersionsExtension = listsStreamVersions,
        savesOutside = outsideMusic.savesOutside,
    )
}

fun AppState.offersOctoAdminLibraryActions(song: Song?, outsideHint: Boolean? = null): Boolean {
    if (!isOctoLibraryAdmin || song == null) return false
    if (isOpenedFile(song.id) || song.id.startsWith(LOCAL_PREFIX) || isRadio(song.id)) return false
    val landed = fetches?.landedId(song.id)
    val outside = outsideHint ?: isOutsideSong(song, library?.index, canFetch = fetches != null)
    return !outside || landed != null
}

fun AppState.offersOctoAdminLibraryActions(songs: List<Song>): Boolean {
    if (!isOctoLibraryAdmin || songs.isEmpty()) return false
    val index = library?.index
    val canFetch = fetches != null
    return songs.all { song ->
        !isOpenedFile(song.id) &&
            !song.id.startsWith(LOCAL_PREFIX) &&
            !isRadio(song.id) &&
            (!isOutsideSong(song, index, canFetch) || fetches?.landedId(song.id) != null)
    }
}

fun AppState.effectiveLibrarySongId(song: Song): String = fetches?.landedId(song.id) ?: song.id

fun AppState.currentServerSongId(): String? {
    val song = player.state.value.current?.song ?: return null
    return serverSongId(song) { fetches?.landedId(it) }
}

fun AppState.evictAndReloadSong(songId: String, reloadMode: ReloadMode, revision: String? = null): Job {
    val currentServerId = currentServerSongId()
    val rawCurrentId = player.state.value.current?.song?.id
    val matchedCurrentId = if (currentServerId == songId || rawCurrentId == songId) songId else currentServerId
    val decision = songFixReloadDecision(
        fixedSongId = songId,
        currentlyPlayingSongId = matchedCurrentId,
        reloadMode = reloadMode,
        revision = revision,
    )
    val handledIds = if (rawCurrentId != null && currentServerId == songId && rawCurrentId != songId) {
        setOf(songId, rawCurrentId)
    } else {
        setOf(songId)
    }
    versions.noteHandled(handledIds)
    val job = offline.invalidateAndRefetch(songId) {
        filesChanged(setOf(songId))
        if (decision.shouldReload) {
            player.reloadCurrent(preservePosition = decision.preservePosition)
        }
    }
    versions.refreshSoon()
    return job
}

internal fun AppState.handleSongFixDone(target: SongFixTarget, done: SongFixSheetState.Done) {
    val fixedId = done.snapshot.id.ifBlank { target.songId }
    evictAndReloadSong(fixedId, done.snapshot.reloadMode, done.snapshot.revision)
    catchUp()
    if (done.wasPutBack) {
        passingNotice(SongFixWords.PUT_BACK_DONE)
    } else {
        val words = SongFixWords.replacedToast(target.title)
        val action = if (done.snapshot.putBackAvailable) {
            NoticeAction(words, SongFixWords.UNDO) { putBackSong(fixedId, target.title) }
        } else {
            null
        }
        passingNotice(words, action)
    }
}

fun coverAliasesForSong(song: Song): List<String> = buildList {
    add(song.id)
    song.coverArt?.takeIf(String::isNotBlank)?.let(::add)
    add("mf-${song.id}")
    song.albumId?.takeIf(String::isNotBlank)?.let { albumId ->
        add(albumId)
        add("al-$albumId")
    }
}.distinct()

fun AppState.evictSongCoverCaches(song: Song) {
    val aliases = coverAliasesForSong(song)
    evictCoverCaches(coverImages?.invoke(), connection?.client?.primaryUrl?.host, aliases)
    val playing = player.state.value.current?.song
    if (playing != null && (playing.id == song.id || (song.albumId != null && playing.albumId == song.albumId))) {
        washCovers.clear()
    }
}

fun AppState.evictSongCoverCachesById(songId: String) {
    val indexed = library?.index?.songs?.firstOrNull { it.id == songId }
    if (indexed != null) {
        evictSongCoverCaches(indexed)
        return
    }
    val playing = player.state.value.current?.song?.takeIf { it.id == songId }
    if (playing != null) {
        evictSongCoverCaches(playing)
        return
    }
    val aliases = listOf(songId, "mf-$songId")
    evictCoverCaches(coverImages?.invoke(), connection?.client?.primaryUrl?.host, aliases)
}

fun AppState.putBackSong(songId: String, title: String) {
    val client = connection?.client ?: return
    scope.launch {
        try {
            val snapshot = withContext(Dispatchers.IO) {
                client.fixSong(id = songId, action = SONG_FIX_ACTION_PUT_BACK)
            }
            if (snapshot.isDone) {
                val targetId = snapshot.id.ifBlank { songId }
                evictAndReloadSong(targetId, snapshot.reloadMode, snapshot.revision)
                catchUp()
                passingNotice(SongFixWords.PUT_BACK_DONE)
            } else {
                passingNotice(snapshot.detail?.takeIf(String::isNotBlank) ?: SongFixWords.FAILED_DETAIL)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubsonicException) {
            passingNotice(e.userMessage())
        } catch (e: Exception) {
            passingNotice(SongFixWords.SERVER_UNREACHABLE)
        }
    }
}

fun AppState.fixSongCover(song: Song) {
    val client = connection?.client ?: return
    val targetId = effectiveLibrarySongId(song)
    val targetSong = if (targetId == song.id) song else song.copy(id = targetId)
    scope.launch {
        try {
            val result = withContext(Dispatchers.IO) {
                client.libraryAction(targetId, LIBRARY_ACTION_COVER)
            }
            when (result.outcome) {
                LibraryActionState.Applied -> {
                    evictSongCoverCaches(targetSong)
                    catchUp()
                    val words = "Updated cover art for ${song.title}"
                    passingNotice(
                        words,
                        NoticeAction(words, SongFixWords.UNDO) {
                            undoLibraryAction(targetSong, "Restored previous cover art for ${song.title}", evictCover = true)
                        },
                    )
                }
                LibraryActionState.Skipped -> passingNotice(result.detail?.takeIf(String::isNotBlank) ?: "Cover art already up to date.")
                else -> passingNotice(result.detail?.takeIf(String::isNotBlank) ?: "Could not update cover art.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubsonicException) {
            passingNotice(e.userMessage())
        } catch (e: Exception) {
            passingNotice(SongFixWords.SERVER_UNREACHABLE)
        }
    }
}

fun AppState.undoLibraryAction(song: Song, successWords: String, evictCover: Boolean = false) {
    val client = connection?.client ?: return
    val targetId = effectiveLibrarySongId(song)
    val targetSong = if (targetId == song.id) song else song.copy(id = targetId)
    scope.launch {
        try {
            val result = withContext(Dispatchers.IO) {
                client.libraryAction(targetId, LIBRARY_ACTION_UNDO)
            }
            if (result.outcome == LibraryActionState.Applied) {
                if (evictCover) evictSongCoverCaches(targetSong)
                catchUp()
                passingNotice(successWords)
            } else {
                passingNotice(result.detail?.takeIf(String::isNotBlank) ?: "Could not undo change.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubsonicException) {
            passingNotice(e.userMessage())
        } catch (e: Exception) {
            passingNotice(SongFixWords.SERVER_UNREACHABLE)
        }
    }
}

fun AppState.moveSongsToTrash(songs: List<Song>) {
    val client = connection?.client ?: return
    if (songs.isEmpty()) return
    val targets = songs.map { it.copy(id = effectiveLibrarySongId(it)) }
    scope.launch {
        val moved = mutableListOf<Song>()
        var failedCount = 0
        var failure: String? = null
        for (song in targets) {
            try {
                val result = withContext(Dispatchers.IO) {
                    client.libraryAction(song.id, LIBRARY_ACTION_REMOVE)
                }
                if (result.outcome == LibraryActionState.Applied) {
                    moved += song
                } else {
                    failedCount++
                    failure = result.detail?.takeIf(String::isNotBlank) ?: "Could not move ${song.title} to Trash."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubsonicException) {
                failedCount++
                failure = e.userMessage()
            } catch (e: Exception) {
                failedCount++
                failure = SongFixWords.SERVER_UNREACHABLE
            }
        }
        if (moved.isNotEmpty()) {
            catchUp()
            val movedWords = if (moved.size == 1) {
                "Moved ${moved.single().title} to Trash"
            } else {
                "Moved ${moved.size} songs to Trash"
            }
            val words = if (failedCount > 0) {
                val failWords = if (failedCount == 1) "1 could not be moved" else "$failedCount could not be moved"
                "$movedWords. $failWords."
            } else {
                movedWords
            }
            passingNotice(
                words,
                NoticeAction(words, SongFixWords.UNDO) {
                    restoreSongsFromTrash(moved)
                },
            )
            if (failedCount > 0 && failure != null) {
                noticeDetail = failure
            }
        } else if (failure != null) {
            passingNotice(failure)
        }
    }
}

fun AppState.restoreSongsFromTrash(songs: List<Song>) {
    val client = connection?.client ?: return
    if (songs.isEmpty()) return
    scope.launch {
        val restoredSongs = mutableListOf<Song>()
        var failedCount = 0
        var failure: String? = null
        for (song in songs) {
            try {
                val result = withContext(Dispatchers.IO) {
                    client.libraryAction(song.id, LIBRARY_ACTION_RESTORE)
                }
                if (result.outcome == LibraryActionState.Applied) {
                    restoredSongs += song
                } else {
                    failedCount++
                    failure = result.detail?.takeIf(String::isNotBlank) ?: "Could not restore ${song.title}."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubsonicException) {
                failedCount++
                failure = e.userMessage()
            } catch (e: Exception) {
                failedCount++
                failure = SongFixWords.SERVER_UNREACHABLE
            }
        }
        if (restoredSongs.isNotEmpty()) {
            catchUp()
            val restoredWords = if (restoredSongs.size == 1) {
                "Restored ${restoredSongs.first().title} from Trash"
            } else {
                "Restored ${restoredSongs.size} songs from Trash"
            }
            val words = if (failedCount > 0) {
                val failWords = if (failedCount == 1) "1 could not be restored" else "$failedCount could not be restored"
                "$restoredWords. $failWords."
            } else {
                restoredWords
            }
            passingNotice(words)
            if (failedCount > 0 && failure != null) {
                noticeDetail = failure
            }
        } else if (failure != null) {
            passingNotice(failure)
        }
    }
}

data class TagDraft(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val genre: String = "",
    val year: String = "",
    val track: String = "",
    val disc: String = "",
)

fun tagDraftOf(song: Song): TagDraft = TagDraft(
    title = song.title,
    artist = song.displayArtist ?: song.artist.orEmpty(),
    album = song.album.orEmpty(),
    albumArtist = song.displayAlbumArtist?.takeIf(String::isNotBlank)
        ?: song.albumArtists.map(ArtistRef::name).filter(String::isNotBlank).joinToString(", "),
    genre = genreOf(song).orEmpty(),
    year = song.year?.takeIf { it > 0 }?.toString().orEmpty(),
    track = song.track?.takeIf { it > 0 }?.toString().orEmpty(),
    disc = song.discNumber?.takeIf { it > 0 }?.toString().orEmpty(),
)

fun computeTagEdits(initial: TagDraft, current: TagDraft): Map<String, String> = buildMap {
    fun putIfChanged(tag: String, before: String, after: String) {
        val cleanBefore = before.trim()
        val cleanAfter = after.trim()
        if (cleanAfter != cleanBefore) put(tag, cleanAfter)
    }
    putIfChanged(SongTag.TITLE, initial.title, current.title)
    putIfChanged(SongTag.ARTIST, initial.artist, current.artist)
    putIfChanged(SongTag.ALBUM, initial.album, current.album)
    putIfChanged(SongTag.ALBUM_ARTIST, initial.albumArtist, current.albumArtist)
    putIfChanged(SongTag.GENRE, initial.genre, current.genre)
    putIfChanged(SongTag.YEAR, initial.year, current.year)
    putIfChanged(SongTag.TRACK, initial.track, current.track)
    putIfChanged(SongTag.DISC, initial.disc, current.disc)
}

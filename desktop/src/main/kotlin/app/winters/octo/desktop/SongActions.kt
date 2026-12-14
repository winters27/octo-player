package app.winters.octo.desktop

import app.winters.octo.desktop.library.LibraryIndex
import app.winters.octo.desktop.library.artistPlayAlbums
import app.winters.octo.desktop.library.creditedSongs
import app.winters.octo.desktop.library.libraryOnlySongs
import app.winters.octo.desktop.library.outsideIds
import app.winters.octo.desktop.library.sortAlbums
import app.winters.octo.desktop.queue.mixAutoplaySongs
import app.winters.octo.desktop.queue.radioName
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.playback.AUTOPLAY_BATCH
import app.winters.octo.playback.QueueSource
import app.winters.octo.radio.ALL_NEW_EMPTY_NOTICE
import app.winters.octo.radio.ALL_NEW_SHORTFALL_NOTICE
import app.winters.octo.radio.ActiveRadioSession
import app.winters.octo.radio.DualBucketCache
import app.winters.octo.radio.LIBRARY_ONLY_EMPTY_NOTICE
import app.winters.octo.radio.RadioInput
import app.winters.octo.radio.RadioSessionKind
import app.winters.octo.radio.RadioTuning
import app.winters.octo.radio.clampDiscoveryPercent
import app.winters.octo.radio.effectiveDiscoveryPercent
import app.winters.octo.radio.firstRadioPicks
import app.winters.octo.radio.partitionUpcomingForRetune
import app.winters.octo.radio.radioMix
import app.winters.octo.radio.radioSong
import app.winters.octo.radio.retuneKeepsQueue
import app.winters.octo.sort.SortList
import app.winters.octo.subsonic.FAMILY_PLAYLISTS_EXTENSION
import app.winters.octo.subsonic.PLAYLIST_SONGS_EXTENSION
import app.winters.octo.subsonic.RADIO_FOLLOW_UP_EXTENSION
import app.winters.octo.subsonic.RADIO_FOLLOW_UP_VERSION
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.radioInParts
import app.winters.octo.subsonic.songsToRemove
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

// What the menus do beyond playing and queueing: ratings, radios, and
// taking songs out of a playlist or the queue. The same rules as the phone.

// How many songs a radio asks the server for, as the phone does.
const val RADIO_SONGS = 50

// Ratings, as the phone keeps them: 1 to 5 stars, 0 for none.

fun AppState.ratingOf(song: Song): Int = ratingOverrides[song.id] ?: cleanRating(song.userRating)

// Rates every song at once on screen, then on the server one by one. A
// song the server would not rate goes back to what it showed before.
fun AppState.setRating(songs: List<Song>, rating: Int) {
    val client = connection?.client ?: return
    val stars = cleanRating(rating)
    val ids = songs.map { it.id }.distinct()
    val before = ids.associateWith { ratingOverrides[it] }
    ids.forEach { putRatingOverride(it, stars) }
    scope.launch {
        var failure: SubsonicException? = null
        ids.forEach { id ->
            try {
                client.setRating(id, stars)
            } catch (e: SubsonicException) {
                failure = e
                if (ratingOverrides[id] == stars) {
                    val old = before[id]
                    if (old == null) removeRatingOverride(id) else putRatingOverride(id, old)
                }
            }
        }
        failure?.let { notice = "Couldn't change the rating: ${it.userMessage()}" }
    }
}

// A rating in range: 1 to 5 stars, anything else none.
fun cleanRating(rating: Int?): Int = rating?.takeIf { it in 1..5 } ?: 0

// Radios.

// Songs like the seed, as the radio adds them: never the seed again, and
// each song once.
fun radioPicks(seed: Song?, similar: List<Song>): List<Song> =
    similar.filter { it.id != seed?.id }.distinctBy { it.id }

// The song a radio for a list of songs starts from: the most played, or the
// first when none has been played, as the phone picks for an artist.
fun radioSeed(songs: List<Song>): Song? =
    songs.filter { (it.playCount ?: 0) > 0 }.maxByOrNull { it.playCount ?: 0 } ?: songs.firstOrNull()

// Octo's radio for the desktop: songs like `seeds`, after `first`, from the
// library and the server's `similar` (see radioMix), as the listener tuned
// it. When the radio finds nothing, the server's songs in its own order,
// only the library's when the listener asked for only their library.
fun radioSongs(
    first: Song,
    seeds: List<Song>,
    similar: List<Song>,
    index: LibraryIndex?,
    exclude: Set<String>,
    rating: (Song) -> Int,
    tuning: RadioTuning = RadioTuning(),
    now: Long = System.currentTimeMillis(),
    random: Random = Random.Default,
    before: List<Song> = listOf(first),
    count: Int = RADIO_SONGS,
): List<Song> {
    val known = HashMap<String, Song>()
    index?.songs?.forEach { known[it.id] = it }
    similar.forEach { known.putIfAbsent(it.id, it) }
    // The library's copy of a song the server suggested has no word of who suggested it.
    val suggestedBy = similar.mapNotNull { s -> s.octoSuggestedBy?.let { s.id to it } }.toMap()
    val outside = outsideIds(similar, index, canFetch = false)
    val ownedFromSimilar = similar.filter { it.id !in outside }
    val librarySongs = when {
        index == null -> ownedFromSimilar
        ownedFromSimilar.isEmpty() -> index.songs
        else -> {
            val unsyncedOwned = ownedFromSimilar.filter { !index.hasSong(it.id) }
            if (unsyncedOwned.isEmpty()) index.songs else index.songs + unsyncedOwned
        }
    }
    val mixed = radioMix(
        RadioInput(
            seeds = seeds.map { it.radioSong(rating(it)) },
            library = librarySongs.map { it.radioSong(rating(it)) },
            suggested = similar.map { it.radioSong(rating(it)) },
            before = before.map { it.radioSong(rating(it)) },
            exclude = exclude + first.id,
            now = now,
            tuning = tuning,
        ),
        count,
        random,
    ).mapNotNull { known[it.id] }
        .map { song -> suggestedBy[song.id]?.let { song.copy(octoSuggestedBy = it) } ?: song }
    return mixed.ifEmpty {
        val owned = librarySongs.mapTo(HashSet()) { it.id }
        radioPicks(first, similar).filter {
            it.id !in exclude && when (tuning.clampedDiscoveryPercent) {
                0 -> it.id in owned
                100 -> it.id !in owned
                else -> true
            }
        }
    }
}

internal fun partitionSuggestions(similar: List<Song>, index: LibraryIndex?): Pair<List<Song>, List<Song>> {
    val outside = outsideIds(similar, index, canFetch = false)
    return similar.partition { song -> song.id in outside && (index == null || !index.hasSong(song.id)) }
}

internal fun radioShortfallNotice(effectivePercent: Int, picks: List<Song>, targetCount: Int = RADIO_SONGS): String? =
    when (clampDiscoveryPercent(effectivePercent)) {
        100 -> when {
            picks.isEmpty() -> ALL_NEW_EMPTY_NOTICE
            picks.size < targetCount -> ALL_NEW_SHORTFALL_NOTICE
            else -> null
        }
        0 -> if (picks.isEmpty()) LIBRARY_ONLY_EMPTY_NOTICE else null
        else -> null
    }

// Plays the song now, then Octo's radio after it.
fun AppState.startRadio(seed: Song, overridePercent: Int? = null) =
    startRadioFrom(seed, listOf(seed), overridePercent = overridePercent)

// Plays `first` now, then songs like `seeds` after it once the server has
// answered; without an answer the library alone makes the radio. When
// nothing comes of either, the song keeps playing alone and one quiet line
// says so. Nothing is added if the listener has put on something else
// meanwhile. `exclude` keeps songs out, like the rest of an album.
fun AppState.startRadioFrom(
    first: Song,
    seeds: List<Song>,
    exclude: Set<String> = emptySet(),
    kind: RadioSessionKind = RadioSessionKind.SongRadio,
    similarSeedId: String = first.id,
    sourceName: String = radioName(first.title),
    overridePercent: Int? = null,
) {
    val client = connection?.client ?: return
    radioJob?.cancel()
    clearActiveRadioSession()
    val sessionId = ++radioSessionSeq
    val radio = QueueSource.Played(sourceName)
    radioStarting = true
    radioStandsDownTick.value = radioStandsDownTick.value + 1
    player.play(listOf(first), source = radio)
    val key = player.state.value.current?.key
    radioJob = scope.launch {
        try {
            finishRadioStart(client, first, seeds, exclude, kind, similarSeedId, sourceName, radio, key, sessionId, overridePercent)
        } finally {
            if (radioSessionSeq == sessionId) {
                radioStarting = false
                radioStandsDownTick.value = radioStandsDownTick.value + 1
            }
        }
    }
}

private suspend fun AppState.finishRadioStart(
    client: SubsonicClient,
    first: Song,
    seeds: List<Song>,
    exclude: Set<String>,
    kind: RadioSessionKind,
    similarSeedId: String,
    sourceName: String,
    radio: QueueSource,
    key: Long?,
    sessionId: Long,
    overridePercent: Int?,
) {
    val index = library?.index
    val libraryOnly = libraryOnlyNow
    val baseTuning = settings.current.playback.radioTuning
    val cleanOverride = overridePercent?.let(::clampDiscoveryPercent)
    val effectivePct = effectiveDiscoveryPercent(baseTuning.clampedDiscoveryPercent, cleanOverride, libraryOnly)
    val tuning = baseTuning.copy(discoveryPercent = effectivePct)
    val progressive = connection?.supports(RADIO_FOLLOW_UP_EXTENSION, RADIO_FOLLOW_UP_VERSION) == true
    val ours = { radioSessionSeq == sessionId && player.state.value.queue.any { it.key == key } }
    var firstPart: List<Song>? = null
    var queued: List<Song> = emptyList()
    val rest = try {
        client.radioInParts(similarSeedId, tuning.suggestions, effectivePct, progressive) { part, partial ->
            firstPart = part
            if (partial) {
                val picks = withContext(Dispatchers.Default) {
                    radioSongs(
                        first, seeds, libraryOnlySongs(part, index, libraryOnly), index, exclude, { ratingOf(it) }, tuning,
                        count = firstRadioPicks(RADIO_SONGS),
                    )
                }
                if (!ours()) throw CancellationException("Another radio or song took the queue")
                queued = picks
                if (picks.isNotEmpty()) player.addToQueue(picks, radio)
            }
        }
    } catch (e: SubsonicException) {
        null
    }
    val fetched = firstPart?.plus(rest.orEmpty())
    val rawSimilar = fetched.orEmpty()
    val similar = libraryOnlySongs(rawSimilar, index, libraryOnly)
    val cache = if (fetched != null) {
        val (fetchedOutside, fetchedLibrary) = partitionSuggestions(rawSimilar, index)
        DualBucketCache<Song>().recordServerFetch(effectivePct, fetchedOutside, fetchedLibrary) { it.id }
    } else {
        DualBucketCache()
    }
    val more = withContext(Dispatchers.Default) {
        radioSongs(
            first, seeds, similar, index, exclude + queued.map { it.id }, { ratingOf(it) }, tuning,
            before = listOf(first) + queued, count = RADIO_SONGS - queued.size,
        )
    }
    if (!ours()) return
    val picks = queued + more
    val shortfall = radioShortfallNotice(effectivePct, picks)
    if (picks.isEmpty()) {
        if (effectivePct == 100 || effectivePct == 0) {
            activeRadioSeeds = seeds
            activeRadioSource = radio
            activeRadioAnchorKey = key
            activeRadioSession = ActiveRadioSession(
                sessionId = sessionId,
                kind = kind,
                seedId = first.id,
                similarSeedId = similarSeedId,
                sourceName = sourceName,
                excludeIds = exclude,
                overridePercent = cleanOverride,
                appliedPercent = effectivePct,
                cache = cache,
                shortfallNotice = shortfall,
            )
        }
        notice = if (effectivePct == 100) ALL_NEW_EMPTY_NOTICE else "Couldn't find songs like ${first.title}"
        return
    }
    activeRadioSeeds = seeds
    activeRadioSource = radio
    activeRadioAnchorKey = key
    activeRadioSession = ActiveRadioSession(
        sessionId = sessionId,
        kind = kind,
        seedId = first.id,
        similarSeedId = similarSeedId,
        sourceName = sourceName,
        excludeIds = exclude,
        overridePercent = cleanOverride,
        appliedPercent = effectivePct,
        cache = cache,
        shortfallNotice = shortfall,
    )
    if (more.isNotEmpty()) player.addToQueue(more, radio)
}

// A radio for an artist: one of their songs, then songs like theirs. Their
// songs come from the library, else from the server's top songs.
fun AppState.startArtistRadio(artistId: String, name: String, overridePercent: Int? = null) {
    val connection = connection ?: return
    val client = connection.client
    val index = library?.index
    radioJob?.cancel()
    val sessionId = ++radioSessionSeq
    val cleanOverride = overridePercent?.let(::clampDiscoveryPercent)
    val sourceName = radioName(name)
    val radio = QueueSource.Played(sourceName)
    val indexed = index?.songs?.filter { song -> song.artistId == artistId || song.artists.any { it.id == artistId } }.orEmpty()
    var key = radioSeed(indexed)?.let { playRadioSeed(it, radio) }
    radioJob = scope.launch {
        try {
            val libraryOnly = libraryOnlyNow
            val baseTuning = settings.current.playback.radioTuning
            val effectivePct = effectiveDiscoveryPercent(baseTuning.clampedDiscoveryPercent, cleanOverride, libraryOnly)
            val tuning = baseTuning.copy(discoveryPercent = effectivePct)
            val own = indexed.ifEmpty {
                try {
                    val byId = connection.supports("topSongsByArtistId")
                    libraryOnlySongs(client.topSongs(name, RADIO_SONGS, if (byId) artistId else null), index, libraryOnly)
                } catch (e: SubsonicException) {
                    emptyList()
                }
            }
            val owned = index?.songs?.mapTo(HashSet()) { it.id }.orEmpty()
            val fromServer = { similar: List<Song> -> radioPicks(null, similar).firstOrNull { effectivePct != 0 || it.id in owned } }
            val seedsOf = { start: Song -> (listOf(start) + own.take(200)).distinctBy { it.id } }
            var opening = radioSeed(own)
            if (radioSessionSeq != sessionId) return@launch
            if (key == null) opening?.let { key = playRadioSeed(it, radio) }
            val ours = { radioSessionSeq == sessionId && player.state.value.queue.any { it.key == key } }
            val progressive = connection.supports(RADIO_FOLLOW_UP_EXTENSION, RADIO_FOLLOW_UP_VERSION)
            var firstPart: List<Song>? = null
            var queued: List<Song> = emptyList()
            val rest = try {
                client.radioInParts(artistId, tuning.suggestions, effectivePct, progressive) { part, partial ->
                    firstPart = part
                    if (!partial) return@radioInParts
                    val similar = libraryOnlySongs(part, index, libraryOnly)
                    val start = opening ?: fromServer(similar) ?: return@radioInParts
                    if (opening == null) {
                        opening = start
                        key = playRadioSeed(start, radio)
                    }
                    val picks = withContext(Dispatchers.Default) {
                        radioSongs(
                            start, seedsOf(start), similar + own, index, emptySet(), { ratingOf(it) }, tuning,
                            count = firstRadioPicks(RADIO_SONGS),
                        )
                    }
                    if (!ours()) throw CancellationException("Another radio or song took the queue")
                    queued = picks
                    if (picks.isNotEmpty()) player.addToQueue(picks, radio)
                }
            } catch (e: SubsonicException) {
                null
            }
            if (radioSessionSeq != sessionId) return@launch
            val fetched = firstPart?.plus(rest.orEmpty())
            val rawSimilar = fetched.orEmpty()
            val similar = libraryOnlySongs(rawSimilar, index, libraryOnly)
            val start = opening ?: fromServer(similar)
            if (start == null) {
                notice = if (effectivePct == 100) ALL_NEW_EMPTY_NOTICE else "Couldn't find songs like $name"
                return@launch
            }
            if (key == null) key = playRadioSeed(start, radio)
            if (!ours()) return@launch
            val seeds = seedsOf(start)
            val cache = if (fetched != null) {
                val (fetchedOutside, fetchedLibrary) = partitionSuggestions(rawSimilar, index)
                DualBucketCache<Song>().recordServerFetch(effectivePct, fetchedOutside, fetchedLibrary) { it.id }
            } else {
                DualBucketCache()
            }
            val more = withContext(Dispatchers.Default) {
                radioSongs(
                    start, seeds, similar + own, index, queued.mapTo(HashSet()) { it.id }, { ratingOf(it) }, tuning,
                    before = listOf(start) + queued, count = RADIO_SONGS - queued.size,
                )
            }
            if (!ours()) return@launch
            val picks = queued + more
            activeRadioSeeds = seeds
            activeRadioSource = radio
            activeRadioAnchorKey = key
            activeRadioSession = ActiveRadioSession(
                sessionId = sessionId,
                kind = RadioSessionKind.ArtistRadio,
                seedId = start.id,
                similarSeedId = artistId,
                sourceName = sourceName,
                excludeIds = emptySet(),
                overridePercent = cleanOverride,
                appliedPercent = effectivePct,
                cache = cache,
                shortfallNotice = radioShortfallNotice(effectivePct, picks),
            )
            if (more.isNotEmpty()) player.addToQueue(more, radio)
            if (picks.isEmpty() && effectivePct == 100) {
                notice = ALL_NEW_EMPTY_NOTICE
            }
        } finally {
            if (radioSessionSeq == sessionId) {
                radioStarting = false
                radioStandsDownTick.value = radioStandsDownTick.value + 1
            }
        }
    }
}

private fun AppState.playRadioSeed(first: Song, radio: QueueSource): Long? {
    activeRadioSession = null
    activeRadioSource = null
    activeRadioAnchorKey = null
    activeRadioSeeds = emptyList()
    radioStarting = true
    radioStandsDownTick.value = radioStandsDownTick.value + 1
    player.play(listOf(first), source = radio)
    return player.state.value.current?.key
}

// A radio for an album: its most played song, then songs like the album,
// leaving the rest of the album out.
fun AppState.startAlbumRadio(albumId: String, overridePercent: Int? = null) {
    radioJob?.cancel()
    val sessionId = ++radioSessionSeq
    radioJob = scope.launch {
        val songs = try {
            albumSongs(albumId)
        } catch (e: SubsonicException) {
            notice = "Couldn't start album radio: ${e.userMessage()}"
            return@launch
        }
        if (radioSessionSeq != sessionId) return@launch
        val first = radioSeed(songs)
        if (first == null) {
            notice = "Couldn't find songs for this album"
            return@launch
        }
        val client = connection?.client ?: return@launch
        val sourceName = radioName(first.title)
        val radio = QueueSource.Played(sourceName)
        activeRadioSession = null
        activeRadioSource = null
        activeRadioAnchorKey = null
        activeRadioSeeds = emptyList()
        radioStarting = true
        radioStandsDownTick.value = radioStandsDownTick.value + 1
        try {
            player.play(listOf(first), source = radio)
            val key = player.state.value.current?.key
            finishRadioStart(
                client = client,
                first = first,
                seeds = songs,
                exclude = songs.map { it.id }.toSet(),
                kind = RadioSessionKind.AlbumRadio,
                similarSeedId = first.id,
                sourceName = sourceName,
                radio = radio,
                key = key,
                sessionId = sessionId,
                overridePercent = overridePercent,
            )
        } finally {
            if (radioSessionSeq == sessionId) {
                radioStarting = false
                radioStandsDownTick.value = radioStandsDownTick.value + 1
            }
        }
    }
}

fun AppState.retuneActiveRadio(targetPercent: Int, isSessionOverride: Boolean = true) {
    val session = activeRadioSession ?: return
    val radioSource = activeRadioSource ?: return
    val libraryOnly = libraryOnlyNow
    val clampedTarget = clampDiscoveryPercent(targetPercent)
    val nextOverride = if (isSessionOverride) clampedTarget else session.overridePercent
    val effectivePct = effectiveDiscoveryPercent(
        globalDefaultPercent = settings.current.playback.radioDiscoveryPercent,
        sessionOverridePercent = nextOverride,
        libraryOnly = libraryOnly,
    )
    if (!session.needsRetune(effectivePct)) {
        if (nextOverride != session.overridePercent) {
            activeRadioSession = session.copy(overridePercent = nextOverride)
        }
        return
    }
    val nextGen = session.retuneGen + 1L
    val updated = session.copy(
        retuneGen = nextGen,
        overridePercent = nextOverride,
        isRetuning = true,
        retuneNotice = null,
    )
    activeRadioSession = updated
    radioStandsDownTick.value = radioStandsDownTick.value + 1
    radioJob?.cancel()
    val index = library?.index
    val client = connection?.client
    val baseTuning = settings.current.playback.radioTuning
    val tuning = baseTuning.copy(discoveryPercent = effectivePct)
    val seedsSnapshot = activeRadioSeeds
    radioJob = scope.launch {
        var cache = updated.cache
        var outsideFailed = false
        var libraryFailed = false
        fun keepsRadio(picked: Int): Boolean {
            if (!retuneKeepsQueue(outsideFailed, libraryFailed, picked, libraryOnly)) return false
            val live = activeRadioSession?.takeIf { it.sessionId == updated.sessionId && it.retuneGen == nextGen } ?: return true
            val kept = live.afterFailedRetune(session.overridePercent, settings.current.playback.radioDiscoveryPercent, cache)
            activeRadioSession = kept
            notice = kept.retuneNotice
            radioStandsDownTick.value = radioStandsDownTick.value + 1
            return true
        }
        if (client != null) {
            if (cache.needsOutsideFetch(effectivePct)) {
                val fetched = try {
                    client.similarSongs(updated.similarSeedId, tuning.suggestions, discoveryPercent = effectivePct)
                } catch (e: SubsonicException) {
                    null
                }
                if (fetched != null) {
                    val (out, lib) = partitionSuggestions(fetched, index)
                    cache = cache.recordServerFetch(effectivePct, out, lib) { it.id }
                } else {
                    outsideFailed = true
                    if (keepsRadio(picked = 0)) return@launch
                }
            }
            if (cache.needsLibraryFetch(effectivePct)) {
                val fetched = try {
                    client.similarSongs(updated.similarSeedId, tuning.suggestions, discoveryPercent = 0)
                } catch (e: SubsonicException) {
                    null
                }
                if (fetched != null) {
                    val (out, lib) = partitionSuggestions(fetched, index)
                    cache = cache.recordServerFetch(0, out, lib) { it.id }
                } else {
                    libraryFailed = true
                }
            }
        }
        val stateBefore = player.state.value
        val currentSong = stateBefore.current?.song
        val first = currentSong ?: seedsSnapshot.firstOrNull()
        if (first == null) {
            if (activeRadioSession?.sessionId == updated.sessionId && activeRadioSession?.retuneGen == nextGen) {
                activeRadioSession = activeRadioSession?.copy(isRetuning = false, cache = cache)
            }
            return@launch
        }
        val seeds = seedsSnapshot.ifEmpty { listOf(first) }
        val partition = partitionUpcomingForRetune(stateBefore.upcoming) { it.source == radioSource }
        val pinnedUpcoming = partition.leadingPinned + partition.trailingPinned
        val excludeIds = updated.excludeIds +
            stateBefore.played.map { it.song.id } +
            listOfNotNull(currentSong?.id) +
            pinnedUpcoming.map { it.song.id }
        val beforeSongs = (
            stateBefore.played.map { it.song } +
                listOfNotNull(currentSong) +
                partition.leadingPinned.map { it.song }
            ).takeLast(30)
        val cachedSuggestions = libraryOnlySongs(
            cache.suggestionsFor(effectivePct) { it.id },
            index,
            libraryOnly,
        )
        val picks = withContext(Dispatchers.Default) {
            if (updated.kind == RadioSessionKind.AutoplayRadio) {
                val anchors = stateBefore.played
                    .filter { it.source != QueueSource.Autoplay && it.song.id != first.id }
                    .map { it.song }
                    .takeLast(10)
                    .reversed()
                val recent = index?.history?.take(50)?.map { it.id }.orEmpty()
                val beforeNoTrailingSeed = beforeSongs.let { list ->
                    if (list.lastOrNull()?.id == first.id) list.dropLast(1) else list
                }
                mixAutoplaySongs(
                    seed = first,
                    skip = excludeIds + recent + first.id,
                    similar = cachedSuggestions,
                    index = index,
                    before = beforeNoTrailingSeed,
                    anchors = anchors,
                    rating = { ratingOf(it) },
                    tuning = tuning,
                )
            } else {
                radioSongs(
                    first = first,
                    seeds = seeds,
                    similar = cachedSuggestions,
                    index = index,
                    exclude = excludeIds,
                    rating = { ratingOf(it) },
                    tuning = tuning,
                    before = beforeSongs.ifEmpty { listOf(first) },
                )
            }
        }
        val live = activeRadioSession
        if (live == null || live.sessionId != updated.sessionId || live.retuneGen != nextGen) return@launch
        if (keepsRadio(picks.size)) return@launch
        val targetCount = if (updated.kind == RadioSessionKind.AutoplayRadio) AUTOPLAY_BATCH else RADIO_SONGS
        val shortfall = radioShortfallNotice(effectivePct, picks, targetCount)
        val stateNow = player.state.value
        val wasEnded = !stateNow.playing && stateNow.upcoming.isEmpty() && stateNow.durationMs > 0 &&
            (stateNow.durationMs - player.positionMs()) < 1_000L
        if (picks.isEmpty()) radioClearedUpcomingForKey = stateNow.current?.key
        replacingRadioQueue = true
        try {
            player.replaceUpcomingMatching(
                isReplaceable = { it.source == radioSource },
                replacement = picks,
                source = radioSource,
            )
        } finally {
            replacingRadioQueue = false
        }
        activeRadioSession = live.copy(
            appliedPercent = effectivePct,
            cache = cache,
            isRetuning = false,
            shortfallNotice = shortfall,
        )
        if (wasEnded && picks.isNotEmpty()) {
            player.state.value.upcoming.firstOrNull()?.let { player.skipTo(it.key) }
        }
        radioStandsDownTick.value = radioStandsDownTick.value + 1
    }
}

fun AppState.saveActiveRadioDefault() {
    val session = activeRadioSession ?: return
    val target = clampDiscoveryPercent(session.overridePercent ?: session.appliedPercent)
    activeRadioSession = session.copy(overridePercent = null)
    settings.update { it.copy(playback = it.playback.copy(radioDiscoveryPercent = target)) }
}

fun AppState.applyGlobalRadioDefaultNow() {
    val session = activeRadioSession ?: return
    val globalPct = settings.current.playback.radioDiscoveryPercent
    activeRadioSession = session.copy(overridePercent = null)
    retuneActiveRadio(globalPct, isSessionOverride = false)
}

internal fun AppState.onAutoplayCommitted(seed: Song, songs: List<Song>, effectivePercent: Int) {
    val prior = activeRadioSession
    if (prior?.isRetuning == true || radioStarting) return
    val sessionId = prior?.takeIf { it.kind == RadioSessionKind.AutoplayRadio }?.sessionId ?: ++radioSessionSeq
    val shortfall = radioShortfallNotice(effectivePercent, songs, AUTOPLAY_BATCH)
    activeRadioSeeds = listOf(seed)
    activeRadioSource = QueueSource.Autoplay
    activeRadioAnchorKey = player.state.value.current?.key
    activeRadioSession = ActiveRadioSession(
        sessionId = sessionId,
        kind = RadioSessionKind.AutoplayRadio,
        seedId = seed.id,
        similarSeedId = seed.id,
        sourceName = "Autoplay",
        excludeIds = emptySet(),
        overridePercent = prior?.overridePercent,
        appliedPercent = clampDiscoveryPercent(effectivePercent),
        cache = DualBucketCache(),
        shortfallNotice = shortfall,
    )
    if (songs.isEmpty() && effectivePercent == 100) {
        notice = ALL_NEW_EMPTY_NOTICE
    }
}

// Songs of whole collections, for the menus on cards and rows.

// An artist's songs album by album, newest album first, as their page
// lists them: from the library's albums (or an online artist's), never an
// outside album of a library artist.
suspend fun AppState.artistSongs(id: String): List<Song> {
    val client = connection?.client ?: return emptyList()
    // The library decides whether it knows the artist: one with no album of
    // their own plays the songs credited to them, never the online ones.
    val index = library?.index
    val known = index?.hasArtist(id) == true
    val albums = sortAlbums(artistPlayAlbums(client.artist(id).album, libraryOnlyNow, known), SortList.ArtistAlbums.default)
    if (albums.isEmpty() && index != null && known) return creditedSongs(index, id)
    return coroutineScope { albums.map { async { client.album(it.id).song } }.awaitAll().flatten() }
}

suspend fun AppState.playlistSongs(id: String): List<Song> = connection?.client?.playlist(id)?.entry.orEmpty()

// Taking songs away.

// Takes rows out of a playlist by their places in it, all in one call so
// no place moves before the others go. On a server that takes removals by
// song (octoFamilyPlaylists) a family playlist's songs go by id; on an older
// one it is first checked to be exactly the list its page shows, with every
// song Octo holds, since Octo counts places over that list.
fun AppState.removeFromPlaylist(id: String, positions: List<Int>) {
    val connection = connection
    val client = connection?.client ?: return
    if (positions.isEmpty()) return
    val formPost = formPost
    val isFamily = playlists.firstOrNull { it.id == id }?.let { access(it).family } == true
    val seen = playlistView(id)?.entry?.map { it.id }
    scope.launch {
        try {
            val bySong = if (isFamily) connection?.supports(FAMILY_PLAYLISTS_EXTENSION) == true else connection?.supports(PLAYLIST_SONGS_EXTENSION) == true
            if (bySong) {
                // Octo takes these out by song, so places can never point at another one.
                val ids = seen ?: client.playlist(id).entry.map { it.id }
                client.updatePlaylist(id, songsToRemove = songsToRemove(ids, positions), formPost = formPost)
                refreshPlaylists()
                return@launch
            }
            if (isFamily) {
                // Octo counts places over the list it shows this listener, so the
                // page's copy must be that list now, with every song it holds, and
                // the listener must not be one who hears only clean songs.
                val me = family.plan()
                if (me?.abilities?.cleanOnly != false) {
                    notice = FAMILY_MISCOUNT
                    return@launch
                }
                val fresh = client.playlist(id).entry.map { it.id }
                val held = client.playlists().firstOrNull { it.id == id }?.songCount
                if (held != fresh.size) {
                    notice = FAMILY_MISCOUNT
                    return@launch
                }
                if (seen != fresh) {
                    notice = FAMILY_CHANGED
                    loadPlaylist(id)
                    return@launch
                }
            }
            client.updatePlaylist(id, songIndexesToRemove = positions.distinct().sorted(), formPost = formPost)
            refreshPlaylists()
        } catch (e: SubsonicException) {
            notice = "Couldn't remove from the playlist: ${playlistFailure(e)}"
        }
    }
}

fun AppState.removeFromQueue(keys: List<Long>) = removeQueued(keys)

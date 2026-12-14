package app.winters.octo.radio

enum class RadioSessionKind {
    SongRadio,
    AlbumRadio,
    ArtistRadio,
    AutoplayRadio,
}

data class DualBucketCache<T>(
    val cachedOutside: List<T> = emptyList(),
    val fetchedOutsideAtPercent: Int? = null,
    val cachedLibrary: List<T> = emptyList(),
    val fetchedLibrary: Boolean = false,
) {
    fun needsOutsideFetch(targetPercent: Int): Boolean {
        val target = clampDiscoveryPercent(targetPercent)
        if (target == 0) return false
        val fetchedAt = fetchedOutsideAtPercent ?: return true
        return target > fetchedAt
    }

    fun needsLibraryFetch(targetPercent: Int): Boolean {
        val target = clampDiscoveryPercent(targetPercent)
        return target < 100 && !fetchedLibrary
    }

    fun recordServerFetch(
        targetPercent: Int,
        outside: List<T>,
        library: List<T>,
        idOf: (T) -> String,
    ): DualBucketCache<T> {
        val target = clampDiscoveryPercent(targetPercent)
        val mergedOutside = if (target > 0) {
            (outside + cachedOutside).distinctBy(idOf)
        } else {
            cachedOutside
        }
        val nextOutsideAt = if (target > 0) {
            maxOf(fetchedOutsideAtPercent ?: 0, target)
        } else {
            fetchedOutsideAtPercent
        }
        val mergedLibrary = if (target < 100) {
            (library + cachedLibrary).distinctBy(idOf)
        } else {
            cachedLibrary
        }
        val nextFetchedLibrary = fetchedLibrary || target < 100
        return DualBucketCache(
            cachedOutside = mergedOutside,
            fetchedOutsideAtPercent = nextOutsideAt,
            cachedLibrary = mergedLibrary,
            fetchedLibrary = nextFetchedLibrary,
        )
    }

    fun suggestionsFor(targetPercent: Int, idOf: (T) -> String): List<T> = when (clampDiscoveryPercent(targetPercent)) {
        0 -> cachedLibrary
        100 -> cachedOutside
        else -> (cachedOutside + cachedLibrary).distinctBy(idOf)
    }
}

data class ActiveRadioSession<T>(
    val sessionId: Long,
    val retuneGen: Long = 0L,
    val queueId: Long = 0L,
    val kind: RadioSessionKind,
    val seedId: String,
    val similarSeedId: String = seedId,
    val sourceName: String,
    val excludeIds: Set<String> = emptySet(),
    val overridePercent: Int? = null,
    val appliedPercent: Int,
    val cache: DualBucketCache<T> = DualBucketCache(),
    val isRetuning: Boolean = false,
    val shortfallNotice: String? = null,
    val retuneNotice: String? = null,
) {
    val shownNotice: String? get() = retuneNotice ?: shortfallNotice

    fun needsRetune(targetPercent: Int): Boolean =
        isRetuning || clampDiscoveryPercent(targetPercent) != clampDiscoveryPercent(appliedPercent)

    // A change that failed leaves the radio at the share its songs were
    // picked with, and says so.
    fun afterFailedRetune(
        previousOverride: Int?,
        globalDefaultPercent: Int,
        cache: DualBucketCache<T> = this.cache,
        words: String = retuneFailedNotice(appliedPercent),
    ): ActiveRadioSession<T> = copy(
        overridePercent = overrideAfterFailedRetune(previousOverride, globalDefaultPercent, appliedPercent),
        cache = cache,
        isRetuning = false,
        retuneNotice = words,
    )
}

// Whether a change that could not fetch what it needed leaves the queue as
// it is: without its outside songs it can't be the share that was asked
// for. The library alone still fills a change that only lacks the server's
// library suggestions, and Library songs only always takes effect.
fun retuneKeepsQueue(outsideFailed: Boolean, libraryFailed: Boolean, picked: Int, libraryOnly: Boolean): Boolean =
    !libraryOnly && (outsideFailed || (libraryFailed && picked == 0))

fun overrideAfterFailedRetune(previousOverride: Int?, globalDefaultPercent: Int, appliedPercent: Int): Int? {
    val applied = clampDiscoveryPercent(appliedPercent)
    val before = effectiveDiscoveryPercent(globalDefaultPercent, previousOverride, libraryOnly = false)
    return if (before == applied) previousOverride else applied
}

fun retuneFailedNotice(appliedPercent: Int): String =
    "Couldn't update this radio, so it stays at ${clampDiscoveryPercent(appliedPercent)}%"

fun effectiveDiscoveryPercent(
    globalDefaultPercent: Int,
    sessionOverridePercent: Int?,
    libraryOnly: Boolean,
): Int = when {
    libraryOnly -> 0
    sessionOverridePercent != null -> clampDiscoveryPercent(sessionOverridePercent)
    else -> clampDiscoveryPercent(globalDefaultPercent)
}

data class SettingsDiscoveryConflict(
    val activePercent: Int,
    val globalPercent: Int,
    val message: String,
)

fun settingsDiscoveryConflict(
    globalDefaultPercent: Int,
    session: ActiveRadioSession<*>?,
    libraryOnly: Boolean,
): SettingsDiscoveryConflict? {
    if (libraryOnly || session == null) return null
    val overridePct = session.overridePercent?.let(::clampDiscoveryPercent) ?: return null
    val globalPct = clampDiscoveryPercent(globalDefaultPercent)
    if (overridePct == globalPct) return null
    return SettingsDiscoveryConflict(
        activePercent = overridePct,
        globalPercent = globalPct,
        message = "Active radio stays at $overridePct% for this session",
    )
}

data class RetunePartition<T>(
    val leadingPinned: List<T>,
    val replaceable: List<T>,
    val trailingPinned: List<T>,
)

fun <T> partitionUpcomingForRetune(
    upcoming: List<T>,
    isReplaceable: (T) -> Boolean,
): RetunePartition<T> {
    val firstRadio = upcoming.indexOfFirst(isReplaceable)
    if (firstRadio < 0) {
        return RetunePartition(
            leadingPinned = upcoming,
            replaceable = emptyList(),
            trailingPinned = emptyList(),
        )
    }
    val leading = upcoming.subList(0, firstRadio)
    val rest = upcoming.subList(firstRadio, upcoming.size)
    val (replaceable, trailing) = rest.partition(isReplaceable)
    return RetunePartition(
        leadingPinned = leading,
        replaceable = replaceable,
        trailingPinned = trailing,
    )
}

const val ALL_NEW_EMPTY_NOTICE = "No unowned similar songs found for this radio"
const val ALL_NEW_SHORTFALL_NOTICE = "Showing all available unowned similar songs"
const val LIBRARY_ONLY_EMPTY_NOTICE = "No similar songs found in your library"

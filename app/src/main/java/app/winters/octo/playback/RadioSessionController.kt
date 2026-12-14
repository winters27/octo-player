package app.winters.octo.playback

import app.winters.octo.catalog.TrackEntity
import app.winters.octo.player.PlayerSettings
import app.winters.octo.radio.ALL_NEW_EMPTY_NOTICE
import app.winters.octo.radio.ALL_NEW_SHORTFALL_NOTICE
import app.winters.octo.radio.ActiveRadioSession
import app.winters.octo.radio.DualBucketCache
import app.winters.octo.radio.LIBRARY_ONLY_EMPTY_NOTICE
import app.winters.octo.radio.RadioSessionKind
import app.winters.octo.radio.clampDiscoveryPercent
import app.winters.octo.radio.retuneFailedNotice
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RadioSessionController @Inject constructor(
    private val settings: PlayerSettings,
) {
    private val lock = Any()
    private val sessionIds = AtomicLong(0L)
    private var retuneJob: Job? = null

    private val _session = MutableStateFlow<ActiveRadioSession<TrackEntity>?>(null)
    val session: StateFlow<ActiveRadioSession<TrackEntity>?> = _session.asStateFlow()

    @Volatile
    var activeAround: RadioAround? = null
        private set

    fun beginSession(
        queueId: Long,
        kind: RadioSessionKind,
        seedId: String,
        sourceName: String,
        around: RadioAround?,
        excludeIds: Set<String>,
        overridePercent: Int?,
        appliedPercent: Int,
        fetchedOutside: List<TrackEntity>,
        fetchedLibrary: List<TrackEntity>,
        shortfallNotice: String?,
        serverFetched: Boolean = true,
    ): ActiveRadioSession<TrackEntity> = synchronized(lock) {
        retuneJob?.cancel()
        retuneJob = null
        val clampedApplied = clampDiscoveryPercent(appliedPercent)
        val initialCache = if (serverFetched) {
            DualBucketCache<TrackEntity>().recordServerFetch(
                targetPercent = clampedApplied,
                outside = fetchedOutside,
                library = fetchedLibrary,
                idOf = { it.id },
            )
        } else {
            DualBucketCache()
        }
        val created = ActiveRadioSession(
            sessionId = sessionIds.incrementAndGet(),
            retuneGen = 0L,
            queueId = queueId,
            kind = kind,
            seedId = seedId,
            similarSeedId = seedId,
            sourceName = sourceName,
            excludeIds = excludeIds,
            overridePercent = overridePercent?.let(::clampDiscoveryPercent),
            appliedPercent = clampedApplied,
            cache = initialCache,
            isRetuning = false,
            shortfallNotice = shortfallNotice,
        )
        activeAround = around
        _session.value = created
        created
    }

    fun clearIfQueueChanged(activeQueueId: Long) = synchronized(lock) {
        val current = _session.value ?: return@synchronized
        if (activeQueueId == 0L || (current.queueId != 0L && current.queueId != activeQueueId)) {
            clearLocked()
        }
    }

    fun clear() = synchronized(lock) {
        clearLocked()
    }

    fun markRetuning(sessionId: Long, overridePercent: Int?): Long? = synchronized(lock) {
        val current = _session.value ?: return@synchronized null
        if (current.sessionId != sessionId) return@synchronized null
        val nextGen = current.retuneGen + 1L
        _session.value = current.copy(
            retuneGen = nextGen,
            overridePercent = overridePercent?.let(::clampDiscoveryPercent),
            isRetuning = true,
            retuneNotice = null,
        )
        nextGen
    }

    fun setOverride(sessionId: Long, overridePercent: Int?) = synchronized(lock) {
        val current = _session.value ?: return@synchronized
        if (current.sessionId != sessionId) return@synchronized
        _session.value = current.copy(overridePercent = overridePercent?.let(::clampDiscoveryPercent))
    }

    fun updateAfterRetune(
        sessionId: Long,
        retuneGen: Long,
        targetPercent: Int,
        cache: DualBucketCache<TrackEntity>,
        shortfallNotice: String?,
    ) = synchronized(lock) {
        val current = _session.value ?: return@synchronized
        if (current.sessionId != sessionId || current.retuneGen != retuneGen) return@synchronized
        _session.value = current.copy(
            appliedPercent = clampDiscoveryPercent(targetPercent),
            cache = cache,
            isRetuning = false,
            shortfallNotice = shortfallNotice,
        )
    }

    fun clearRetuningIfCurrent(sessionId: Long, retuneGen: Long) = synchronized(lock) {
        val current = _session.value ?: return@synchronized
        if (current.sessionId != sessionId || current.retuneGen != retuneGen) return@synchronized
        if (current.isRetuning) {
            _session.value = current.copy(isRetuning = false)
        }
    }

    // The words to show, or null when a newer change or radio took its place.
    fun retuneFailed(
        sessionId: Long,
        retuneGen: Long,
        previousOverride: Int?,
        globalDefaultPercent: Int,
        cache: DualBucketCache<TrackEntity>? = null,
        words: String? = null,
    ): String? = synchronized(lock) {
        val current = _session.value ?: return@synchronized null
        if (current.sessionId != sessionId || current.retuneGen != retuneGen) return@synchronized null
        val kept = current.afterFailedRetune(
            previousOverride,
            globalDefaultPercent,
            cache ?: current.cache,
            words ?: retuneFailedNotice(current.appliedPercent),
        )
        _session.value = kept
        kept.retuneNotice
    }

    fun onSavedAsDefault(newDefault: Int) = synchronized(lock) {
        val current = _session.value ?: return@synchronized
        val clamped = clampDiscoveryPercent(newDefault)
        if (current.overridePercent?.let(::clampDiscoveryPercent) == clamped) {
            _session.value = current.copy(overridePercent = null)
        }
    }

    fun trackRetuneJob(job: Job) = synchronized(lock) {
        retuneJob?.cancel()
        retuneJob = job
    }

    fun cancelRetune() = synchronized(lock) {
        retuneJob?.cancel()
        retuneJob = null
    }

    internal fun settingsStore(): PlayerSettings = settings

    private fun clearLocked() {
        retuneJob?.cancel()
        retuneJob = null
        activeAround = null
        _session.value = null
    }
}

internal fun radioShortfallNotice(effectivePercent: Int, pickedCount: Int, desiredCount: Int): String? {
    val pct = clampDiscoveryPercent(effectivePercent)
    return when {
        pct == 100 && pickedCount == 0 -> ALL_NEW_EMPTY_NOTICE
        pct == 100 && pickedCount < desiredCount -> ALL_NEW_SHORTFALL_NOTICE
        pct == 0 && pickedCount == 0 -> LIBRARY_ONLY_EMPTY_NOTICE
        else -> null
    }
}

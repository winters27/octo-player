// The strip that says where the person's music is or was, with one tap that takes it here. A
// pure deriveOffer() decides it from normalized inputs (shared case for case with the iPhone and
// web apps through fixtures/connect/offers.json); ConnectOffers owns the state behind it: the
// places held through a drop and cached on disk, the moves in flight, a lost controlled device,
// the dismissals, and the tap that takes the music, waiting for Connect when it is not online.
package app.winters.octo.connect

import app.winters.octo.server.RESUME_OFFER_MAX_AGE_MS
import app.winters.octo.server.savedQueueStandsAlone
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectErrorCode
import app.winters.octo.subsonic.ConnectLoadTransfer
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectResumeReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.coroutines.CoroutineContext

/** Connect as the strip reads it: online, on its way, or not online for any reason. */
enum class OfferStatus { Online, Connecting, Offline }

fun offerStatus(status: ConnectStatus): OfferStatus = when (status) {
    ConnectStatus.Online -> OfferStatus.Online
    ConnectStatus.Connecting -> OfferStatus.Connecting
    else -> OfferStatus.Offline
}

/** The last live places, kept through a drop; [atMs] is this device's clock when they were last live. */
@Serializable
data class HeldPlaces(val rows: List<ConnectPlace>, val atMs: Long)

/** The queue the server keeps (the Subsonic play queue), as the strip may offer it. */
@Serializable
data class SavedQueueOffer(
    val trackId: String?,
    val changedMs: Long,
    val changedBy: String? = null,
    val own: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val coverArtId: String? = null,
)

/** A move in flight: to this device ([name] null) or to the device [name], since [sinceMs] on this device's clock. */
@Serializable
data class MovingTo(val name: String? = null, val sinceMs: Long? = null)

/** Everything the strip is decided from, the same on every app. Times are milliseconds. */
data class OfferInput(
    val connect: Boolean,
    val hasPlaces: Boolean,
    val status: OfferStatus,
    val nowMs: Long,
    val serverNowMs: Long? = null,
    val notOnlineSinceMs: Long? = null,
    val selfBase: String? = null,
    val live: List<ConnectPlace>? = null,
    val held: HeldPlaces? = null,
    val cached: CachedPlaces? = null,
    val selfPlaying: Boolean = false,
    val controlling: Boolean = false,
    val moving: MovingTo? = null,
    val lost: RemoteChange.Lost? = null,
    val saved: SavedQueueOffer? = null,
    val dismissed: Set<String> = emptySet(),
)

/** What the strip shows. */
sealed class ConnectOffer {
    data object None : ConnectOffer()

    /**
     * A move in flight: "Moving playback here..." when [name] is null, else to [name]; [slow] once
     * it has been starting for [StartWait.STARTING_WORDS_MS], when the strip says it is still
     * starting.
     */
    data class Moving(val name: String?, val slow: Boolean = false) : ConnectOffer()

    /** The controlled device went away; Play here only when [lost] kept a place. */
    data class Lost(val lost: RemoteChange.Lost) : ConnectOffer()

    /** Another device plays now: Move here, Control, Not now. */
    data class Playing(val place: ConnectPlace) : ConnectOffer()

    /**
     * Another device's music to resume: paused there now ([live]), with its age only past ten
     * minutes, or last played there with its age.
     */
    data class Resume(val place: ConnectPlace, val live: Boolean, val ageMs: Long?) : ConnectOffer()

    /** The queue the server keeps, saved where no place stands for it. */
    data class Saved(val saved: SavedQueueOffer) : ConnectOffer()
}

/**
 * What identifies the offer: its kind and the listening session it names, the saved queue, or the
 * lost device, so a new song in the same session changes nothing.
 */
val ConnectOffer.key: String
    get() = when (this) {
        ConnectOffer.None -> "none"
        is ConnectOffer.Moving -> "moving"
        is ConnectOffer.Lost -> "lost|${lost.base ?: lost.deviceId}"
        is ConnectOffer.Playing -> "playing|${placeKey(place)}"
        is ConnectOffer.Resume -> "${if (live) "paused" else "last_played"}|${placeKey(place)}"
        is ConnectOffer.Saved -> savedKey(saved.changedMs)
    }

/**
 * Words the strip shows after a tap: the player's own [message] when it has one, else a catalog
 * key ([offerNoticeKey]) or the app's own words for [code].
 */
data class OfferNotice(val code: String, val device: String?, val message: String? = null)

/** The catalog key for the take-here notices the strip has words of its own for, else null. */
fun offerNoticeKey(code: String): String? = when (code) {
    ConnectErrorCode.NO_PLACE -> "connect.err_no_place"
    ConnectErrorCode.TARGET_SLOW -> "connect.err_target_slow_here"
    ConnectErrorCode.UNREACHABLE, ConnectErrorCode.NOT_CONNECTED, CANT_REACH -> "connect.cant_reach"
    else -> null
}

const val CANT_REACH = "cant_reach"

/** The dismissal key of one listening session of an install. */
fun placeKey(place: ConnectPlace): String = "${place.baseDeviceId}|${place.session}"

private const val SAVED_PREFIX = "saved|"

/** The dismissal key of a saved queue. */
fun savedKey(changedMs: Long): String = "$SAVED_PREFIX$changedMs"

object OfferRules {
    const val PAUSED_AGE_SHOWN_MS = 10 * 60 * 1000L
    const val EARLIER_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    const val BLIP_MS = 5_000L
    const val HELD_OLD_MS = 30_000L
    const val SAVED_WAIT_MS = 3_000L
    const val TAP_WAIT_MS = 5_000L
    const val MOVING_GIVE_UP_MS = 8_000L
    const val LOST_CLEAR_MS = 10 * 60 * 1000L
    const val FRESH_ELSEWHERE_MS = 60_000L
    const val DISMISSALS_KEPT = 32
}

/** The rows the strip reads, whether they still count as live, and the server's clock for their ages. */
private data class PlaceSource(val rows: List<ConnectPlace>, val live: Boolean, val serverNowMs: Long)

private fun sourceOf(input: OfferInput): PlaceSource? {
    if (!input.connect || !input.hasPlaces) return null
    val serverNow = input.serverNowMs ?: input.nowMs
    if (input.status == OfferStatus.Online && input.live != null) return PlaceSource(input.live, true, serverNow)
    val notOnlineFor = input.notOnlineSinceMs?.let { input.nowMs - it } ?: 0L
    fun stillLive(atMs: Long) = notOnlineFor < OfferRules.BLIP_MS && input.nowMs - atMs <= OfferRules.HELD_OLD_MS
    input.held?.let { return PlaceSource(it.rows, stillLive(it.atMs), serverNow) }
    input.cached?.let { return PlaceSource(it.places, stillLive(it.deviceWallMs), it.serverNowAt(input.nowMs)) }
    return null
}

private fun selfBaseOf(input: OfferInput): String? = input.selfBase?.takeIf(String::isNotEmpty) ?: input.cached?.selfBase?.takeIf(String::isNotEmpty)

/** The strip's offer; the first rule that matches wins. */
fun deriveOffer(input: OfferInput): ConnectOffer {
    input.moving?.let { m ->
        val slow = m.sinceMs?.let { input.nowMs - it >= StartWait.STARTING_WORDS_MS } == true
        return ConnectOffer.Moving(m.name, slow)
    }
    input.lost?.let { return ConnectOffer.Lost(it) }
    if (input.controlling) return ConnectOffer.None
    val source = sourceOf(input)
    val self = selfBaseOf(input)
    val latest = source?.rows?.firstOrNull()
    if (source != null && latest != null && latest.baseDeviceId != self && !input.selfPlaying && placeKey(latest) !in input.dismissed) {
        val age = (source.serverNowMs - latest.playedAtServerMs).coerceAtLeast(0)
        val live = source.live && latest.live
        when {
            live && latest.playing -> return ConnectOffer.Playing(latest)
            age > RESUME_OFFER_MAX_AGE_MS -> Unit
            live -> return ConnectOffer.Resume(latest, live = true, ageMs = age.takeIf { it > OfferRules.PAUSED_AGE_SHOWN_MS })
            else -> return ConnectOffer.Resume(latest, live = false, ageMs = age)
        }
    }
    return savedOffer(input, source, self) ?: ConnectOffer.None
}

private fun savedOffer(input: OfferInput, source: PlaceSource?, self: String?): ConnectOffer? {
    val saved = input.saved ?: return null
    if (saved.own || input.selfPlaying || savedKey(saved.changedMs) in input.dismissed) return null
    val serverNow = source?.serverNowMs ?: input.serverNowMs ?: input.nowMs
    if (serverNow - saved.changedMs > RESUME_OFFER_MAX_AGE_MS) return null
    if (input.connect && input.hasPlaces) {
        val others = source?.rows?.filter { it.baseDeviceId != self }.orEmpty()
        if (!savedQueueStandsAlone(saved.trackId, saved.changedMs, others)) return null
        val waiting = input.status != OfferStatus.Online && input.held == null && input.cached == null &&
            input.nowMs - (input.notOnlineSinceMs ?: input.nowMs) < OfferRules.SAVED_WAIT_MS
        if (waiting) return null
    }
    return ConnectOffer.Saved(saved)
}

/** The Earlier group: every other install's place that is not live, at most 30 days old, newest first. */
fun earlierPlaces(input: OfferInput): List<ConnectPlace> {
    val source = sourceOf(input) ?: return emptyList()
    val self = selfBaseOf(input)
    return source.rows.filter { row ->
        row.baseDeviceId != self && !(source.live && row.live) && source.serverNowMs - row.playedAtServerMs <= OfferRules.EARLIER_MAX_AGE_MS
    }
}

/**
 * Whether another install plays now as far as this device knows: live places, or held or cached
 * ones under a minute old. An automatic start (a car connecting, earbuds resuming) holds then.
 */
fun musicPlaysElsewhere(input: OfferInput): Boolean {
    if (!input.connect || !input.hasPlaces) return false
    val self = selfBaseOf(input)
    fun plays(rows: List<ConnectPlace>) = rows.any { it.baseDeviceId != self && it.live && it.playing }
    if (input.status == OfferStatus.Online && input.live != null) return plays(input.live)
    input.held?.takeIf { input.nowMs - it.atMs < OfferRules.FRESH_ELSEWHERE_MS }?.let { return plays(it.rows) }
    input.cached?.takeIf { input.nowMs - it.deviceWallMs < OfferRules.FRESH_ELSEWHERE_MS }?.let { return plays(it.places) }
    return false
}

/**
 * The strip's state on one device. The app tells it whether Connect is on for this account
 * ([setConnect]), what plays here, the saved queue, each play the person starts here, and each
 * start the executor begins and ends here ([startBegan], [startEnded]); it starts a stored
 * place's plan with [startLocal], stops a take-here that failed with [abandonStart], and stops
 * any start here the person cancels with [cancelStartHere].
 */
class ConnectOffers(
    private val controller: ConnectController,
    private val scope: CoroutineScope,
    private val capabilities: () -> ConnectCapabilities,
    private val startLocal: suspend (ConnectLoadTransfer) -> ConnectResult,
    private val takeSaved: suspend (SavedQueueOffer) -> Unit,
    private val abandonStart: () -> Unit,
    private val cancelStartHere: () -> Unit,
    private val wallNow: () -> Long = { System.currentTimeMillis() },
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private val _offer = MutableStateFlow<ConnectOffer>(ConnectOffer.None)
    val offer: StateFlow<ConnectOffer> = _offer.asStateFlow()

    private val _notice = MutableStateFlow<OfferNotice?>(null)
    val notice: StateFlow<OfferNotice?> = _notice.asStateFlow()

    private val _began = MutableStateFlow(0L)

    /** How many starts have begun here, so a caller can wait for the next one. */
    val began: StateFlow<Long> = _began.asStateFlow()

    private val _earlier = MutableStateFlow<List<ConnectPlace>>(emptyList())
    val earlier: StateFlow<List<ConnectPlace>> = _earlier.asStateFlow()

    private var connect = false
    private var hasPlaces = false
    private var status = OfferStatus.Offline
    private var notOnlineSince: Long? = wallNow()
    private var serverOffsetMs: Long? = null
    private var selfBase: String? = null
    private var live: List<ConnectPlace>? = null
    private var held: HeldPlaces? = null
    private var cached: CachedPlaces? = null
    private var selfPlaying = false
    private var controlling = false
    private var moving: MovingTo? = null
    private var startsInFlight = 0
    private var startSince = 0L
    private var startHidden = false
    private var takeStarted = false
    private var lost: RemoteChange.Lost? = null
    private var saved: SavedQueueOffer? = null
    private val dismissed = LinkedHashSet<String>()
    private var store: ConnectOfferStore? = null
    private var cacheGeneration = 0L
    private var shownKey = ConnectOffer.None.key
    private var generation = 0L
    private var pending: Job? = null
    private var giveUp: Job? = null
    private var lostClear: Job? = null
    private var ticker: Job? = null

    init {
        controller.addViewListener { viewed(it) }
        scope.launch { controller.status.collect { statusChanged(it) } }
    }

    private val startShown: Boolean get() = startsInFlight > 0 && !startHidden

    private val movingHere: Boolean get() = moving?.let { it.name == null } == true

    /**
     * The inputs as they are now. A start in flight here, whoever asked for it, counts as playing
     * here and shows as a move here.
     */
    fun input(): OfferInput {
        val now = wallNow()
        val shownMoving = moving?.takeIf { it.name == null } ?: MovingTo(null, startSince).takeIf { startShown } ?: moving
        return OfferInput(
            connect = connect,
            hasPlaces = hasPlaces,
            status = status,
            nowMs = now,
            serverNowMs = serverOffsetMs?.let { now + it },
            notOnlineSinceMs = notOnlineSince,
            selfBase = selfBase,
            live = live,
            held = held,
            cached = cached,
            selfPlaying = selfPlaying || startShown,
            controlling = controlling,
            moving = shownMoving,
            lost = lost,
            saved = saved,
            dismissed = dismissed.toSet(),
        )
    }

    /**
     * Connect is on for this account (the setting is on, the server lists octoConnect and the
     * person is signed in), and whether the server keeps places (octoConnect 2). A server without
     * places has its cache deleted.
     */
    fun setConnect(on: Boolean, hasPlaces: Boolean) {
        connect = on
        this.hasPlaces = hasPlaces
        if (on && !hasPlaces) {
            cached = null
            cacheGeneration += 1
            store?.let { s -> scope.launch(io) { s.deleteCache() } }
        }
        refresh()
    }

    /**
     * The signed-in account's files, or null when no one is signed in. A switch forgets the lost
     * device, the held places and a take-here in flight, and reads the account's cache and
     * dismissals.
     */
    fun setAccount(next: ConnectOfferStore?) {
        cancelPending()
        clearLost()
        moving = null
        held = null
        live = null
        cached = null
        selfBase = null
        dismissed.clear()
        _notice.value = null
        store = next
        cacheGeneration += 1
        controller.cancelSelfMoves()
        refresh()
        if (next == null) return
        val readGeneration = cacheGeneration
        scope.launch {
            val (cache, keys) = withContext(io) { next.readCache() to next.readDismissed() }
            if (store !== next) return@launch
            if (readGeneration == cacheGeneration) {
                cached = cache?.takeIf { hasPlaces || !connect }
                if (cache != null && connect && !hasPlaces) withContext(io) { next.deleteCache() }
            }
            val since = dismissed.toList()
            dismissed.clear()
            (keys + since).forEach(::remember)
            refresh()
        }
    }

    /** Deletes the account's cache and dismissals, as when the account is removed. */
    fun forget(account: ConnectOfferStore) {
        if (store === account) setAccount(null)
        scope.launch(io) { account.forget() }
    }

    fun setSelfPlaying(playing: Boolean) {
        if (selfPlaying == playing) return
        selfPlaying = playing
        refresh()
    }

    fun setControlling(on: Boolean) {
        if (controlling == on) return
        controlling = on
        refresh()
    }

    fun setSaved(offer: SavedQueueOffer?) {
        saved = offer
        refresh()
    }

    /** The controlled device went away (from [ConnectRemote]). */
    fun lost(change: RemoteChange.Lost) {
        lost = change
        lostClear?.cancel()
        lostClear = scope.launch {
            delay(OfferRules.LOST_CLEAR_MS)
            clearLost()
            refresh()
        }
        refresh()
    }

    /** A move of this device's music to the device [name] began, or ended with null. */
    fun movingTo(name: String?) {
        moving = name?.let { MovingTo(it, wallNow()) }
        moving?.sinceMs?.let(::wordsAt)
        refresh()
    }

    /** Shows the still-starting words the moment a move or a start that began at [sinceMs] has run for 3 s. */
    private fun wordsAt(sinceMs: Long) {
        val left = (sinceMs + StartWait.STARTING_WORDS_MS - wallNow()).coerceAtLeast(0)
        scope.launch {
            delay(left)
            show()
        }
    }

    /** Sound started here: a move here in flight is done. */
    fun soundStarted() {
        if (!movingHere) return
        pending = null
        finishMove()
    }

    /**
     * The executor began a start here, sent by the device [fromDeviceId] (null for a take-here
     * planned here): the strip shows it as a move here. When it is this strip's take-here
     * (planned here, or a move this device asked for), the take-here no longer gives up for want
     * of a start.
     */
    fun startBegan(fromDeviceId: String?) {
        startsInFlight += 1
        startSince = moving?.takeIf { it.name == null }?.sinceMs ?: wallNow()
        startHidden = false
        _began.value += 1
        wordsAt(startSince)
        val own = fromDeviceId == null || fromDeviceId == controller.view.value.selfDeviceId
        if (movingHere && own) {
            takeStarted = true
            giveUp?.cancel()
            giveUp = null
        }
        refresh()
    }

    /**
     * A start here ended. One that sounded ends a move here; the words for one that did not come
     * with the take-here's own answer, or from the device that asked for it.
     */
    fun startEnded(result: ConnectResult) {
        startsInFlight = (startsInFlight - 1).coerceAtLeast(0)
        if (result.ok && movingHere) soundStarted() else refresh()
    }

    /**
     * Cancel on a move here: a take-here this strip sent is let go, a late move it asked for is
     * refused, and any start here is stopped, all without words. The music stays where it was.
     */
    fun cancelStart() {
        cancelStartHere()
        cancelPending()
        controller.cancelSelfMoves()
        startHidden = true
        _notice.value = null
        refresh()
    }

    /** The person started a play here: a take-here in flight is dropped, and a lost device is let go. */
    fun personPlayed() {
        cancelPending()
        controller.cancelSelfMoves()
        clearLost()
        refresh()
    }

    /** Not now: hides this listening session (and the saved queue as it is now), or closes a lost device. */
    fun notNow() {
        when (val shown = _offer.value) {
            is ConnectOffer.Playing -> dismiss(placeKey(shown.place))
            is ConnectOffer.Resume -> dismiss(placeKey(shown.place))
            is ConnectOffer.Saved -> dismiss(savedKey(shown.saved.changedMs))
            is ConnectOffer.Lost -> clearLost()
            else -> Unit
        }
        _notice.value = null
        refresh()
    }

    fun clearNotice() {
        _notice.value = null
    }

    /** The strip's main tap: take that device's music here (or the saved queue, or a lost device's place). */
    fun tap(): Job? = when (val shown = _offer.value) {
        is ConnectOffer.Playing -> launchTake(shown.place.baseDeviceId, shown.place.session, shown.place.trackId, shown.place.deviceId, shown.place.name)
        is ConnectOffer.Resume -> launchTake(shown.place.baseDeviceId, shown.place.session, shown.place.trackId, shown.place.deviceId, shown.place.name)
        is ConnectOffer.Lost -> shown.lost.takeIf { it.canPlayHere }?.let { l ->
            clearLost()
            launchTake(l.base.orEmpty(), null, l.trackId, null, l.name)
        }
        is ConnectOffer.Saved -> scope.launch { takeSaved(shown.saved) }
        else -> null
    }

    /** Takes an Earlier row's music here. */
    fun takeEarlier(place: ConnectPlace): Job = launchTake(place.baseDeviceId, null, place.trackId, null, place.name)

    /**
     * A route the person chose without a strip (a widget, a voice request) with nothing loaded
     * here: once Connect is online, takes a place that is not live through take-here. False
     * when there is none or it did not start, so the caller falls back to resuming here.
     */
    suspend fun systemResume(): Boolean {
        if (!connect || !hasPlaces) return false
        cancelPending()
        val gen = generation
        if (status != OfferStatus.Online && !awaitOnline()) return false
        if (gen != generation) return false
        val shown = deriveOffer(input()) as? ConnectOffer.Resume ?: return false
        if (shown.live) return false
        return take(gen, shown.place.baseDeviceId, null, shown.place.trackId, null, shown.place.name)
    }

    /** Whether music plays on another install as far as this device knows. */
    fun musicPlaysElsewhere(): Boolean = musicPlaysElsewhere(input())

    private fun launchTake(base: String, session: Long?, trackId: String?, liveDeviceId: String?, name: String): Job {
        cancelPending()
        _notice.value = null
        val gen = generation
        val job = scope.launch { take(gen, base, session, trackId, liveDeviceId, name) }
        pending = job
        return job
    }

    private suspend fun take(gen: Long, base: String, session: Long?, shownTrackId: String?, liveDeviceId: String?, name: String): Boolean {
        var trackId = shownTrackId
        var deviceId = liveDeviceId
        val since = wallNow()
        if (status != OfferStatus.Online) {
            if (!connect) return false
            moving = MovingTo(null, since)
            refresh()
            val online = awaitOnline()
            if (gen != generation) return false
            moving = null
            if (!online) {
                refresh()
                _notice.value = OfferNotice(CANT_REACH, name)
                return false
            }
            refresh()
            if (session != null) {
                val fresh = when (val now = _offer.value) {
                    is ConnectOffer.Playing -> now.place
                    is ConnectOffer.Resume -> now.place
                    else -> null
                }
                if (fresh == null || fresh.baseDeviceId != base || fresh.session != session) return false
                trackId = fresh.trackId
                deviceId = fresh.deviceId.takeIf { fresh.live }
            }
        }
        return send(gen, base, trackId, deviceId, name, since)
    }

    /**
     * Sends the take-here. It gives up after [OfferRules.MOVING_GIVE_UP_MS] only while nothing
     * has started here for it (the server or the stream did not answer); once a start for it
     * begins, the start's own end decides.
     */
    private suspend fun send(gen: Long, base: String, trackId: String?, liveDeviceId: String?, name: String, since: Long): Boolean {
        moving = MovingTo(null, since)
        takeStarted = false
        wordsAt(since)
        refresh()
        giveUp?.cancel()
        giveUp = scope.launch {
            delay(OfferRules.MOVING_GIVE_UP_MS)
            if (gen == generation && movingHere) giveUpMove()
        }
        if (!hasPlaces) {
            val self = controller.view.value.selfDeviceId
            if (liveDeviceId == null || self.isEmpty()) {
                finishMove()
                return false
            }
            val moved = controller.transfer(self, liveDeviceId, play = true)
            if (gen != generation) return false
            if (moved.ok) {
                finishMove()
                return true
            }
            refuse(moved.errorCode ?: "failed", name, moved.message)
            return false
        }
        val reply = controller.takeHere(base, trackId, capabilities())
        if (gen != generation) return false
        val plan = reply.action
        return when {
            reply.ok && reply.mode == ConnectResumeReply.MOVED -> {
                finishMove()
                true
            }
            reply.ok && reply.mode == ConnectResumeReply.LOCAL && plan != null -> {
                val result = startLocal(plan)
                if (gen != generation) return false
                if (result.ok) finishMove() else startFailed(result)
                result.ok
            }
            else -> {
                refuse(reply.errorCode ?: "failed", name, reply.message)
                false
            }
        }
    }

    /** A take-here planned here did not sound: the strip says why, except for a newer play here. */
    private fun startFailed(result: ConnectResult) {
        pending = null
        finishMove()
        val code = result.errorCode ?: "failed"
        if (code != ConnectErrorCode.SUPERSEDED) _notice.value = OfferNotice(code, null, result.message)
    }

    /**
     * The take-here was answered with a refusal: a start here for it that already began stops,
     * and the strip says why. A changed place or a newer play here says nothing; a start too slow
     * here never names the device the music came from, and a song that cannot play here shows
     * the player's own [message].
     */
    private fun refuse(code: String, name: String, message: String?) {
        if (takeStarted) abandonStart()
        takeStarted = false
        finishMove()
        if (code == ConnectErrorCode.CHANGED || code == ConnectErrorCode.SUPERSEDED) return
        _notice.value = when (code) {
            ConnectErrorCode.NOT_PLAYABLE -> OfferNotice(code, null, message)
            else -> OfferNotice(code, name.takeUnless { code == ConnectErrorCode.TARGET_SLOW })
        }
    }

    private fun finishMove() {
        giveUp?.cancel()
        giveUp = null
        moving = null
        refresh()
    }

    /** Nothing started here for the take-here in time: the server or the stream did not answer. */
    private fun giveUpMove() {
        giveUp = null
        cancelPending()
        controller.cancelSelfMoves()
        refresh()
        _notice.value = OfferNotice(CANT_REACH, null)
    }

    private fun cancelPending() {
        generation += 1
        pending?.cancel()
        pending = null
        giveUp?.cancel()
        giveUp = null
        if (movingHere) moving = null
    }

    private suspend fun awaitOnline(): Boolean {
        val dropsBefore = controller.drops.value
        controller.reconnect()
        val reached = withTimeoutOrNull(OfferRules.TAP_WAIT_MS) {
            combine(controller.status, controller.drops) { s, d -> s to d }
                .first { (s, d) -> s == ConnectStatus.Online || d > dropsBefore }
        }
        return reached?.first == ConnectStatus.Online
    }

    private fun dismiss(key: String) {
        remember(key)
        if (!key.startsWith(SAVED_PREFIX)) saved?.let { remember(savedKey(it.changedMs)) }
        val keys = dismissed.toList()
        store?.let { s -> scope.launch(io) { s.writeDismissed(keys) } }
    }

    private fun remember(key: String) {
        dismissed.remove(key)
        dismissed += key
        while (dismissed.size > OfferRules.DISMISSALS_KEPT) dismissed.remove(dismissed.first())
    }

    private fun clearLost() {
        lost = null
        lostClear?.cancel()
        lostClear = null
    }

    private fun viewed(view: ConnectView) {
        statusChanged(controller.status.value)
        if (!controller.isOnline) return
        val now = wallNow()
        if (view.serverNowMs > 0) serverOffsetMs = view.serverNowMs - now
        view.selfBaseDeviceId.takeIf(String::isNotEmpty)?.let { selfBase = it }
        val places = view.places
        if (places != null) {
            live = places
            held = null
            lost?.base?.let { base -> if (places.any { it.baseDeviceId == base && it.live }) clearLost() }
            val s = store
            if (hasPlaces && s != null && !samePlaces(cached?.places, places)) {
                val next = CachedPlaces(view.serverNowMs, now, selfBase.orEmpty(), places)
                cached = next
                cacheGeneration += 1
                scope.launch(io) { s.writeCache(next) }
            }
        }
        refresh()
    }

    private fun statusChanged(next: ConnectStatus) {
        val mapped = offerStatus(next)
        if (mapped == status) return
        val now = wallNow()
        if (status == OfferStatus.Online) {
            live?.let { held = HeldPlaces(it, now) }
            live = null
            notOnlineSince = now
        }
        if (mapped == OfferStatus.Online) {
            notOnlineSince = null
            _notice.value = null
        }
        status = mapped
        refresh()
    }

    private fun refresh() {
        show()
        keepTicking()
    }

    private fun show() {
        val input = input()
        val next = deriveOffer(input)
        if (next !is ConnectOffer.Moving && next.key != shownKey) {
            shownKey = next.key
            _notice.value = null
        }
        _offer.value = next
        _earlier.value = earlierPlaces(input)
    }

    /**
     * Whether the strip can change by time alone within seconds: a move, a start or a tap in
     * flight, held or cached places under 30 s old, or the short wait before a saved queue shows.
     */
    private fun shortWindowOpen(): Boolean {
        if (!connect) return false
        if (moving != null || startShown || pending?.isActive == true) return true
        val now = wallNow()
        fun recent(atMs: Long) = now - atMs <= OfferRules.HELD_OLD_MS
        if (held?.let { recent(it.atMs) } == true || cached?.let { recent(it.deviceWallMs) } == true) return true
        return saved != null && status != OfferStatus.Online && notOnlineSince?.let { now - it < OfferRules.SAVED_WAIT_MS } == true
    }

    private fun keepTicking() {
        if (ticker?.isActive == true || !shortWindowOpen()) return
        ticker = scope.launch {
            while (isActive && shortWindowOpen()) {
                delay(TICK_MS)
                show()
            }
        }
    }

    companion object {
        const val TICK_MS = 1_000L
    }
}

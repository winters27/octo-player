// Octo Connect on the phone: the shared engine (stream, steering another device, reporting this
// one) built around the phone's player and the signed-in server. It runs while Octo is in front
// or its player service is alive (playing, or paused inside Media3's resume window), signs off
// when the phone goes idle, on sign-out and on an account switch, and is the one place every
// control asks whether it acts here or on the device being controlled.
package app.winters.octo.connect

import android.content.Context
import android.os.SystemClock
import app.winters.octo.BuildConfig
import app.winters.octo.connection.DeviceIds
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.Session
import app.winters.octo.data.SessionState
import app.winters.octo.data.outsideMusic
import app.winters.octo.i18n.OctoCatalog
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.playback.DeviceVolume
import app.winters.octo.playback.ListSpec
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.playback.Shown
import app.winters.octo.playback.SleepTimer
import app.winters.octo.server.QueueSync
import app.winters.octo.server.resumeSourceName
import app.winters.octo.server.savedOfferOf
import app.winters.octo.server.serverArt
import app.winters.octo.subsonic.CONNECT_EXTENSION
import app.winters.octo.subsonic.CONNECT_PLACES_VERSION
import app.winters.octo.subsonic.ConnectApi
import app.winters.octo.subsonic.ConnectCapabilities
import app.winters.octo.subsonic.ConnectPlace
import app.winters.octo.subsonic.ConnectTrackKind
import app.winters.octo.subsonic.ConnectTransport
import app.winters.octo.subsonic.RadioStation
import app.winters.octo.ui.common.Feedback
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext

/**
 * The signed-in server as Connect needs it: who, whether it speaks Connect, and how to reach it.
 * [signIn] is the sign-in itself (the client): a new one for the same [key] is the same person
 * signed in again.
 */
class ConnectAccount(
    val key: String,
    val supported: Boolean,
    val transport: ConnectTransport,
    val art: (coverArtId: String?) -> String? = { null },
    val stations: suspend () -> List<RadioStation> = { emptyList() },
    val signIn: Any? = null,
    val hasPlaces: Boolean = false,
    val files: ConnectOfferStore? = null,
)

internal val Session.connectAccountKey: String get() = "$id|${client.username}|${client.primaryUrl}"

/** The remote volume as the volume keys just left it, for the in-app pill. */
data class VolumeHud(val name: String, val percent: Int, val muted: Boolean, val serial: Long)

/** The hooks the rest of the app gives Connect, each a plain function so tests stand in for them. */
class ConnectHooks(
    val say: (line: String, action: String?, onAction: (() -> Unit)?) -> Unit = { _, _, _ -> },
    val phoneName: () -> String = { OctoStrings.current["connect.name_android_phone"] },
    val renamed: (String) -> Unit = {},
    val wakePlayer: () -> Unit = {},
    val holdOffers: (() -> Boolean) -> Unit = {},
    val canPlayOutside: () -> Boolean = { true },
    val stopCasting: () -> Unit = {},
    val casting: () -> Boolean = { false },
    val log: (String) -> Unit = {},
    val savedOffers: Flow<SavedQueueOffer?> = flowOf(null),
    val takeSaved: suspend (SavedQueueOffer) -> Unit = {},
    val foregrounded: () -> Unit = {},
    val lendClock: (serverNow: () -> Long, online: () -> Boolean) -> Unit = { _, _ -> },
)

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class AndroidConnect internal constructor(
    val settings: ConnectSettings,
    private val volume: PhoneVolume,
    private val sleep: SleepTimer?,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val hooks: ConnectHooks,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val monoNow: () -> Long = { SystemClock.elapsedRealtime() },
    startWaitMs: Long = PhoneExecutor.START_WAIT_MS,
    private val attachWaitMs: Long = ATTACH_WAIT_MS,
    private val leaveGraceMs: Long = LEAVE_GRACE_MS,
    private val io: CoroutineContext = Dispatchers.IO,
    private val wallNow: () -> Long = { System.currentTimeMillis() },
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        settings: ConnectSettings,
        devices: DeviceIds,
        deviceVolume: DeviceVolume,
        feedback: dagger.Lazy<Feedback>,
        sleep: SleepTimer,
        queueSync: QueueSync,
        sessions: SessionRepository,
        playback: dagger.Lazy<PlaybackConnection>,
        outputs: dagger.Lazy<app.winters.octo.output.Outputs>,
    ) : this(
        settings = settings,
        volume = AudioVolume(context, deviceVolume),
        sleep = sleep,
        scope = CoroutineScope(SupervisorJob() + ENGINE),
        main = Dispatchers.Main.immediate,
        hooks = ConnectHooks(
            say = { line, action, onAction -> feedback.get().show(line, action, onAction, wraps = true) },
            phoneName = { devices.phoneName() },
            renamed = { devices.chosenName = it },
            wakePlayer = { playback.get().connectQuietly() },
            holdOffers = { queueSync.holdOffers = it },
            canPlayOutside = { sessions.state.value.outsideMusic.showsOutside },
            stopCasting = { outputs.get().stopCasting() },
            casting = { outputs.get().current.value !is app.winters.octo.output.OutputChoice.Phone },
            log = { line -> android.util.Log.i("Octo", line) },
            savedOffers = queueSync.offer.map { it?.let(::savedOfferOf) },
            takeSaved = { saved ->
                queueSync.offer.value?.takeIf { savedOfferOf(it).changedMs == saved.changedMs }?.let { queueSync.taken(it) }
                withContext(Dispatchers.Main) {
                    playback.get().playList(
                        ListSpec.ServerQueue,
                        playWhenReady = true,
                        handlesRefusal = true,
                        shown = Shown(saved.title, saved.artist.ifBlank { null }),
                    )
                }
            },
            foregrounded = { queueSync.retryOwed() },
            lendClock = { serverNow, online ->
                queueSync.serverNow = serverNow
                queueSync.connectOnline = online
            },
        ),
    ) {
        devices.chosenName = settings.prefs.value.deviceName
        scope.launch {
            sessions.state.collect { state ->
                when (state) {
                    is SessionState.SignedIn -> {
                        val s = state.session
                        follow(
                            ConnectAccount(
                                key = s.connectAccountKey,
                                supported = s.extensions.any { it.startsWith("$CONNECT_EXTENSION:") },
                                transport = ConnectApi(s.client),
                                art = { id -> serverArt(s.sourceId, id) },
                                stations = { s.client.radioStations() },
                                signIn = s.client,
                                hasPlaces = "$CONNECT_EXTENSION:$CONNECT_PLACES_VERSION" in s.extensions,
                                files = ConnectOfferFiles(context.filesDir, sessions.servers.value.find(s.id)?.serverUrl ?: s.client.primaryUrl.toString(), s.client.username),
                            ),
                        )
                    }
                    SessionState.SignedOut -> follow(null)
                    SessionState.Loading -> Unit
                }
            }
        }
        scope.launch { sessions.passwordChanges.drop(1).collect { signInRenewed() } }
        scope.launch {
            var kept = sessions.servers.value.servers
            sessions.servers.drop(1).collect { now ->
                val gone = kept.filter { old -> now.servers.none { it.id == old.id } }
                kept = now.servers
                gone.forEach { server -> offers.forget(ConnectOfferFiles(context.filesDir, server.serverUrl, server.username)) }
            }
        }
    }

    var strings: () -> OctoCatalog = { OctoStrings.current }

    @Volatile private var account: ConnectAccount? = null
    internal val accountKey: String? get() = account?.key
    private val following = Mutex()
    @Volatile private var renewals = 0L
    @Volatile private var openedUnder = 0L
    @Volatile private var inFront = false
    private var leaveJob: Job? = null
    private var ticker: Job? = null

    @Volatile private var phonePlaying = false

    internal val ticking: Boolean get() = ticker?.isActive == true
    private var remoteTicker: Job? = null
    private var viewMono = 0L
    @Volatile private var movedFromHereUntil = 0L
    @Volatile private var stationIds: Map<String, String> = emptyMap()
    private var stationIdsFor: String? = null
    private var hudSerial = 0L

    private val phone = MutableStateFlow<PhonePlayer?>(null)

    /** This phone's own playback, whatever the session shows. */
    val local: StateFlow<PhoneNow> = phone.flatMapLatest { it?.now ?: flowOf(PhoneNow()) }.stateIn(scope, SharingStarted.Eagerly, PhoneNow())

    private val _supported = MutableStateFlow(false)
    val supported: StateFlow<Boolean> = _supported.asStateFlow()

    private val _remoteNow = MutableStateFlow<RemotePlayback?>(null)
    val remoteNow: StateFlow<RemotePlayback?> = _remoteNow.asStateFlow()

    private val _moving = MutableStateFlow<String?>(null)
    val moving: StateFlow<String?> = _moving.asStateFlow()

    private val _hud = MutableStateFlow<VolumeHud?>(null)
    val hud: StateFlow<VolumeHud?> = _hud.asStateFlow()

    val prefs: ConnectPrefs get() = settings.prefs.value

    lateinit var executor: PhoneExecutor
        private set

    val controller = ConnectController(
        scope = scope,
        transport = { account?.takeIf { it.supported && prefs.enabled }?.transport },
        onCommand = { executor.run(it) },
        monoNow = monoNow,
    )

    val publisher = ConnectPublisher(
        controller = controller,
        scope = scope,
        snapshot = ::snapshot,
        about = { DeviceAbout(deviceName(), PLATFORM, appVersion) },
        capabilities = ::capabilities,
        enabled = { prefs.enabled },
        pauseWhenElsewhere = { prefs.pauseWhenElsewhere },
        onPausedElsewhere = { by -> scope.launch { executor.playingElsewhere(by) } },
        heartbeatMs = ConnectPublisher.HEARTBEAT_PHONE_MS,
    )

    val remote = ConnectRemote(controller, scope, monoNow, ::remoteChanged, ::remoteFailed)

    /** The strip's offer: where the person's music is or was, and the tap that takes it here. */
    val offers = ConnectOffers(
        controller = controller,
        scope = scope,
        capabilities = ::capabilities,
        startLocal = { plan -> executor.startLocal(plan) },
        takeSaved = { saved -> hooks.takeSaved(saved) },
        abandonStart = { executor.abandon() },
        cancelStartHere = { executor.cancel() },
        io = io,
    )

    val offer: StateFlow<ConnectOffer> get() = offers.offer
    val earlier: StateFlow<List<ConnectPlace>> get() = offers.earlier
    val notice: StateFlow<OfferNotice?> get() = offers.notice

    @Volatile private var offerInput: OfferInput? = null

    /** Whether the strip above the bar can be seen now; where it cannot, a lost device is said in a line instead. */
    @Volatile var stripShown: Boolean = false

    val status: StateFlow<ConnectStatus> get() = controller.status
    val view: StateFlow<ConnectView> get() = controller.view
    val target: StateFlow<String?> get() = remote.target

    /** While another device is being controlled, every control acts there and none plays here. */
    val routesControls: Boolean get() = remote.targetId != null

    init {
        executor = PhoneExecutor(
            phone = ::awaitPhone,
            volume = volume,
            sleep = sleep,
            main = main,
            queueRevision = { publisher.currentQueueRevision },
            markRemoteStart = publisher::markRemoteStart,
            enabled = { prefs.enabled },
            pauseWhenElsewhere = { prefs.pauseWhenElsewhere },
            serverNow = ::serverNow,
            pausedBy = { by, because ->
                val ownMove = because == PausedBecause.MovedThere && monoNow() < movedFromHereUntil
                if (!ownMove) say(ConnectWords.pausedBy(strings(), by.ifEmpty { otherDevice() }, because))
            },
            songsStayed = { count, from -> say(strings().plural("connect.songs_stayed", count, "device" to from.ifEmpty { otherDevice() })) },
            startWaitMs = startWaitMs,
            clearRemoteStart = publisher::clearRemoteStart,
            claimPlayback = { scope.launch { publisher.claimPlayback() } },
            sounded = { scope.launch { offers.soundStarted() } },
            strings = { strings() },
            progress = controller::progress,
            startBegan = { from -> scope.launch { offers.startBegan(from) } },
            startEnded = { result -> scope.launch { offers.startEnded(result) } },
        )
        controller.addViewListener {
            viewMono = monoNow()
            offerInput = offers.input()
        }
        hooks.holdOffers { anotherDevicePlays() }
        hooks.lendClock(::serverNow) { controller.isOnline }
        start()
    }

    private fun start() {
        scope.launch {
            var sounding = false
            phone.flatMapLatest { it?.now ?: flowOf(PhoneNow()) }.collect { now ->
                publisher.changed(snapshot(now))
                phonePlaying = now.playing
                syncTicker()
                offers.setSelfPlaying(now.playing)
                val heard = now.playing && !now.buffering
                if (heard != sounding) {
                    sounding = heard
                    timing(if (heard) "sound-start" else "sound-stop", now.current?.trackId, now.positionAt(monoNow()))
                }
            }
        }
        scope.launch {
            combine(hooks.savedOffers, controller.view) { saved, view ->
                saved?.copy(changedBy = resumeSourceName(saved.trackId, saved.changedBy, view.others))
            }.distinctUntilChanged().collect { offers.setSaved(it) }
        }
        scope.launch {
            combine(offers.offer, offers.earlier, controller.status) { _, _, _ -> Unit }.collect { offerInput = offers.input() }
        }
        scope.launch { volume.changes().collect { publisher.changed() } }
        sleep?.let { timer -> scope.launch { timer.state.drop(1).collect { publisher.changed() } } }
        scope.launch {
            controller.status.collect { now ->
                if (now == ConnectStatus.Online) publisher.connected()
                if (now == ConnectStatus.Stopped) scope.launch { following.withLock { restartLocked() } }
                syncTicker()
                refreshRemote()
            }
        }
        scope.launch {
            settings.prefs.map { it.enabled }.distinctUntilChanged().drop(1).collect { on ->
                if (!on) release()
                following.withLock { syncLocked() }
            }
        }
        scope.launch {
            settings.prefs.map { it.pauseWhenElsewhere }.distinctUntilChanged().drop(1).collect { pause ->
                if (!pause) release()
            }
        }
        scope.launch {
            settings.prefs.map { it.deviceName.trim() }.distinctUntilChanged().drop(1).collectLatest { name ->
                delay(RENAME_SETTLE_MS)
                hooks.renamed(name)
                if (controller.isOnline) publisher.connected()
            }
        }
        scope.launch {
            target.collect { id ->
                offers.setControlling(id != null)
                refreshRemote()
                remoteTicker?.cancel()
                remoteTicker = if (id == null) null else scope.launch {
                    while (isActive) {
                        delay(REMOTE_TICK_MS)
                        refreshRemote()
                    }
                }
            }
        }
    }

    /** Positions are checked each second only while the phone plays and Connect is online to hear them. */
    @Synchronized
    private fun syncTicker() {
        val playing = phonePlaying && controller.isOnline
        if (playing == (ticker?.isActive == true)) return
        ticker?.cancel()
        ticker = if (!playing) null else scope.launch {
            while (isActive) {
                delay(TICK_MS)
                publisher.ticked()
            }
        }
    }

    /** The signed-in server changed (or none is): a different account signs this phone off its last one first. */
    fun follow(next: ConnectAccount?) {
        scope.launch {
            following.withLock {
                val before = account
                if (before != null && next?.key != before.key) {
                    remote.release()
                    controller.switchAccount()
                    stationIds = emptyMap()
                    stationIdsFor = null
                }
                val renewed = before != null && next != null && next.key == before.key && next.signIn !== before.signIn
                account = next
                if (next?.key != before?.key) offers.setAccount(next?.files)
                _supported.value = next?.supported == true
                if (renewed) renewals += 1
                syncLocked()
                if (renewed) restartLocked()
            }
        }
    }

    /** The same person signed in again or changed their password here: Connect stopped by the old sign-in starts again. */
    fun signInRenewed() {
        renewals += 1
        scope.launch { following.withLock { restartLocked() } }
    }

    private suspend fun restartLocked() {
        if (controller.status.value != ConnectStatus.Stopped || controller.stopReason !in ConnectController.SIGN_IN_STOPS) return
        if (openedUnder == renewals) return
        controller.forgetStop()
        syncLocked()
    }

    /** Octo came to the front, or left it. */
    fun foreground(front: Boolean) {
        inFront = front
        remote.setAway(!front)
        sync()
        if (front && controller.status.value == ConnectStatus.Offline) controller.reconnect()
        if (front) hooks.foregrounded()
    }

    /** The player service started: commands play here, and this phone stays reachable while it runs. */
    fun attach(player: PhonePlayer) {
        phone.value = player
        sync()
    }

    fun detach(player: PhonePlayer) {
        if (phone.value === player) phone.value = null
        sync()
    }

    /** Signs this phone off now (sign-out), so the others stop showing it at once. */
    suspend fun leave() {
        release()
        controller.leave()
    }

    fun reconnect() {
        if (account?.supported == true && prefs.enabled) controller.reconnect()
    }

    fun turnOn() = settings.setEnabled(true)

    private fun sync() {
        scope.launch { following.withLock { syncLocked() } }
    }

    private fun alive(): Boolean = inFront || phone.value != null

    private suspend fun syncLocked() {
        val a = account
        val wanted = a != null && a.supported && prefs.enabled
        offers.setConnect(wanted, a?.hasPlaces == true)
        leaveJob?.cancel()
        leaveJob = null
        when {
            wanted && alive() -> {
                val s = controller.status.value
                val final = controller.stopReason == ConnectStopReason.SignedOut || controller.stopReason == ConnectStopReason.Revoked
                if (s != ConnectStatus.Online && s != ConnectStatus.Connecting && s != ConnectStatus.Offline && !(s == ConnectStatus.Stopped && final)) {
                    openedUnder = renewals
                    controller.start()
                }
            }
            wanted -> leaveJob = scope.launch {
                delay(leaveGraceMs)
                following.withLock {
                    if (!alive()) controller.leave()
                }
            }
            controller.status.value != ConnectStatus.Off -> {
                release()
                if (a != null && !prefs.enabled) controller.leave(via = a.transport) else controller.stop(ConnectStopReason.TurnedOff)
            }
        }
    }

    private suspend fun awaitPhone(): PhonePlayer? {
        phone.value?.let { return it }
        withContext(main) { hooks.wakePlayer() }
        return withTimeoutOrNull(attachWaitMs) { phone.filterNotNull().first() }
    }

    fun deviceName(): String = prefs.deviceName.trim().ifEmpty { hooks.phoneName() }

    private fun capabilities() = ConnectCapabilities(
        canReceivePlayback = true,
        canControlVolume = volume.controllable,
        canPlayOutside = hooks.canPlayOutside(),
        canPlayRadio = true,
        autoplayRestricted = false,
    )

    fun serverNow(): Long {
        val v = controller.view.value
        if (v.serverNowMs <= 0L) return System.currentTimeMillis()
        return v.serverNowMs + (monoNow() - viewMono)
    }

    private fun snapshot(): LocalPlayback = snapshot(phone.value?.now?.value ?: PhoneNow())

    private fun snapshot(n: PhoneNow): LocalPlayback = LocalPlayback(
        playing = n.playing,
        buffering = n.buffering,
        positionMs = n.positionAt(monoNow()),
        playbackRate = n.speed.takeIf { it > 0f } ?: 1f,
        volume = volume.level,
        muted = volume.muted,
        shuffle = n.shuffle,
        repeat = n.repeat,
        sleepTimer = sleep?.let { s -> PhoneExecutor.sleepOf(s.state.value) { left -> serverNow() + left } },
        current = n.current?.let(::withStation),
        queue = if (n.radio) emptyList() else n.queue,
        index = if (n.radio) -1 else n.index,
        radioSeedId = n.radioSeedId,
        radio = n.radio,
    )

    private fun withStation(current: app.winters.octo.subsonic.ConnectNowPlaying): app.winters.octo.subsonic.ConnectNowPlaying {
        if (current.kind != ConnectTrackKind.RADIO) return current
        val stream = current.stationId?.trim().orEmpty()
        val id = stationIds[stream]
        if (id == null) learnStationIds()
        return current.copy(stationId = id, playableRemotely = id != null || current.stationUuid != null)
    }

    private fun learnStationIds() {
        val a = account ?: return
        if (stationIdsFor == a.key) return
        stationIdsFor = a.key
        scope.launch {
            val found = runCatching { a.stations() }.getOrNull() ?: run {
                stationIdsFor = null
                return@launch
            }
            stationIds = found.filter { it.streamUrl.isNotBlank() }.associate { it.streamUrl.trim() to it.id }
            publisher.connected()
        }
    }

    /** The server's id of a station by its stream address, once known. */
    fun stationIdOf(streamUrl: String): String? = stationIds[streamUrl.trim()]

    fun anotherDevicePlays(): Boolean {
        val v = controller.view.value
        if (!controller.isOnline) return false
        return v.activeDeviceId != null && v.activeDeviceId != v.selfDeviceId && v.active?.playing == true
    }

    fun refreshRemote() {
        _remoteNow.value = remote.snapshot()
    }

    /** Where the controlled device's song is now, on this phone's clock. */
    fun remotePositionMs(): Long = remote.snapshot()?.positionMs ?: 0L

    /** A cover of the server's, as the app draws it. */
    fun art(coverArtId: String?): String? = account?.art?.invoke(coverArtId)

    private fun remoteChanged(change: RemoteChange) {
        refreshRemote()
        when (change) {
            is RemoteChange.Lost -> {
                timing("lost", change.trackId, change.positionMs ?: 0)
                scope.launch { offers.lost(change) }
                if (!stripShown) say(strings()["connect.went_offline", "device" to change.name.ifEmpty { otherDevice() }])
            }
            is RemoteChange.HandedBack -> say(strings()["connect.handed_back", "device" to change.name.ifEmpty { otherDevice() }])
            else -> Unit
        }
    }

    private fun remoteFailed(failure: RemoteFailure) {
        if (ConnectWords.quiet(failure.result.errorCode)) return
        val words = ConnectWords.commandFailed(strings(), failure.result.errorCode, failure.device.name.ifEmpty { otherDevice() })
        val retry = failure.retry
        if (retry == null) say(words) else say(words, strings()["connect.retry"]) { scope.launch { retry() } }
    }

    private fun otherDevice(): String = strings()["connect.devices"]

    private fun say(line: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        scope.launch(main) { hooks.say(line, actionLabel, action) }
    }

    private fun send(block: suspend ConnectRemote.() -> ConnectResult) {
        scope.launch { remote.block() }
    }

    fun control(deviceId: String) {
        if (hooks.casting()) hooks.stopCasting()
        if (phone.value?.now?.value?.playing == true) scope.launch(main) { phone.value?.pauseQuietly() }
        remote.control(deviceId)
        refreshRemote()
    }

    fun stopControlling() = release()

    private fun release() {
        remote.release()
        refreshRemote()
    }

    /** Moves the music to [toId], from the device it plays on now; on success, steers it there. */
    fun moveTo(toId: String, fromId: String? = null) {
        if (_moving.value != null) return
        val v = controller.view.value
        val here = phone.value?.now?.value ?: PhoneNow()
        val from = ConnectChoice.moveSource(v, remote.targetId, here.playing, here.loaded, fromId)
        val to = v.device(toId)?.name?.ifEmpty { null } ?: otherDevice()
        val fromName = v.device(from)?.name?.ifEmpty { null } ?: otherDevice()
        _moving.value = to
        val fromHere = from == v.selfDeviceId
        if (fromHere) movedFromHereUntil = monoNow() + OWN_MOVE_QUIET_MS
        val there = toId != v.selfDeviceId
        scope.launch {
            if (there) offers.movingTo(to)
            val slow = scope.launch {
                delay(SLOW_MOVE_MS)
                if (!stripShown || !there) say(strings()["connect.moving_to", "device" to to])
                delay(StartWait.STARTING_WORDS_MS - SLOW_MOVE_MS)
                if (!stripShown) say(ConnectWords.stillStarting(strings(), to.takeIf { there }))
            }
            val result = try {
                controller.transfer(toId, from)
            } finally {
                slow.cancel()
                _moving.value = null
                if (there) offers.movingTo(null)
            }
            if (!result.ok) {
                if (ConnectWords.quiet(result.errorCode)) return@launch
                val words = ConnectWords.moveFailed(strings(), result.errorCode, to, fromName, here = !there, message = result.message)
                if (ConnectWords.moveRetries(result.errorCode)) say(words, strings()["connect.retry"]) { moveTo(toId, from) } else say(words)
                return@launch
            }
            if (fromHere && toId != v.selfDeviceId && hooks.casting()) withContext(main) { hooks.stopCasting() }
            say(ConnectWords.moved(strings(), result, to, fromName, here = toId == v.selfDeviceId))
            if (toId == v.selfDeviceId) release() else remote.control(toId)
            refreshRemote()
        }
    }

    fun moveHere() {
        val v = controller.view.value
        val self = v.selfDeviceId.takeIf { it.isNotEmpty() } ?: return
        val from = remote.targetId
            ?: v.activeDeviceId?.takeIf { it != self }
            ?: v.others.firstOrNull { it.online && it.playing }?.deviceId
            ?: return
        moveTo(self, fromId = from)
    }

    fun togglePlay() = send { togglePlay() }
    fun play() = send { play() }
    fun pause() = send { pause() }
    fun next() = send { next() }
    fun previous() = send { previous() }
    fun setShuffle(on: Boolean) = send { setShuffle(on) }
    fun cycleRepeat() = send { cycleRepeat() }
    fun jumpTo(row: Int) = send { jumpTo(row) }
    fun moveRow(from: Int, to: Int) = send { moveRow(from, to) }
    fun removeRow(row: Int) = send { removeRow(row) }

    fun seekTo(positionMs: Long) = remote.seek(positionMs)

    /** Sets the controlled device's repeat to [mode] (a wire word), one step at a time. */
    fun setRepeat(mode: String) {
        val now = remote.snapshot()?.device?.repeat ?: return
        if (now != mode) cycleRepeat()
    }

    fun remoteVolume(level: Float) = remote.setVolume(level)

    fun remoteMute(muted: Boolean) {
        val d = remote.snapshot()?.device ?: return
        if (d.muted != muted) send { toggleMute() }
    }

    /** Whether the volume keys go to the controlled device now. */
    fun takesVolumeKeys(): Boolean {
        val now = remote.snapshot() ?: return false
        return now.device.capabilities.canControlVolume && !now.reconnecting
    }

    /** A volume key while controlling: the device steps by 5% and the pill says where it is. Answers whether it was taken. */
    fun volumeKey(up: Boolean): Boolean {
        if (!takesVolumeKeys()) return false
        val d = remote.snapshot()?.device ?: return false
        val before = VolumeLevel(d.volume ?: VolumeLevel.DEFAULT_LEVEL, d.muted)
        val next = before.step(if (up) VolumeLevel.KEY_STEP else -VolumeLevel.KEY_STEP)
        if (next != before) remote.setVolume(if (next.muted) 0f else next.level)
        hudSerial += 1
        val name = d.name.ifEmpty { otherDevice() }
        _hud.value = VolumeHud(name, Math.round((if (next.muted) 0f else next.level) * 100), next.muted, hudSerial)
        return true
    }

    /** Songs picked here while steering another device play there (server ids), with a way to bring them back. */
    fun playThere(serverIds: List<String>, start: Int, shuffle: Boolean, skippedHere: Int = 0) {
        if (serverIds.isEmpty()) return say(strings()["connect.err_local_only", "from" to deviceName(), "device" to remoteName()])
        scope.launch {
            val result = remote.playTracks(serverIds, start.coerceIn(serverIds.indices), shuffle = shuffle.takeIf { it })
            if (!result.ok) return@launch
            val line = strings()["connect.playing_on", "device" to remoteName()]
            val stayed = if (skippedHere > 0) " " + strings().plural("connect.songs_stayed", skippedHere, "device" to deviceName()) else ""
            say(line + stayed, strings()["connect.move_here"]) { moveHere() }
        }
    }

    fun playStationThere(stationId: String?, stationUuid: String?) {
        if (stationId == null && stationUuid.isNullOrBlank()) return say(strings()["connect.err_radio", "device" to remoteName()])
        scope.launch {
            val result = remote.playRadio(stationId, stationUuid)
            if (result.ok) say(strings()["connect.playing_on", "device" to remoteName()], strings()["connect.move_here"]) { moveHere() }
        }
    }

    fun queueThere(serverIds: List<String>, next: Boolean) {
        if (serverIds.isEmpty()) return say(strings()["connect.err_local_only", "from" to deviceName(), "device" to remoteName()])
        scope.launch {
            val result = if (next) remote.playNext(serverIds) else remote.addToQueue(serverIds)
            if (result.ok) say(strings()[if (next) "connect.playing_next_on" else "connect.added_on", "device" to remoteName()])
        }
    }

    fun remoteName(): String = remote.snapshot()?.device?.name?.ifEmpty { null } ?: otherDevice()

    /**
     * A person started a play here (any list, Play on the notification, the lock screen, a media
     * key or the app): a start another device asked for is let go untouched, a take-here waiting
     * is dropped, and a new list starts a new listening session.
     */
    fun personPlayed(newList: Boolean) {
        executor.supersede()
        publisher.clearRemoteStart()
        scope.launch {
            if (newList) publisher.listStarted()
            offers.personPlayed()
        }
    }

    /**
     * A person paused or stopped the music here (the notification, the lock screen, a media key,
     * the app, the widget or a car): a start still on its way is cancelled, answered as superseded
     * with no words, its queue dropped once loaded, and the music stays where it was.
     */
    fun personPaused() {
        executor.cancel()
        publisher.clearRemoteStart()
    }

    /**
     * Whether a start nobody asked for here (a car connecting, earbuds going in) waits: another
     * device is controlled, or Play separately is off while music plays on another install as this
     * phone last heard (live, or held or cached under a minute old). Answered at once, never
     * waiting for Connect.
     */
    fun holdsSystemStart(): Boolean {
        if (routesControls) return true
        if (!prefs.pauseWhenElsewhere) return false
        val input = offerInput ?: return false
        return musicPlaysElsewhere(input.copy(nowMs = wallNow()))
    }

    /** A start nobody asked for that goes ahead: it never counts as a press of play, so it pauses no other device. */
    fun systemStarted() = publisher.markRemoteStart()

    /**
     * A route the person chose without a strip (the widget's Play) with nothing loaded here: takes
     * a place that is not live through take-here once Connect is online. False when there is none,
     * so the caller resumes here as before.
     */
    suspend fun systemResume(): Boolean = scope.async { offers.systemResume() }.await()

    /** The strip's main tap: Move here, Resume, or Play here from a lost device's place. */
    fun stripTap() {
        scope.launch { offers.tap() }
    }

    /** The strip's Cancel on a move here: any start here stops quietly and the music stays where it was. */
    fun stripCancel() {
        scope.launch { offers.cancelStart() }
    }

    /**
     * The strip's main tap from a place with no strip (a car's lead row), awaited: null once a
     * start here began (Now Playing shows the song loading; a later failure shows on the strip),
     * the music plays here, or the music there changed (the row shows the new offer), else the
     * words the strip would show for why it did not. Only "nothing started" times out. A tap made
     * while not online waits for Connect too.
     */
    suspend fun takeShownHere(): String? {
        val online = controller.isOnline
        val beganBefore = offers.began.value
        val job = scope.async { offers.tap() }.await() ?: return strings()["connect.cant_reach"]
        val wait = OfferRules.MOVING_GIVE_UP_MS + TAKE_SETTLE_MS + if (online) 0L else OfferRules.TAP_WAIT_MS
        val settled = withTimeoutOrNull(wait) {
            coroutineScope {
                val began = async { offers.began.first { it > beganBefore } }
                select<Unit> {
                    job.onJoin {}
                    began.onAwait {}
                }
                began.cancel()
            }
        } != null
        offers.notice.value?.let { return ConnectWords.notice(strings(), it, deviceName()) }
        if (offers.began.value > beganBefore || local.value.playing || settled) return null
        return ConnectWords.moveFailed(strings(), null, deviceName(), deviceName())
    }

    fun stripNotNow() {
        scope.launch { offers.notNow() }
    }

    fun stripNoticeSeen() {
        scope.launch { offers.clearNotice() }
    }

    /** The strip's Control: steers the device that plays, and the strip makes room for the controlling one. */
    fun stripControl(place: ConnectPlace) {
        place.deviceId?.let(::control)
    }

    /** Resume here on an Earlier row. */
    fun takeEarlier(place: ConnectPlace) {
        scope.launch { offers.takeEarlier(place) }
    }

    /** The strip's first frame for an offer of this kind, for the device steps' timing. */
    fun stripShownFor(kind: String) = timing("strip-shown $kind", null, 0)

    private fun timing(event: String, trackId: String?, positionMs: Long) {
        hooks.log("connect-timing $event ${serverNow()} ${trackId ?: "-"} $positionMs")
    }

    companion object {
        const val PLATFORM = "android"
        const val TICK_MS = 1_000L
        const val REMOTE_TICK_MS = 1_000L
        const val SLOW_MOVE_MS = 700L
        const val OWN_MOVE_QUIET_MS = 5_000L
        const val RENAME_SETTLE_MS = 600L
        const val ATTACH_WAIT_MS = 4_000L
        const val LEAVE_GRACE_MS = 8_000L
        const val TAKE_SETTLE_MS = 1_000L

        /** Connect's own thread: its engine is not made for two threads at once, so its work runs one piece at a time. */
        val ENGINE: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

        /** Connect with nothing behind it, for screenshots and previews. */
        fun standIn(settings: ConnectSettings = ConnectSettings.inMemory()): AndroidConnect =
            AndroidConnect(settings, FixedVolume(), null, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined, ConnectHooks())
    }
}

/** A volume that never changes, for tests and previews. */
class FixedVolume(start: Float = 0.5f, startMuted: Boolean = false, override val controllable: Boolean = true) : PhoneVolume {
    private var heldLevel = start
    private var heldMuted = startMuted

    override val level: Float get() = heldLevel
    override val muted: Boolean get() = heldMuted

    override fun set(level: Float) {
        heldLevel = level
    }

    override fun setMuted(muted: Boolean) {
        heldMuted = muted
    }
}

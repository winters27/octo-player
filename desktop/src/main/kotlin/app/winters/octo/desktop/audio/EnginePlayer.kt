package app.winters.octo.desktop.audio

import app.winters.octo.audio.AutomixSettings
import app.winters.octo.audio.DspSettings
import app.winters.octo.audio.EndReason
import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.EqSettings
import app.winters.octo.audio.ErrorKind
import app.winters.octo.audio.PlaybackState
import app.winters.octo.audio.ReplayGainSettings
import app.winters.octo.desktop.player.DEFAULT_OUTPUT
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.DeviceFormat
import app.winters.octo.desktop.player.OutputDevice
import app.winters.octo.desktop.player.PersonStarts
import app.winters.octo.desktop.player.PlayFormat
import app.winters.octo.desktop.player.PlayProblem
import app.winters.octo.desktop.player.PlayProblemKind
import app.winters.octo.desktop.player.PlayQueue
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.RESTART_AFTER_MS
import app.winters.octo.desktop.player.RepeatMode
import app.winters.octo.desktop.player.SavedQueue
import app.winters.octo.desktop.player.SongFormat
import app.winters.octo.desktop.player.VolumeLevel
import app.winters.octo.desktop.player.isLineup
import app.winters.octo.desktop.player.libraryFormat
import app.winters.octo.desktop.player.lineupStep
import app.winters.octo.desktop.player.liveNow
import app.winters.octo.desktop.player.shownLive
import app.winters.octo.discovery.listedLengthMs
import app.winters.octo.connection.GatewayWords
import app.winters.octo.playback.PlayFailure
import app.winters.octo.playback.QueueSource
import app.winters.octo.playback.RealLengths
import app.winters.octo.playback.isRadio
import app.winters.octo.playback.playingLengthMs
import app.winters.octo.playback.withLengthMs
import app.winters.octo.subsonic.Song
import app.winters.octo.ui.imports.RETRY_AFTER_MAX_SECONDS
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import kotlin.random.Random
import app.winters.octo.audio.RepeatMode as EngineRepeat

// What the Sound page shapes the sound through: the engine's equalizer,
// loudness and speed, and the device playing now, whose settings apply.
interface SoundTarget {
    // The id of the device sound goes to now, once one is open.
    val deviceKey: StateFlow<String?>

    fun shape(eq: EqSettings, replayGain: ReplayGainSettings, dsp: DspSettings)

    fun setCrossfade(ms: Int)

    fun setAutomix(settings: AutomixSettings)

    fun setSpeed(speed: Float, pitch: Float)
}

// The player that makes sound: the Rust audio engine, driven from the same
// queue model the silent player keeps (PlayQueue, with the shared shuffle
// rules). The engine holds the songs in the order they play, so it can join
// them gaplessly or crossfade; this keeps that list in step whenever the
// queue, the shuffle or the order changes, and follows the engine's events
// for what is heard. Every call returns at once. Positions come from the
// engine's audio clock, which says what the listener hears now.
class EnginePlayer(
    val engine: AudioEngine,
    private val sources: SongSources,
    random: Random = Random.Default,
    volume: Float = 0.8f,
    // Plays to this device at the start, or follows the default with null.
    device: String? = null,
    // Milliseconds from any fixed point, for how long a jump may take.
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    // Hands the engine the server's transition profiles of the songs about
    // to blend, when it has them.
    private val profiles: EngineProfiles? = null,
    override val lengths: RealLengths = RealLengths(),
) : DesktopPlayer, SoundTarget {
    private val queue = PlayQueue(random)
    private val lock = Any()

    override val personStarts = PersonStarts()

    private var shuffle = false
    private var repeat = RepeatMode.Off
    private var level = VolumeLevel(volume.coerceIn(0f, 1f))
    private var speed = 1f

    // The sleep timer's fade, on top of the volume.
    private var fade = 1f

    // Songs played to their end by themselves.
    private var ended = 0

    // The decoder's word on the entry that started last, and what the
    // device runs at.
    private var decoded: Pair<Long, SongFormat>? = null
    private var deviceFormat: DeviceFormat? = null

    // The decoder's length of the entry that started last, by its key.
    private var measured: Pair<Long, Long>? = null

    // What a live stream says it plays now (its StreamTitle, and the
    // address sent with it), by the entry's key.
    private var streamTitle: Triple<Long, String, String>? = null

    // The repeat the engine was last told, which is off while a station
    // plays, so a stream that stops is never started over by itself.
    private var engineRepeat: EngineRepeat = EngineRepeat.OFF

    // What the listener asked for: playing or not. The engine's own state
    // changes only override it when the engine stops by itself.
    private var playing = false
    private var buffering = false
    private var soundPlaying = false
    private var queueEnded = false
    private var problem: PlayProblem? = null
    private var deferredWebBusy: Triple<QueueEntry, String?, Int?>? = null
    private var stopAfter = false

    // Times round the current entry by repeat one, the entry they count
    // for, and the entry the engine last said had started (null after a
    // jump or a load, so the start that follows is not taken for a repeat).
    private var rounds = 0
    private var roundsOf: Long? = null
    private var lastStarted: Long? = null

    // The entry keys the engine's queue holds, in its order.
    private var mirror: List<Long> = emptyList()

    // How many times a version picked for an entry started it over, by key:
    // each restart is a new play, and its address says so (see queueItem).
    private val restarts = HashMap<Long, Int>()

    // The server song id and octoPlay token captured when each entry was opened
    // in `load()`, so mid-play library landing or replaceQueue never shifts the
    // identity of an already-playing stream.
    private val playIdentities = HashMap<Long, Pair<String, String>>()

    // Entries opened again because the server began sending another file
    // for them mid-song, once a play each: a file that keeps changing fails
    // like any other song that cannot play.
    private val reopened = HashSet<Long>()

    // Where a command sent the engine, shown until the engine is heard
    // there, since the engine does it a moment later on its own thread.
    private class Pending(val key: Long, val ms: Long, val at: Long)

    private var pending: Pending? = null

    // Times the place was moved, for PlayerState.moves.
    private var moves = 0

    // After a jump, news of other songs starting is stale until this one
    // does (or a moment has passed). Stale ticks from the track we explicitly
    // skipped away from (`skippedFrom`) never revert the skip, and active
    // buffering does not expire the wait.
    private var expecting: Long? = null
    private var expectingSince = 0L
    private val skippedFrom = LinkedHashSet<Long>()

    // The last position shown for the current entry, for the moment the
    // engine is already heard on the next one before its news arrives.
    private var lastShown = 0L

    // Final known position of the outgoing entry when switching entries or ending,
    // published once on the transition so PlayReporter reports the exact end pos.
    private var outgoingPositionMs: Long? = null
    private var publishedKey: Long? = null

    // The output chosen (DEFAULT_OUTPUT follows the system), the devices
    // there are, and the one playing now.
    private var choice: String = device ?: DEFAULT_OUTPUT
    private var devices: List<OutputDevice> = emptyList()
    private var playingOn: OutputDevice? = null
    private val _deviceKey = MutableStateFlow<String?>(null)
    override val deviceKey: StateFlow<String?> = _deviceKey

    // Asks the engine for its devices off the caller's thread, since the
    // answer comes back from the engine's own thread.
    private val background = Executors.newSingleThreadExecutor { r -> Thread(r, "octo-player").apply { isDaemon = true } }

    private val _state = MutableStateFlow(PlayerState(volume = level.level, muted = level.muted, output = defaultOutput(), outputs = listOf(defaultOutput())))
    override val state: StateFlow<PlayerState> = _state

    init {
        engine.setListener(::onEvent)
        engine.setVolume(heardLevel())
        // A steady word of where playback is, which also catches a song
        // start whose own news never came (a seek before it was heard).
        engine.setPositionInterval(POSITION_EVERY_MS)
        if (device != null) engine.setOutputDevice(device)
        refreshDevices()
    }

    // ---- Time ----

    override fun positionMs(): Long = spot().second

    // The current entry's key and where it is, read together, so the two
    // always belong to the same song.
    fun spot(): Pair<Long?, Long> {
        val heard = engine.heard()
        synchronized(lock) {
            return queue.currentEntry?.key to positionLocked(heard)
        }
    }

    private fun positionLocked(heard: Heard): Long {
        run {
            val current = queue.currentEntry ?: return 0
            val duration = durationMs(heard)
            val at = pending
            if (at != null) {
                val waited = clock() - at.at
                val arrived = keyOfItem(heard.itemId) == at.key &&
                    heard.positionMs >= at.ms - HEARD_SLACK_MS &&
                    heard.positionMs <= at.ms + waited * speed + HEARD_SLACK_MS * 2
                if (arrived || waited > PENDING_GIVE_UP_MS) {
                    pending = null
                } else {
                    return clamp(at.ms, duration).also { lastShown = it }
                }
            }
            // The engine is heard on another song for a moment: its news
            // is on the way.
            if (keyOfItem(heard.itemId) != current.key) return lastShown
            return clamp(heard.positionMs.toLong(), duration).also { lastShown = it }
        }
    }

    private fun clamp(ms: Long, duration: Long) = if (duration > 0) ms.coerceIn(0, duration) else ms.coerceAtLeast(0)

    // How long the current song is: the length of its sound once the engine
    // has opened it, and the listed one until then (a song found online can
    // be listed with a guess, or with another copy's length). Positions come
    // from the engine's clock either way, so the switch moves nothing.
    private fun durationMs(heard: Heard = engine.heard()): Long {
        val current = queue.currentEntry ?: return 0
        val here = heard.takeIf { keyOfItem(it.itemId) == current.key }
        val engineMs = measured?.takeIf { it.first == current.key }?.second ?: here?.durationMs
        return playingLengthMs(listedLengthMs(current.song), engineMs, here?.positionMs?.toLong() ?: 0)
    }

    // Takes the engine's length of an entry's song. A listing more than a
    // second off is corrected for every entry of that song, and for the
    // rows that show it; the engine is handed the corrected entries, so the
    // song's other entries never report the old listing. Answers whether
    // the queue changed.
    private fun learnLength(key: Long?, engineMs: Long?): Boolean {
        val entry = queue.songs.firstOrNull { it.key == key } ?: return false
        val ms = lengths.learn(entry.song.id, listedLengthMs(entry.song), engineMs) ?: return false
        if (!queue.updateSong(entry.song.id) { it.withLengthMs(ms) }) return false
        val current = queue.currentEntry
        if (current != null && current.key in mirror) {
            engine.replaceQueue(engineOrder().map { itemOf(it, replaceIdentity = false) }, mirror.indexOf(current.key))
        }
        return true
    }

    // ---- Transport ----

    override fun play(songs: List<Song>, start: Int, shuffle: Boolean, source: QueueSource) {
        if (songs.isNotEmpty()) personStarts.started(newList = true)
        synchronized(lock) {
            if (queue.currentEntry != null) outgoingPositionMs = positionLocked(engine.heard())
            // A lineup of stations plays in its own order; the listener's
            // shuffle stays as it was for the songs played after it.
            val lineup = isLineup(songs)
            if (!lineup) this.shuffle = shuffle
            queue.replace(songs.map(lengths::applyTo), start, shuffle && !lineup, source)
            playing = queue.currentEntry != null
            queueEnded = false
            problem = null
            load(startMs = 0, play = playing)
            publish()
        }
    }

    override fun resume() {
        state.value.let { if (it.current != null && !it.playing) personStarts.started(newList = false) }
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            if (playing) return
            playing = true
            queueEnded = false
            if (isRadio(current.song.id)) {
                // A station joins what is on air now, from a fresh
                // connection, never from sound held since it stopped.
                problem = null
                load(startMs = 0, play = true)
            } else if (problem?.song?.id == current.song.id) {
                // The song that could not play is tried again from its
                // start, in an engine queue made afresh: the engine gave up
                // on it and would not try it again by itself.
                problem = null
                load(startMs = 0, play = true)
            } else {
                // At the very end of the last song, Play starts it over; the
                // engine does the same.
                deferredWebBusy = null
                if (engine.state() == PlaybackState.ENDED) setPending(current.key, 0)
                engine.play()
            }
            publish()
        }
    }

    override fun pause() {
        if (state.value.playing) personStarts.paused()
        synchronized(lock) {
            if (!playing) return
            playing = false
            buffering = false
            soundPlaying = false
            if (isRadio(queue.currentEntry?.song?.id.orEmpty())) {
                // A station stops: its stream is let go, and what it named
                // is no longer on air.
                engine.stop()
                mirror = emptyList()
                streamTitle = null
            } else {
                engine.pause()
            }
            publish()
        }
    }

    override fun togglePlay() {
        if (state.value.playing) pause() else resume()
    }

    override fun next() {
        synchronized(lock) {
            if (queue.isLineup()) return step(forward = true)
            val next = queue.nextPosition(if (repeat == RepeatMode.One) RepeatMode.All else repeat) ?: return
            outgoingPositionMs = positionLocked(engine.heard())
            queue.moveTo(next)
            jump(play = playing)
            publish()
        }
    }

    override fun previous() {
        val at = positionMs()
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            if (queue.isLineup()) return step(forward = false)
            val back = queue.previousPosition(if (repeat == RepeatMode.One) RepeatMode.All else repeat)
            if (isRadio(current.song.id)) {
                // A live stream cannot start over: back goes to the song before.
                if (back == null) return
                queue.moveTo(back)
                jump(play = playing)
            } else if (at > RESTART_AFTER_MS || back == null) {
                deferredWebBusy = null
                engine.seek(0)
                setPending(current.key, 0)
            } else {
                outgoingPositionMs = at
                queue.moveTo(back)
                jump(play = playing)
            }
            publish()
        }
    }

    // Back or Next in a lineup: the station before or after, never round
    // from an end.
    private fun step(forward: Boolean) {
        val to = queue.lineupStep(forward) ?: return
        queue.moveTo(to)
        jump(play = playing)
        publish()
    }

    override fun seekTo(positionMs: Long) {
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            // A live stream plays on from wherever its station is.
            if (isRadio(current.song.id)) return
            val target = clamp(positionMs, durationMs())
            deferredWebBusy = null
            queueEnded = false
            engine.seek(target)
            setPending(current.key, target)
            publish()
        }
    }

    override fun skipTo(key: Long) {
        state.value.let { if (it.current != null && !it.playing) personStarts.started(newList = false) }
        synchronized(lock) {
            val prevPos = if (queue.currentEntry != null && queue.currentEntry?.key != key) positionLocked(engine.heard()) else null
            if (!queue.jumpTo(key)) return
            if (prevPos != null) outgoingPositionMs = prevPos
            playing = true
            jump(play = true)
            publish()
        }
    }

    // ---- The queue ----

    override fun playNext(songs: List<Song>, source: QueueSource) = changeQueue { queue.playNext(songs.map(lengths::applyTo), source) }

    override fun addToQueue(songs: List<Song>, source: QueueSource) = changeQueue { queue.add(songs.map(lengths::applyTo), source) }

    override fun insert(songs: List<Song>, before: Long?, source: QueueSource) = changeQueue { queue.insertBefore(songs.map(lengths::applyTo), before, source) }

    override fun moveUpcoming(from: Int, to: Int) = changeQueue { queue.moveUpcoming(from, to) }

    override fun move(keys: List<Long>, before: Long?) = changeQueue { queue.move(keys, before) }

    private fun changeQueue(change: () -> Unit) {
        synchronized(lock) {
            val wasEmpty = queue.currentEntry == null
            change()
            if (wasEmpty && queue.currentEntry != null) {
                // Songs put into an empty queue wait to be played.
                load(startMs = 0, play = false)
            } else {
                syncQueue()
            }
            publish()
        }
    }

    override fun remove(keys: List<Long>) = edited { queue.remove(keys) }

    override fun clearUpcoming() = edited { queue.clearUpcoming(); false }

    override fun replaceUpcomingMatching(
        isReplaceable: (QueueEntry) -> Boolean,
        replacement: List<Song>,
        source: QueueSource,
    ) = edited {
        val heardKey = keyOfItem(engine.heard().itemId)
        val currentKey = queue.currentEntry?.key
        val pinned = if (heardKey != null && heardKey != currentKey) setOf(heardKey) else emptySet()
        queue.replaceUpcomingMatching(
            isReplaceable = isReplaceable,
            replacement = replacement.map(lengths::applyTo),
            source = source,
            pinnedKeys = pinned,
        )
        false
    }

    override fun removePlayed() = edited { queue.removePlayed(); false }

    override fun undo(): Boolean {
        var done = false
        edited { queue.undo().also { done = it != null } == true }
        return done
    }

    // An edit that may have changed the song playing: the engine moves to
    // the new one, or stops when there is none; otherwise it takes the
    // queue as it now is.
    private fun edited(change: () -> Boolean) {
        synchronized(lock) {
            if (change()) {
                if (queue.currentEntry == null) {
                    playing = false
                    soundPlaying = false
                    load(startMs = 0, play = false)
                } else {
                    jump(play = playing)
                }
            } else {
                syncQueue()
            }
            publish()
        }
    }

    override fun clear() {
        synchronized(lock) {
            if (queue.currentEntry != null) outgoingPositionMs = positionLocked(engine.heard())
            queue.clear()
            playing = false
            buffering = false
            soundPlaying = false
            queueEnded = false
            stopAfter = false
            load(startMs = 0, play = false)
            publish()
        }
    }

    override fun setShuffle(on: Boolean) {
        synchronized(lock) {
            shuffle = on
            // A lineup keeps its order; the setting waits for songs.
            if (!queue.isLineup()) {
                queue.setShuffle(on)
                syncQueue()
            }
            publish()
        }
    }

    override fun setRepeat(mode: RepeatMode) {
        synchronized(lock) {
            repeat = mode
            val want = repeatForEngine()
            engineRepeat = want
            engine.setRepeat(want)
            publish()
        }
    }

    override fun setStopAfterCurrent(on: Boolean) {
        synchronized(lock) {
            stopAfter = on
            engine.setStopAfterCurrent(on)
            publish()
        }
    }

    override fun setVolume(volume: Float) = leveled { it.set(volume) }

    override fun setMuted(muted: Boolean) = leveled { it.mute(muted) }

    override fun fillSongs(songs: List<Song>) {
        synchronized(lock) {
            var changed = false
            songs.forEach { song -> if (queue.updateSong(song.id) { old -> song.copy(duration = song.duration.takeIf { it > 0 } ?: old.duration) }) changed = true }
            if (changed) publish()
        }
    }

    override fun stepVolume(delta: Float) = leveled { it.step(delta) }

    private fun leveled(change: (VolumeLevel) -> VolumeLevel) {
        synchronized(lock) {
            level = change(level)
            engine.setVolume(heardLevel())
            publish()
        }
    }

    override fun setFade(fade: Float) {
        synchronized(lock) {
            val next = fade.coerceIn(0f, 1f)
            if (next == this.fade) return
            this.fade = next
            engine.setVolume(heardLevel())
            publish()
        }
    }

    // What the engine plays at: the volume as heard, times the fade.
    private fun heardLevel(): Float = loudness(level.heard) * fade

    override fun selectOutput(id: String) {
        synchronized(lock) {
            choice = id
            engine.setOutputDevice(id.takeUnless { it == DEFAULT_OUTPUT })
            publish()
        }
    }

    // ---- Sound shaping ----

    override fun shape(eq: EqSettings, replayGain: ReplayGainSettings, dsp: DspSettings) {
        engine.setEq(eq)
        engine.setReplayGain(replayGain)
        engine.setDsp(dsp)
    }

    override fun setCrossfade(ms: Int) = engine.setCrossfade(ms)

    override fun setAutomix(settings: AutomixSettings) = engine.setAutomix(settings)

    override fun setSpeed(speed: Float, pitch: Float) {
        synchronized(lock) {
            this.speed = speed
            engine.setSpeed(speed, pitch)
            publish()
        }
    }

    override fun restore(saved: SavedQueue) {
        synchronized(lock) {
            shuffle = saved.shuffle
            queue.restore(saved.songs.map(lengths::applyTo), saved.order, saved.index, saved.shuffle, saved.sources)
            playing = false
            buffering = false
            soundPlaying = false
            queueEnded = false
            stopAfter = false
            problem = null
            engine.setStopAfterCurrent(false)
            load(startMs = saved.positionMs.coerceAtLeast(0), play = false)
        }
        // Repeat goes to the engine as well, and publishes.
        setRepeat(saved.repeat)
    }

    // The server's address, sign-in or headers changed: every queued song is
    // asked for afresh where it is now, from the same place in the song,
    // still playing when it was. The engine's queue is loaded anew rather
    // than replaced, so nothing of the old one (its decks' options, a song
    // marked failed) carries over. A station is an outside server's, so it
    // plays on.
    override fun reconnect() {
        val heard = engine.heard()
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            if (isRadio(current.song.id)) return
            load(startMs = positionLocked(heard), play = playing)
            publish()
        }
    }

    // A version picked for the song playing: it plays again from its start as
    // a new play, its address naming the next restart. Nothing the engine
    // learned of the old file stays: its queue is loaded anew (as reconnect
    // does), so the scouting of the songs starts over, the entry's profile is
    // taken back, and a file changing under it may be opened again once more.
    override fun restartCurrent() {
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            if (isRadio(current.song.id)) return
            restarts[current.key] = (restarts[current.key] ?: 0) + 1
            reopened.remove(current.key)
            profiles?.forgetEntry(current.key)
            playing = true
            soundPlaying = false
            queueEnded = false
            problem = null
            load(startMs = 0, play = true)
            publish()
        }
    }

    override fun reloadCurrent(preservePosition: Boolean) {
        val heard = engine.heard()
        synchronized(lock) {
            val current = queue.currentEntry ?: return
            if (isRadio(current.song.id)) return
            val wasPlaying = playing
            val savedPosMs = positionLocked(heard)
            restarts[current.key] = (restarts[current.key] ?: 0) + 1
            reopened.remove(current.key)
            profiles?.forgetEntry(current.key)
            decoded = decoded?.takeUnless { it.first == current.key }
            measured = measured?.takeUnless { it.first == current.key }
            soundPlaying = false
            queueEnded = false
            problem = null
            load(startMs = if (preservePosition) savedPosMs else 0L, play = wasPlaying)
            publish()
        }
    }

    override fun filesChanged(ids: Set<String>?) {
        profiles?.forget(ids)
        synchronized(lock) {
            val current = queue.currentEntry
            if (current != null && current.key in mirror && (ids == null || ids.isNotEmpty())) {
                val bumpedKeys = HashSet<Long>()
                for (entry in queue.songs) {
                    if (entry.key == current.key) continue
                    val matches = ids == null ||
                        entry.song.id in ids ||
                        playIdentities[entry.key]?.first?.let { it in ids } == true ||
                        sources.serverIdOf(entry.song)?.let { it in ids } == true
                    if (matches) {
                        restarts[entry.key] = (restarts[entry.key] ?: 0) + 1
                        reopened.remove(entry.key)
                        bumpedKeys += entry.key
                    }
                }
                if (bumpedKeys.isNotEmpty()) {
                    engine.replaceQueue(engineOrder().map { itemOf(it, replaceIdentity = it.key in bumpedKeys) }, mirror.indexOf(current.key))
                }
            }
            current?.let(::askProfilesNext)
        }
    }

    // The repeat the engine plays by: the listener's, and off while a
    // station plays.
    private fun repeatForEngine(): EngineRepeat = when {
        isRadio(queue.currentEntry?.song?.id.orEmpty()) -> EngineRepeat.OFF
        repeat == RepeatMode.All -> EngineRepeat.ALL
        repeat == RepeatMode.One -> EngineRepeat.ONE
        else -> EngineRepeat.OFF
    }

    private fun syncRepeat() {
        val want = repeatForEngine()
        if (want == engineRepeat) return
        engineRepeat = want
        engine.setRepeat(want)
    }

    override fun close() {
        background.shutdownNow()
        engine.close()
    }

    // The restart counts and reopen marks held now, by entry key.
    internal fun heldRestarts(): Map<Long, Int> = synchronized(lock) { HashMap(restarts) }

    internal fun heldReopened(): Set<Long> = synchronized(lock) { HashSet(reopened) }

    // ---- Keeping the engine's queue in step ----

    // The engine's queue from scratch: every entry in play order, starting
    // at the current one.
    private fun load(startMs: Long, play: Boolean) {
        deferredWebBusy = null
        lastStarted = null
        soundPlaying = false
        queueEnded = false
        val current = queue.currentEntry
        if (current == null) {
            mirror = emptyList()
            forgetGone()
            pending = null
            clearExpecting()
            engine.load(emptyList(), 0, 0, false)
            return
        }
        syncRepeat()
        val live = isRadio(current.song.id)
        // A station opened again names what is on air from scratch.
        if (live) streamTitle = null
        if (live && !play) {
            // A station waiting to be played holds no connection open: Play
            // opens it then.
            mirror = emptyList()
            forgetGone()
            pending = null
            clearExpecting()
            lastShown = 0
            engine.load(emptyList(), 0, 0, false)
            return
        }
        val ordered = engineOrder()
        val keys = ArrayList<Long>(ordered.size)
        val items = ArrayList<app.winters.octo.audio.QueueItem>(ordered.size)
        var startIndex = -1
        for (i in ordered.indices) {
            val entry = ordered[i]
            keys.add(entry.key)
            if (entry.key == current.key) startIndex = i
            items.add(itemOf(entry, replaceIdentity = true))
        }
        mirror = keys
        forgetGone()
        // A live stream starts where its station is.
        val start = if (live) 0 else startMs
        engine.load(items, startIndex, start, play)
        expect(current.key, from = publishedKey)
        setPending(current.key, start)
        askProfiles(ordered, startIndex)
    }

    // Moves the engine to the current entry: a skip within its queue when
    // it holds the entry, then its queue brought in line; a fresh load when
    // it does not.
    private fun jump(play: Boolean) {
        deferredWebBusy = null
        val current = queue.currentEntry ?: return load(0, false)
        val index = mirror.indexOf(current.key)
        if (index < 0) return load(startMs = 0, play = play)
        lastStarted = null
        soundPlaying = false
        queueEnded = false
        syncRepeat()
        engine.skipTo(index)
        if (play) engine.play()
        expect(current.key, from = publishedKey)
        setPending(current.key, 0)
        syncQueue()
        askProfilesNext(current)
    }

    // Gives the engine the whole queue in play order, when it differs from
    // what it has. Only the whole queue will do: the songs before the
    // current one change too when the shuffle does, and repeat all goes
    // round to the first of them. The engine finds the song it plays in the
    // new list by its id, so it carries on even when it moved to the next
    // song a moment before the news of it reached here.
    private fun syncQueue() {
        val current = queue.currentEntry ?: return
        if (deferredWebBusy != null && queue.upcoming.firstOrNull()?.key != deferredWebBusy?.first?.key) {
            deferredWebBusy = null
        }
        if (current.key !in mirror) return load(startMs = positionMsLocked(), play = playing)
        forgetGone()
        val ordered = engineOrder()
        val keys = ArrayList<Long>(ordered.size)
        var startIndex = -1
        for (i in ordered.indices) {
            val entry = ordered[i]
            keys.add(entry.key)
            if (entry.key == current.key) startIndex = i
        }
        if (keys == mirror) return
        val items = ArrayList<app.winters.octo.audio.QueueItem>(ordered.size)
        for (entry in ordered) items.add(itemOf(entry, replaceIdentity = false))
        engine.replaceQueue(items, startIndex)
        mirror = keys
        askProfiles(ordered, startIndex)
    }

    // Restart counts and reopen marks go with their entries: kept for every
    // entry the queue holds or an undo could bring back, so an entry put
    // back plays under the address of the play it had.
    private fun forgetGone() {
        val held = queue.heldKeys
        restarts.keys.retainAll(held)
        reopened.retainAll(held)
        playIdentities.keys.retainAll(held)
    }

    // The playing entry and the one after it get their profiles, so a
    // song's profile is usually there from when it is next.
    private fun askProfiles(ordered: List<QueueEntry>, at: Int) {
        val profiles = profiles ?: return
        val current = ordered.getOrNull(at) ?: return
        val next = ordered.getOrNull(at + 1)
        profiles.follow(if (next != null) listOf(current, next) else listOf(current))
    }

    private fun askProfilesNext(current: QueueEntry) {
        val profiles = profiles ?: return
        val next = if (isRadio(current.song.id)) null else queue.nextPosition(repeat)?.let { queue.songs.getOrNull(it) }
        profiles.follow(if (next != null) listOf(current, next) else listOf(current))
    }

    // Every entry, in the order they play.
    private fun inPlayOrder(): List<QueueEntry> {
        val songs = queue.songs
        val playOrder = queue.playOrder
        val result = ArrayList<QueueEntry>(playOrder.size)
        for (idx in playOrder) result.add(songs[idx])
        return result
    }

    // What the engine holds: every entry in play order, or a station alone
    // while one plays, so a stream that fails stops there rather than
    // moving on by itself; Back and Next load the next one.
    private fun engineOrder(): List<QueueEntry> {
        val current = queue.currentEntry
        if (current != null && isRadio(current.song.id)) return listOf(current)
        return inPlayOrder()
    }

    private fun positionMsLocked(): Long = pending?.ms ?: lastShown

    // An entry as the engine takes it, its address naming this play of it.
    private fun itemOf(entry: QueueEntry, replaceIdentity: Boolean): app.winters.octo.audio.QueueItem {
        val restartCount = restarts[entry.key] ?: 0
        if (sources is FastQueueSources) {
            return (sources as FastQueueSources).buildItem(entry, restartCount) { id, token ->
                recordPlayIdentity(entry.key, id, token, replaceIdentity)
            }
        }
        val address = sources.addressOf(entry, restartCount)
        recordPlayIdentity(entry.key, address?.playId, address?.playToken, replaceIdentity)
        return queueItem(entry, address)
    }

    private fun recordPlayIdentity(key: Long, id: String?, token: String?, replaceIdentity: Boolean) {
        if (replaceIdentity) {
            if (id != null && token != null) {
                playIdentities[key] = id to token
            } else {
                playIdentities.remove(key)
            }
        } else if (id != null && token != null) {
            playIdentities.putIfAbsent(key, id to token)
        }
    }

    private fun holdAt(entry: QueueEntry) {
        deferredWebBusy = null
        if (queue.currentEntry?.key != entry.key) queue.jumpTo(entry.key)
        playing = false
        buffering = false
        soundPlaying = false
        clearExpecting()
        engine.stop()
        mirror = emptyList()
    }

    private fun expect(key: Long, from: Long? = null) {
        expecting?.takeIf { it != key }?.let { skippedFrom.add(it) }
        from?.takeIf { it != key }?.let { skippedFrom.add(it) }
        skippedFrom.remove(key)
        expecting = key
        expectingSince = clock()
    }

    private fun clearExpecting() {
        expecting = null
        skippedFrom.clear()
    }

    // A jump's song is awaited, and not for so long that it never came.
    // Late events from any outgoing track we skipped away from never snap the
    // UI back, and active buffering keeps waiting for position ticks while the
    // stream opens.
    private fun stillExpecting(candidateKey: Long? = null, extendWhileBuffering: Boolean = true): Boolean {
        if (expecting == null) return false
        if (candidateKey != null && candidateKey in skippedFrom) return true
        return (extendWhileBuffering && buffering) || clock() - expectingSince < EXPECT_MS
    }

    private fun setPending(key: Long, ms: Long) {
        moves++
        pending = Pending(key, ms, clock())
        lastShown = ms
    }

    // ---- The engine's news ----

    private fun onEvent(event: EngineEvent) {
        var devicesMoved = false
        synchronized(lock) {
            when (event) {
                is EngineEvent.TrackStarted -> {
                    val key = keyOfItem(event.itemId)
                    if (key == deferredWebBusy?.first?.key) deferredWebBusy = null
                    val entry = queue.songs.firstOrNull { it.key == key }
                    val info = event.info
                    if (entry != null && info != null) decoded = entry.key to songFormatOf(info, entry.song)
                    if (entry != null) info?.durationMs?.toLong()?.let { measured = entry.key to it }
                    learnLength(key, info?.durationMs?.toLong())
                    started(key)
                    if (queue.currentEntry?.key == key && playing && !buffering) {
                        soundPlaying = true
                    }
                }
                is EngineEvent.TrackEnded -> if (event.reason == EndReason.FINISHED) {
                    val key = keyOfItem(event.itemId)
                    if (key == queue.currentEntry?.key) {
                        val finalPos = maxOf(lastShown, durationMs().takeIf { it > 0 } ?: 0L)
                        outgoingPositionMs = finalPos
                    }
                    if (queue.songs.any { it.key == key }) ended++
                    val wasStopAfter = stopAfter
                    val deferred = deferredWebBusy
                    deferredWebBusy = null
                    finished(key)
                    if (!wasStopAfter && repeat != RepeatMode.One && deferred != null && queue.upcoming.firstOrNull()?.key == deferred.first.key) {
                        holdAt(deferred.first)
                        problem = PlayProblem("", deferred.first.song, deferred.second, PlayProblemKind.WebBusy, deferred.third)
                    }
                }
                is EngineEvent.Buffering -> {
                    buffering = playing
                    soundPlaying = false
                }
                is EngineEvent.Ready -> buffering = false
                is EngineEvent.StateChanged -> when (event.state) {
                    PlaybackState.BUFFERING -> {
                        buffering = playing
                        soundPlaying = false
                    }
                    PlaybackState.PLAYING -> buffering = false
                    else -> {
                        buffering = false
                        soundPlaying = false
                    }
                }
                EngineEvent.QueueEnded -> {
                    val endPos = maxOf(lastShown, positionLocked(engine.heard()))
                    outgoingPositionMs = maxOf(outgoingPositionMs ?: 0L, endPos)
                    val deferred = deferredWebBusy
                    deferredWebBusy = null
                    if (!stopAfter && repeat != RepeatMode.One && deferred != null && queue.upcoming.firstOrNull()?.key == deferred.first.key) {
                        holdAt(deferred.first)
                        problem = PlayProblem("", deferred.first.song, deferred.second, PlayProblemKind.WebBusy, deferred.third)
                    } else {
                        playing = false
                        buffering = false
                        soundPlaying = false
                        queueEnded = true
                        stopAfter = false
                    }
                }
                is EngineEvent.Error -> {
                    val failed = keyOfItem(event.itemId)?.let { key -> queue.songs.firstOrNull { it.key == key } }
                    // The server began sending another file for the song
                    // playing: it opens again where it was, in an engine queue
                    // made afresh, once a play of the entry.
                    val current = queue.currentEntry?.key
                    val upcomingKey = queue.upcoming.firstOrNull()?.key
                    val retryAfter = clampRetryAfterSeconds(event.retryAfterSecs)
                    val detail = event.message.takeIf(String::isNotBlank)
                    if (event.kind == ErrorKind.FILE_CHANGED && failed != null && failed.key == current && reopened.add(failed.key)) {
                        load(startMs = positionLocked(engine.heard()), play = playing)
                    } else if (failed != null && webBusy(event.kind, event.message, failed.song) && (failed.key == current || failed.key == expecting)) {
                        holdAt(failed)
                        problem = PlayProblem("", failed.song, detail, PlayProblemKind.WebBusy, retryAfter)
                    } else if (failed != null && webBusy(event.kind, event.message, failed.song) && failed.key == upcomingKey) {
                        if (!playing) {
                            // User paused: do not jump tracks or arm an unprompted auto-resume.
                        } else if (soundPlaying || buffering || lastStarted == current) {
                            deferredWebBusy = Triple(failed, detail, retryAfter)
                        } else {
                            holdAt(failed)
                            problem = PlayProblem("", failed.song, detail, PlayProblemKind.WebBusy, retryAfter)
                        }
                    } else {
                        if (failed == null || failed.key == current) soundPlaying = false
                        val gone = failed != null && failed.song.isExternal && !isRadio(failed.song.id) && event.kind == ErrorKind.NOT_FOUND
                        problem = PlayProblem(
                            plainWords(event.kind, failed?.song?.isExternal == true),
                            failed?.song,
                            detail,
                            if (gone) PlayProblemKind.WebGone else PlayProblemKind.Failed,
                        )
                        if (event.itemId == null || keyOfItem(event.itemId) == expecting) clearExpecting()
                        // The engine holds on HTTP 429 so web tracks never cascade through the queue;
                        // for a non-external library track, advance past the refusal here instead of hanging.
                        if (failed != null && !failed.song.isExternal && failed.key == current && answeredStatus(event.message) == TOO_MANY_REQUESTS) {
                            val next = queue.upcoming.firstOrNull()
                            if (next != null) {
                                queue.jumpTo(next.key)
                                jump(playing)
                            } else {
                                playing = false
                                buffering = false
                                engine.stop()
                            }
                        }
                    }
                }
                is EngineEvent.StreamTitle -> {
                    val key = keyOfItem(event.itemId) ?: return
                    if (queue.songs.none { it.key == key }) return
                    streamTitle = Triple(key, event.title, event.url)
                }
                is EngineEvent.Position -> {
                    val key = keyOfItem(event.itemId)
                    // The engine's length of the song heard, which a
                    // stream may only learn after it started. The decoder's
                    // word at the start, when it gave one, stands.
                    val heard = engine.heard().takeIf { keyOfItem(it.itemId) == key }
                    val corrected = learnLength(key, measured?.takeIf { it.first == key }?.second ?: heard?.durationMs)
                    if (key == queue.currentEntry?.key && pending == null) {
                        lastShown = clamp(event.positionMs.toLong(), if (heard != null) durationMs(heard) else durationMs())
                    }
                    val stateMoved = when {
                        key == expecting -> {
                            clearExpecting()
                            true
                        }
                        // Heard on another song with no word of it
                        // starting, and nothing awaited (or the song a
                        // jump went for never came): follow it.
                        key != queue.currentEntry?.key && !stillExpecting(key) -> {
                            started(key)
                            true
                        }
                        corrected || (heard != null && durationMs(heard) != _state.value.durationMs) -> true
                        else -> false
                    }
                    val becameAudible = key == queue.currentEntry?.key && playing && !buffering && !soundPlaying
                    if (becameAudible) soundPlaying = true
                    if (!stateMoved && !becameAudible) return
                }
                // How the next song will follow, for checking blends in the field.
                is EngineEvent.TransitionPlanned -> {
                    System.err.println(event.reason)
                    return
                }
                is EngineEvent.DeviceChanged -> {
                    playingOn = event.device?.let { OutputDevice(it.id, it.name) }
                    deviceFormat = event.format?.let(::deviceFormatOf)
                    _deviceKey.value = event.device?.id
                    devicesMoved = true
                }
                else -> return
            }
            publish()
        }
        if (devicesMoved) refreshDevices()
    }

    // A song began to be heard.
    private fun started(key: Long?) {
        // News from a queue since replaced.
        if (key == null || queue.songs.none { it.key == key }) return
        val waiting = expecting
        if (waiting != null && key != waiting) {
            if (stillExpecting(key, extendWhileBuffering = false)) return
            // The song a jump went for never came: what is heard wins.
            clearExpecting()
        }
        if (key == waiting) clearExpecting()
        if (queue.currentEntry?.key != key) {
            if (queue.currentEntry != null && outgoingPositionMs == null) {
                outgoingPositionMs = lastShown
            }
            queue.jumpTo(key)
            lastShown = 0
        } else if (key == lastStarted && !isRadio(queue.currentEntry?.song?.id.orEmpty())) {
            // The same entry started again by itself: repeat one. A live
            // stream starts again only to catch up with its station.
            rounds++
        }
        lastStarted = key
        if (pending?.key != key) pending = null
        problem = null
        queue.currentEntry?.let(::askProfilesNext)
    }

    // A song played to its end. With stop-after-current, the engine is now
    // paused at the start of what follows.
    private fun finished(key: Long?) {
        if (!stopAfter || key != queue.currentEntry?.key) return
        stopAfter = false
        playing = false
        soundPlaying = false
        val next = if (repeat == RepeatMode.One) queue.current else queue.nextPosition(repeat)
        if (next != null) {
            queue.moveTo(next)
            queue.currentEntry?.let { setPending(it.key, 0) }
        }
    }

    private fun refreshDevices() {
        runCatching {
            background.execute {
                val listed = runCatching { engine.devices() }.getOrDefault(emptyList())
                val current = runCatching { engine.currentDevice() }.getOrNull()
                val format = runCatching { engine.outputFormat() }.getOrNull()
                synchronized(lock) {
                    devices = listed.map { OutputDevice(it.id, it.name) }
                    if (format != null) deviceFormat = deviceFormatOf(format)
                    if (current != null) {
                        playingOn = OutputDevice(current.id, current.name)
                        _deviceKey.value = current.id
                    }
                    publish()
                }
            }
        }
    }

    private fun defaultOutput(): OutputDevice {
        val name = playingOn?.takeIf { choice == DEFAULT_OUTPUT }?.name
        return OutputDevice(DEFAULT_OUTPUT, if (name != null) "System default ($name)" else "System default")
    }

    private fun publish() {
        val key = queue.currentEntry?.key
        if (key != roundsOf) {
            roundsOf = key
            rounds = 0
        }
        val outputs = listOf(defaultOutput()) + devices
        val said = streamTitle?.takeIf { it.first == key }
        val live = queue.liveNow(said?.second, said?.third)
        val identity = key?.let { playIdentities[it] }
        val transitionOutgoing = if (key != publishedKey || queueEnded) outgoingPositionMs else null
        publishedKey = key
        if (key != null && !queueEnded) outgoingPositionMs = null
        _state.value = PlayerState(
            queue = queue.songs,
            // A station shows what it has on air; only the current entry
            // carries it, so a saved queue keeps the station.
            current = queue.currentEntry?.let { if (live != null) it.copy(song = shownLive(it.song, live.shown)) else it },
            upcoming = queue.upcoming,
            played = queue.played,
            rounds = rounds,
            playing = playing,
            shuffle = shuffle,
            repeat = repeat,
            volume = level.level,
            muted = level.muted,
            durationMs = durationMs(),
            output = outputs.firstOrNull { it.id == choice } ?: outputs.first(),
            outputs = outputs,
            problem = problem,
            buffering = buffering,
            stopAfterCurrent = stopAfter,
            speed = speed,
            playingOn = playingOn,
            format = formatNow(),
            fade = fade,
            ended = ended,
            canUndo = queue.canUndo,
            moves = moves,
            live = live,
            soundPlaying = soundPlaying,
            playId = identity?.first,
            playToken = identity?.second,
            queueEnded = queueEnded,
            outgoingPositionMs = transitionOutgoing,
        )
    }

    // The current song's format, the decoder's once it started and the
    // library's until then, with the device's.
    private fun formatNow(): PlayFormat? {
        val current = queue.currentEntry
        val song = decoded?.takeIf { it.first == current?.key }?.second ?: current?.song?.let(::libraryFormat)
        if (song == null && deviceFormat == null) return null
        return PlayFormat(song, deviceFormat)
    }

    private companion object {
        // A jump's target is shown for at most this long if the engine is
        // never heard there (a song that fails to open, say).
        const val PENDING_GIVE_UP_MS = 3_000L
        const val HEARD_SLACK_MS = 150L
        const val EXPECT_MS = 3_000L
        const val POSITION_EVERY_MS = 250
    }
}

// The volume slider's 0 to 1 as a level: squared, so the slider's middle
// sounds like the middle rather than nearly full.
fun loudness(volume: Float): Float = volume.coerceIn(0f, 1f).let { it * it }

// Why a song would not play, in plain words, the same as the phone's. A
// song found online (`outside`) was never on the server, so a "not found"
// for it is the server not sending it. A sign-in page that answered in the
// song's place is said as such.
fun webBusy(kind: ErrorKind, message: String, song: Song): Boolean =
    kind == ErrorKind.HTTP && song.isExternal && !isRadio(song.id) && answeredStatus(message) == TOO_MANY_REQUESTS

fun answeredStatus(message: String): Int? = ANSWERED.find(message)?.groupValues?.get(1)?.toIntOrNull()

fun clampRetryAfterSeconds(raw: ULong?): Int? =
    raw?.takeIf { it > 0uL }?.coerceAtMost(RETRY_AFTER_MAX_SECONDS.toULong())?.toInt()

private val ANSWERED = Regex("""server answered (\d{3})""")
private const val TOO_MANY_REQUESTS = 429

fun plainWords(kind: ErrorKind, outside: Boolean = false): String {
    if (kind == ErrorKind.SIGN_IN_PAGE) return GatewayWords.PLAY_FAILURE
    return when (kind) {
        ErrorKind.NOT_FOUND -> if (outside) PlayFailure.Refused else PlayFailure.Missing
        ErrorKind.HTTP -> PlayFailure.Refused
        ErrorKind.NETWORK -> PlayFailure.Unreachable
        ErrorKind.UNSUPPORTED -> PlayFailure.Unsupported
        ErrorKind.DECODE -> PlayFailure.Damaged
        ErrorKind.DEVICE -> PlayFailure.Device
        else -> PlayFailure.Other
    }.words
}

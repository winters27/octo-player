package app.winters.octo.player

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.winters.octo.ambient.AmbientArea
import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.ambient.AmbientPrefs
import app.winters.octo.ambient.AmbientStrength
import app.winters.octo.playback.AutomixSettings
import app.winters.octo.playback.BETWEEN_SONGS_SETTINGS_VERSION
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.playback.BetweenSongsKeys
import app.winters.octo.playback.BetweenSongsWrite
import app.winters.octo.playback.CopyPreference
import app.winters.octo.playback.DEFAULT_CROSSFADE_SECONDS
import app.winters.octo.playback.DownloadFormat
import app.winters.octo.playback.FadeCurve
import app.winters.octo.playback.LONGEST_CROSSFADE_SECONDS
import app.winters.octo.playback.PITCH_RANGE_SEMITONES
import app.winters.octo.playback.Pace
import app.winters.octo.playback.RestoredBetweenSongs
import app.winters.octo.playback.ResumeWindow
import app.winters.octo.playback.SHORTEST_CROSSFADE_SECONDS
import app.winters.octo.playback.StartAfter
import app.winters.octo.playback.StoredBetweenSongs
import app.winters.octo.playback.StreamQuality
import app.winters.octo.playback.automixSettingsOf
import app.winters.octo.playback.betweenSongsEdit
import app.winters.octo.playback.crossfadeMsOf
import app.winters.octo.playback.effectiveResumeWindow
import app.winters.octo.playback.firstReadBetweenSongsWrite
import app.winters.octo.playback.needsResumeWindowReconcile
import app.winters.octo.playback.paceOf
import app.winters.octo.playback.readBetweenSongs
import app.winters.octo.playback.resolveResumeWindow
import app.winters.octo.playback.restoredBetweenSongs
import app.winters.octo.playback.snapSpeed
import app.winters.octo.playback.streamFormatOf
import app.winters.octo.player.immersive.BackgroundPrefs
import app.winters.octo.radio.DEFAULT_RADIO_DISCOVERY_PERCENT
import app.winters.octo.radio.RadioAdventure
import app.winters.octo.radio.RadioDiscovery
import app.winters.octo.radio.RadioTuning
import app.winters.octo.radio.RadioVariety
import app.winters.octo.radio.clampDiscoveryPercent
import app.winters.octo.radio.legacyRadioDiscoveryMirror
import app.winters.octo.radio.needsDiscoveryReconcile
import app.winters.octo.radio.resolveRadioDiscoveryPercent
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.effectiveLibraryOnly
import app.winters.octo.theme.AccentChoice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import javax.inject.Inject
import javax.inject.Singleton

// How the full player looks and plays. The defaults are what a new install
// gets. A backup saves all of it.
@Serializable
data class PlayerPrefs(
    // Whether the player's background moves, on phones that can draw it
    // moving. Off holds it still.
    val liveBackground: Boolean = true,
    // What the player's background is, and how it is drawn.
    val background: BackgroundPrefs = BackgroundPrefs(),
    // What plays between two songs (Gapless, Crossfade or Automix), and
    // whether that choice is stored: a device that never chose shows
    // Automix without storing it. A backup writes these itself.
    @Transient val betweenSongs: BetweenSongs = BetweenSongs.Automix,
    @Transient val betweenSongsStored: Boolean = false,
    // Crossfade's length in seconds and its curve. Automix picks its own
    // lengths and curves.
    val crossfadeSeconds: Int = DEFAULT_CROSSFADE_SECONDS,
    // Automix's own two: filter sweeps thin the songs out as they cross,
    // and matching the tempo nudges the next song's speed.
    val filterSweeps: Boolean = true,
    val matchTempo: Boolean = true,
    val crossfadeCurve: FadeCurve = FadeCurve.EqualPower,
    // Looking lyrics up online when the server and the song's files have none.
    val lyricsOnline: Boolean = true,
    // How fast music plays, whether the voice keeps its pitch at other
    // speeds, and a pitch shift in semitones on top.
    val speed: Float = 1f,
    val keepPitch: Boolean = true,
    val pitchSemitones: Int = 0,
    // Quiet stretches inside songs are skipped.
    val skipSilence: Boolean = false,
    // Similar songs keep playing once the queue runs out.
    val autoplay: Boolean = true,
    val radioDiscoveryPercent: Int = DEFAULT_RADIO_DISCOVERY_PERCENT,
    val radioDiscovery: RadioDiscovery = legacyRadioDiscoveryMirror(DEFAULT_RADIO_DISCOVERY_PERCENT),
    val radioAdventure: RadioAdventure = RadioAdventure.Balanced,
    val radioVariety: RadioVariety = RadioVariety.Normal,
    val radioFavorites: Boolean = false,
    // Carrying on when headphones come back: over a cable, over Bluetooth,
    // and how long after disconnecting it still resumes (or Resume anyway).
    // `resumeAlways` is mirrored for older builds and backups.
    val resumeWired: Boolean = false,
    val resumeBluetooth: Boolean = false,
    val resumeAlways: Boolean = false,
    val resumeWindow: ResumeWindow = ResumeWindow.Min10,
    // The artwork's colours glowing behind the rest of the app.
    val ambient: AmbientPrefs = AmbientPrefs(),
    // What moves only for show holds still: the lyrics' ripple and bloom,
    // and the moving backgrounds.
    val reduceMotion: Boolean = false,
    // Casting: whether TVs and speakers found as media renderers (DLNA)
    // are offered, and whether music keeps playing on the phone when
    // casting ends by itself (otherwise it pauses).
    val castRenderers: Boolean = true,
    val castKeepPlaying: Boolean = false,
    // The person's Library songs only: albums, search, artists and radio
    // leave out songs found online. Read through libraryOnly(mode), which a
    // server with songs found online off also turns on.
    @SerialName("libraryOnly") val libraryOnlyChoice: Boolean = false,
    // What swiping a song row right does.
    val swipeAction: SwipeAction = SwipeAction.PlayNext,
    // The accent the app is drawn in, or the playing cover's.
    val accent: AccentChoice = AccentChoice.Octo,
    // Whether the glass (the bar, glazed buttons and sheets) takes the
    // accent too, or keeps the theme's own accent.
    val glassTint: Boolean = false,
    // Where an album's animated art plays: in place of the cover, filling
    // the player, or nowhere. Kept by its key ("square", "full_screen",
    // "off"), as the other apps keep it.
    @Serializable(with = AnimatedArtByKey::class) val animatedArt: AnimatedArtSetting = AnimatedArtSetting.Default,
) {
    // What the player uses: the longest blend, or 0 for none.
    val crossfadeMs: Long get() = crossfadeMsOf(betweenSongs, crossfadeSeconds)

    // How the player plans the blends.
    val automix: AutomixSettings
        get() = automixSettingsOf(betweenSongs, crossfadeSeconds, crossfadeCurve, filterSweeps, matchTempo)

    // The speed and pitch the player is set to.
    val pace: Pace get() = paceOf(speed, keepPitch, pitchSemitones)

    // Whether speed and pitch are as they came.
    val paceIsDefault: Boolean get() = speed == 1f && keepPitch && pitchSemitones == 0

    // How radio and Autoplay pick their songs.
    val radioTuning: RadioTuning get() = RadioTuning(radioDiscoveryPercent, radioAdventure, radioVariety, radioFavorites)

    // Library songs only as it holds on a server in `mode`. A bare
    // `libraryOnly` names this function, so a read that forgets the server
    // does not compile.
    fun libraryOnly(mode: OutsideMusic): Boolean = effectiveLibraryOnly(libraryOnlyChoice, mode)
}

// Where songs play from when a server is connected, and how big a stream
// is on Wi-Fi and on mobile data: Original (the file as it is) by default
// on both, a smaller copy when chosen. `format` is the picked Streaming
// format, null until one is picked; `sentAs` is the one in use.
@Serializable
data class StreamPrefs(
    val copies: CopyPreference = CopyPreference.PhoneFirst,
    val wifi: StreamQuality = StreamQuality.Original,
    val mobile: StreamQuality = StreamQuality.Original,
    // How much of a stream is ready before a song starts.
    val startAfter: StartAfter = StartAfter.Short,
    val format: DownloadFormat? = null,
) {
    val sentAs: DownloadFormat get() = streamFormatOf(format, hadSmallerStreams = wifi.kbps != null || mobile.kbps != null)
}

// The Animated art choice written by its key, the same in every app's
// backups; one this app does not know reads as Square.
object AnimatedArtByKey : KSerializer<AnimatedArtSetting> {
    override val descriptor = PrimitiveSerialDescriptor("AnimatedArtSetting", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: AnimatedArtSetting) = encoder.encodeString(value.key)

    override fun deserialize(decoder: Decoder): AnimatedArtSetting = AnimatedArtSetting.fromKey(decoder.decodeString())
}

// The range Crossfade's length can be set to.
val CrossfadeSecondsRange = SHORTEST_CROSSFADE_SECONDS..LONGEST_CROSSFADE_SECONDS

// A change to one Between songs setting. Every write of these settings is
// one of them, made through PlayerSettings.editBetweenSongs.
sealed interface BetweenSongsChange {
    data class Choose(val choice: BetweenSongs) : BetweenSongsChange

    data class Length(val seconds: Int) : BetweenSongsChange

    data class Curve(val curve: FadeCurve) : BetweenSongsChange

    data class FilterSweeps(val on: Boolean) : BetweenSongsChange

    data class MatchTempo(val on: Boolean) : BetweenSongsChange
}

// What the player's settings need done when they are first read.
internal val playerMigrations: List<DataMigration<Preferences>> = listOf(BetweenSongsFirstRead, RadioDiscoveryReconcile, ResumeWindowReconcile)

private val Context.playerPrefs by preferencesDataStore("player", produceMigrations = { playerMigrations })
private val LIVE_BACKGROUND = booleanPreferencesKey("live_background")

// The Between songs keys. `crossfade` and `smart_transitions` are what
// older apps read in place of `between_songs`: they are only read to tell
// an untouched device, and written beside every write of the choice.
private val BETWEEN_SONGS = stringPreferencesKey(BetweenSongsKeys.BETWEEN_SONGS)
private val CROSSFADE = booleanPreferencesKey(BetweenSongsKeys.CROSSFADE)
private val CROSSFADE_SECONDS = intPreferencesKey(BetweenSongsKeys.CROSSFADE_SECONDS)
private val SMART_TRANSITIONS = booleanPreferencesKey(BetweenSongsKeys.SMART_TRANSITIONS)
private val FILTER_SWEEPS = booleanPreferencesKey(BetweenSongsKeys.FILTER_SWEEPS)
private val MATCH_TEMPO = booleanPreferencesKey(BetweenSongsKeys.MATCH_TEMPO)
private val CROSSFADE_CURVE = stringPreferencesKey(BetweenSongsKeys.CROSSFADE_CURVE)
private val betweenSongsKeyNamed: Map<String, Preferences.Key<*>> =
    listOf(BETWEEN_SONGS, CROSSFADE, CROSSFADE_SECONDS, SMART_TRANSITIONS, FILTER_SWEEPS, MATCH_TEMPO, CROSSFADE_CURVE).associateBy { it.name }
private val LYRICS_ONLINE = booleanPreferencesKey("lyrics_online")
private val SPEED = floatPreferencesKey("speed")
private val KEEP_PITCH = booleanPreferencesKey("keep_pitch")
private val PITCH_SEMITONES = intPreferencesKey("pitch_semitones")
private val SKIP_SILENCE = booleanPreferencesKey("skip_silence")
private val AUTOPLAY = booleanPreferencesKey("autoplay")
private val RADIO_DISCOVERY = stringPreferencesKey("radio_discovery")
private val RADIO_DISCOVERY_PERCENT = intPreferencesKey("radio_discovery_percent")
private val RADIO_ADVENTURE = stringPreferencesKey("radio_adventure")
private val RADIO_VARIETY = stringPreferencesKey("radio_variety")
private val RADIO_FAVORITES = booleanPreferencesKey("radio_favorites")
private val RESUME_WIRED = booleanPreferencesKey("resume_wired")
private val RESUME_BLUETOOTH = booleanPreferencesKey("resume_bluetooth")
private val RESUME_ALWAYS = booleanPreferencesKey("resume_always")
private val RESUME_WINDOW = stringPreferencesKey("resume_window")
private val COPIES = stringPreferencesKey("copies")
private val AMBIENT_STRENGTH = stringPreferencesKey("ambient_strength")
private val AMBIENT_HOME = booleanPreferencesKey("ambient_home")
private val AMBIENT_LIBRARY = booleanPreferencesKey("ambient_library")
private val AMBIENT_SEARCH = booleanPreferencesKey("ambient_search")
private val AMBIENT_SETTINGS = booleanPreferencesKey("ambient_settings")
private val AMBIENT_BAR = booleanPreferencesKey("ambient_bar")
private val AMBIENT_PAGE_ARTWORK = booleanPreferencesKey("ambient_page_artwork")
internal val STREAM_WIFI = stringPreferencesKey("stream_wifi")
internal val STREAM_MOBILE = stringPreferencesKey("stream_mobile")
internal val STREAM_FORMAT = stringPreferencesKey("stream_format")
private val START_AFTER = stringPreferencesKey("start_after")
private val BACKGROUND_MODE = stringPreferencesKey("immersive_background")
private val BACKGROUND_BRIGHTNESS_CAP = intPreferencesKey("immersive_bg_brightness_cap")
private val BACKGROUND_SATURATION = intPreferencesKey("immersive_bg_saturation")
private val BACKGROUND_CONTRAST = floatPreferencesKey("immersive_bg_contrast")
private val BACKGROUND_USE_BPM = booleanPreferencesKey("immersive_bg_use_bpm")
private val BACKGROUND_FPS = intPreferencesKey("immersive_bg_fps")
private val BACKGROUND_SPEED = intPreferencesKey("immersive_bg_speed")
private val REDUCE_MOTION = booleanPreferencesKey("reduce_motion")
private val CAST_RENDERERS = booleanPreferencesKey("cast_renderers")
private val CAST_KEEP_PLAYING = booleanPreferencesKey("cast_keep_playing")
private val LIBRARY_ONLY = booleanPreferencesKey("library_only")
private val SWIPE_ACTION = stringPreferencesKey("swipe_action")
private val ACCENT = stringPreferencesKey("accent_color")
private val GLASS_TINT = booleanPreferencesKey("accent_glass")
internal val ANIMATED_ART = stringPreferencesKey(AnimatedArtSetting.PREF_KEY)

// A saved choice, or the default when nothing (or something unknown) is saved.
private inline fun <reified T : Enum<T>> choice(name: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: default

// The Animated art choice as stored, by its key; Square when nothing (or
// something unknown) is stored.
internal fun animatedArtOf(stored: Preferences): AnimatedArtSetting = AnimatedArtSetting.fromKey(stored[ANIMATED_ART])

// The streaming choices as stored, each one not stored yet at its default.
internal fun streamPrefsOf(stored: Preferences): StreamPrefs {
    val defaults = StreamPrefs()
    return StreamPrefs(
        copies = choice(stored[COPIES], defaults.copies),
        wifi = choice(stored[STREAM_WIFI], defaults.wifi),
        mobile = choice(stored[STREAM_MOBILE], defaults.mobile),
        startAfter = choice(stored[START_AFTER], defaults.startAfter),
        format = stored[STREAM_FORMAT]?.let(DownloadFormat::named),
    )
}

// Writes a stream size, and with someone's first smaller one the format in
// use then, so it stays what they were shown as they chose it.
internal fun MutablePreferences.putStreamSize(key: Preferences.Key<String>, quality: StreamQuality) {
    if (this[STREAM_FORMAT] == null) {
        val before = streamPrefsOf(this)
        if (quality.kbps != null && before.wifi.kbps == null && before.mobile.kbps == null) this[STREAM_FORMAT] = before.sentAs.name
    }
    this[key] = quality.name
}

// The Between songs keys as stored, each null when it is not.
internal fun storedBetweenSongs(stored: Preferences): StoredBetweenSongs {
    val byName = stored.asMap().mapKeys { it.key.name }
    return StoredBetweenSongs.read(byName::get)
}

// Writes the choice with the mirrors older apps read, and Match tempo when
// the write turns it on.
private fun MutablePreferences.putBetweenSongs(write: BetweenSongsWrite) {
    this[BETWEEN_SONGS] = write.choice.stored
    this[CROSSFADE] = write.crossfade
    this[SMART_TRANSITIONS] = write.smartTransitions
    write.matchTempo?.let { this[MATCH_TEMPO] = it }
}

// What restoring these settings does to the Between songs keys: a stored
// choice is written again with its mirrors, and without one the device is
// untouched again.
private fun restoredOf(player: PlayerPrefs): RestoredBetweenSongs = restoredBetweenSongs(
    BETWEEN_SONGS_SETTINGS_VERSION,
    StoredBetweenSongs(betweenSongs = player.betweenSongs.stored.takeIf { player.betweenSongsStored }),
)

// At the first read of the player's settings, a device that chose before
// the Between songs choice existed (a crossfade setting of its own) stores
// the choice its settings come to, once, so its backups carry it. An
// untouched device, and one whose choice is stored, are left as they are.
internal object BetweenSongsFirstRead : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        firstReadBetweenSongsWrite(storedBetweenSongs(currentData)) != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val write = firstReadBetweenSongsWrite(storedBetweenSongs(currentData)) ?: return currentData
        return currentData.toMutablePreferences().apply { putBetweenSongs(write) }.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal object RadioDiscoveryReconcile : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        needsDiscoveryReconcile(currentData[RADIO_DISCOVERY_PERCENT], currentData[RADIO_DISCOVERY])

    override suspend fun migrate(currentData: Preferences): Preferences {
        val rawPct = currentData[RADIO_DISCOVERY_PERCENT]
        val rawLegacy = currentData[RADIO_DISCOVERY]
        if (!needsDiscoveryReconcile(rawPct, rawLegacy)) return currentData
        val resolved = resolveRadioDiscoveryPercent(rawPct, rawLegacy)
        return currentData.toMutablePreferences().apply {
            this[RADIO_DISCOVERY_PERCENT] = resolved
            this[RADIO_DISCOVERY] = legacyRadioDiscoveryMirror(resolved).name
        }.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal object ResumeWindowReconcile : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        needsResumeWindowReconcile(currentData[RESUME_WINDOW], currentData[RESUME_ALWAYS])

    override suspend fun migrate(currentData: Preferences): Preferences {
        val rawWindow = currentData[RESUME_WINDOW]
        val rawLegacy = currentData[RESUME_ALWAYS]
        if (!needsResumeWindowReconcile(rawWindow, rawLegacy)) return currentData
        val resolved = resolveResumeWindow(rawWindow, rawLegacy)
        return currentData.toMutablePreferences().apply {
            this[RESUME_WINDOW] = resolved.name
            this[RESUME_ALWAYS] = resolved == ResumeWindow.Always
        }.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

@Singleton
class PlayerSettings internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.playerPrefs)

    val prefs: Flow<PlayerPrefs> = store.data.map { stored ->
        val defaults = PlayerPrefs()
        val between = readBetweenSongs(storedBetweenSongs(stored))
        val resolvedResumeWindow = resolveResumeWindow(stored[RESUME_WINDOW], stored[RESUME_ALWAYS])
        PlayerPrefs(
            liveBackground = stored[LIVE_BACKGROUND] ?: defaults.liveBackground,
            background = BackgroundPrefs(
                mode = choice(stored[BACKGROUND_MODE], defaults.background.mode),
                brightnessCap = stored[BACKGROUND_BRIGHTNESS_CAP] ?: defaults.background.brightnessCap,
                saturation = stored[BACKGROUND_SATURATION] ?: defaults.background.saturation,
                contrast = stored[BACKGROUND_CONTRAST] ?: defaults.background.contrast,
                useBpm = stored[BACKGROUND_USE_BPM] ?: defaults.background.useBpm,
                fps = stored[BACKGROUND_FPS] ?: defaults.background.fps,
                speed = stored[BACKGROUND_SPEED] ?: defaults.background.speed,
            ).sane(),
            betweenSongs = between.choice,
            betweenSongsStored = between.stored,
            crossfadeSeconds = (stored[CROSSFADE_SECONDS] ?: defaults.crossfadeSeconds).coerceIn(CrossfadeSecondsRange),
            filterSweeps = stored[FILTER_SWEEPS] ?: defaults.filterSweeps,
            matchTempo = between.matchTempo,
            crossfadeCurve = choice(stored[CROSSFADE_CURVE], defaults.crossfadeCurve),
            lyricsOnline = stored[LYRICS_ONLINE] ?: defaults.lyricsOnline,
            speed = snapSpeed(stored[SPEED] ?: defaults.speed),
            keepPitch = stored[KEEP_PITCH] ?: defaults.keepPitch,
            pitchSemitones = (stored[PITCH_SEMITONES] ?: defaults.pitchSemitones)
                .coerceIn(-PITCH_RANGE_SEMITONES, PITCH_RANGE_SEMITONES),
            skipSilence = stored[SKIP_SILENCE] ?: defaults.skipSilence,
            autoplay = stored[AUTOPLAY] ?: defaults.autoplay,
            radioDiscoveryPercent = resolveRadioDiscoveryPercent(stored[RADIO_DISCOVERY_PERCENT], stored[RADIO_DISCOVERY]),
            radioDiscovery = legacyRadioDiscoveryMirror(
                resolveRadioDiscoveryPercent(stored[RADIO_DISCOVERY_PERCENT], stored[RADIO_DISCOVERY]),
            ),
            radioAdventure = choice(stored[RADIO_ADVENTURE], defaults.radioAdventure),
            radioVariety = choice(stored[RADIO_VARIETY], defaults.radioVariety),
            radioFavorites = stored[RADIO_FAVORITES] ?: defaults.radioFavorites,
            resumeWired = stored[RESUME_WIRED] ?: defaults.resumeWired,
            resumeBluetooth = stored[RESUME_BLUETOOTH] ?: defaults.resumeBluetooth,
            resumeAlways = resolvedResumeWindow == ResumeWindow.Always,
            resumeWindow = resolvedResumeWindow,
            ambient = AmbientPrefs(
                strength = choice(stored[AMBIENT_STRENGTH], defaults.ambient.strength),
                home = stored[AMBIENT_HOME] ?: defaults.ambient.home,
                library = stored[AMBIENT_LIBRARY] ?: defaults.ambient.library,
                search = stored[AMBIENT_SEARCH] ?: defaults.ambient.search,
                settings = stored[AMBIENT_SETTINGS] ?: defaults.ambient.settings,
                bar = stored[AMBIENT_BAR] ?: defaults.ambient.bar,
                pageArtwork = stored[AMBIENT_PAGE_ARTWORK] ?: defaults.ambient.pageArtwork,
            ),
            reduceMotion = stored[REDUCE_MOTION] ?: defaults.reduceMotion,
            castRenderers = stored[CAST_RENDERERS] ?: defaults.castRenderers,
            castKeepPlaying = stored[CAST_KEEP_PLAYING] ?: defaults.castKeepPlaying,
            libraryOnlyChoice = stored[LIBRARY_ONLY] ?: defaults.libraryOnlyChoice,
            swipeAction = choice(stored[SWIPE_ACTION], defaults.swipeAction),
            accent = choice(stored[ACCENT], defaults.accent),
            glassTint = stored[GLASS_TINT] ?: defaults.glassTint,
            animatedArt = animatedArtOf(stored),
        )
    }

    val streamPrefs: Flow<StreamPrefs> = store.data.map(::streamPrefsOf)

    suspend fun setLiveBackground(on: Boolean) {
        store.edit { it[LIVE_BACKGROUND] = on }
    }

    // The player's background settings, all at once.
    suspend fun setBackground(prefs: BackgroundPrefs) {
        store.edit { it.putBackground(prefs.sane()) }
    }

    // Every change to a Between songs setting comes here. While the choice
    // is not stored, the same edit first stores what the device shows (the
    // choice, Match tempo, the mirrors), so the change keeps the rest as
    // it was; then the change itself.
    suspend fun editBetweenSongs(change: BetweenSongsChange) {
        store.edit { prefs ->
            val choice = (change as? BetweenSongsChange.Choose)?.choice
            betweenSongsEdit(storedBetweenSongs(prefs), choice).forEach { prefs.putBetweenSongs(it) }
            when (change) {
                is BetweenSongsChange.Choose -> Unit
                is BetweenSongsChange.Length -> prefs[CROSSFADE_SECONDS] = change.seconds.coerceIn(CrossfadeSecondsRange)
                is BetweenSongsChange.Curve -> prefs[CROSSFADE_CURVE] = change.curve.name
                is BetweenSongsChange.FilterSweeps -> prefs[FILTER_SWEEPS] = change.on
                is BetweenSongsChange.MatchTempo -> prefs[MATCH_TEMPO] = change.on
            }
        }
    }

    suspend fun setLyricsOnline(on: Boolean) {
        store.edit { it[LYRICS_ONLINE] = on }
    }

    suspend fun setSpeed(speed: Float) {
        store.edit { it[SPEED] = snapSpeed(speed) }
    }

    suspend fun setKeepPitch(on: Boolean) {
        store.edit { it[KEEP_PITCH] = on }
    }

    suspend fun setPitchSemitones(semitones: Int) {
        store.edit { it[PITCH_SEMITONES] = semitones.coerceIn(-PITCH_RANGE_SEMITONES, PITCH_RANGE_SEMITONES) }
    }

    // Normal speed and pitch again.
    suspend fun resetPace() {
        store.edit {
            it.remove(SPEED)
            it.remove(KEEP_PITCH)
            it.remove(PITCH_SEMITONES)
        }
    }

    suspend fun setSkipSilence(on: Boolean) {
        store.edit { it[SKIP_SILENCE] = on }
    }

    suspend fun setAutoplay(on: Boolean) {
        store.edit { it[AUTOPLAY] = on }
    }

    suspend fun setRadioDiscoveryPercent(percent: Int) {
        val clamped = clampDiscoveryPercent(percent)
        store.edit {
            it[RADIO_DISCOVERY_PERCENT] = clamped
            it[RADIO_DISCOVERY] = legacyRadioDiscoveryMirror(clamped).name
        }
    }

    suspend fun setRadioAdventure(adventure: RadioAdventure) {
        store.edit { it[RADIO_ADVENTURE] = adventure.name }
    }

    suspend fun setRadioVariety(variety: RadioVariety) {
        store.edit { it[RADIO_VARIETY] = variety.name }
    }

    suspend fun setRadioFavorites(on: Boolean) {
        store.edit { it[RADIO_FAVORITES] = on }
    }

    suspend fun setResumeWired(on: Boolean) {
        store.edit { it[RESUME_WIRED] = on }
    }

    suspend fun setResumeBluetooth(on: Boolean) {
        store.edit { it[RESUME_BLUETOOTH] = on }
    }

    suspend fun setResumeAlways(on: Boolean) {
        setResumeWindow(if (on) ResumeWindow.Always else ResumeWindow.Min10)
    }

    suspend fun setResumeWindow(window: ResumeWindow) {
        store.edit {
            it[RESUME_WINDOW] = window.name
            it[RESUME_ALWAYS] = window == ResumeWindow.Always
        }
    }

    suspend fun setAmbientStrength(strength: AmbientStrength) {
        store.edit { it[AMBIENT_STRENGTH] = strength.name }
    }

    suspend fun setAmbientArea(area: AmbientArea, on: Boolean) {
        val key = when (area) {
            AmbientArea.Home -> AMBIENT_HOME
            AmbientArea.Library -> AMBIENT_LIBRARY
            AmbientArea.Search -> AMBIENT_SEARCH
            AmbientArea.Settings -> AMBIENT_SETTINGS
        }
        store.edit { it[key] = on }
    }

    suspend fun setAmbientBar(on: Boolean) {
        store.edit { it[AMBIENT_BAR] = on }
    }

    suspend fun setAmbientPageArtwork(on: Boolean) {
        store.edit { it[AMBIENT_PAGE_ARTWORK] = on }
    }

    suspend fun setReduceMotion(on: Boolean) {
        store.edit { it[REDUCE_MOTION] = on }
    }

    suspend fun setCastRenderers(on: Boolean) {
        store.edit { it[CAST_RENDERERS] = on }
    }

    suspend fun setCastKeepPlaying(on: Boolean) {
        store.edit { it[CAST_KEEP_PLAYING] = on }
    }

    suspend fun setLibraryOnly(on: Boolean) {
        store.edit { it[LIBRARY_ONLY] = on }
    }

    suspend fun setSwipeAction(action: SwipeAction) {
        store.edit { it[SWIPE_ACTION] = action.name }
    }

    suspend fun setAccent(accent: AccentChoice) {
        store.edit { it[ACCENT] = accent.name }
    }

    suspend fun setGlassTint(on: Boolean) {
        store.edit { it[GLASS_TINT] = on }
    }

    suspend fun setAnimatedArt(setting: AnimatedArtSetting) {
        store.edit { it[ANIMATED_ART] = setting.key }
    }

    // Everything at once, for a backup.
    suspend fun snapshot(): Pair<PlayerPrefs, StreamPrefs> = prefs.first() to streamPrefs.first()

    // Puts back every setting from a backup in one go. The Between songs
    // choice comes last, in the same edit, so nothing is read in between.
    suspend fun restore(player: PlayerPrefs, stream: StreamPrefs) {
        store.edit {
            it[LIVE_BACKGROUND] = player.liveBackground
            it.putBackground(player.background.sane())
            it[CROSSFADE_SECONDS] = player.crossfadeSeconds.coerceIn(CrossfadeSecondsRange)
            it[FILTER_SWEEPS] = player.filterSweeps
            it[MATCH_TEMPO] = player.matchTempo
            it[CROSSFADE_CURVE] = player.crossfadeCurve.name
            it[LYRICS_ONLINE] = player.lyricsOnline
            it[SPEED] = snapSpeed(player.speed)
            it[KEEP_PITCH] = player.keepPitch
            it[PITCH_SEMITONES] = player.pitchSemitones.coerceIn(-PITCH_RANGE_SEMITONES, PITCH_RANGE_SEMITONES)
            it[SKIP_SILENCE] = player.skipSilence
            it[AUTOPLAY] = player.autoplay
            val discoveryPct = clampDiscoveryPercent(player.radioDiscoveryPercent)
            it[RADIO_DISCOVERY_PERCENT] = discoveryPct
            it[RADIO_DISCOVERY] = legacyRadioDiscoveryMirror(discoveryPct).name
            it[RADIO_ADVENTURE] = player.radioAdventure.name
            it[RADIO_VARIETY] = player.radioVariety.name
            it[RADIO_FAVORITES] = player.radioFavorites
            val resolvedResumeWindow = effectiveResumeWindow(player)
            it[RESUME_WIRED] = player.resumeWired
            it[RESUME_BLUETOOTH] = player.resumeBluetooth
            it[RESUME_ALWAYS] = resolvedResumeWindow == ResumeWindow.Always
            it[RESUME_WINDOW] = resolvedResumeWindow.name
            it[AMBIENT_STRENGTH] = player.ambient.strength.name
            it[AMBIENT_HOME] = player.ambient.home
            it[AMBIENT_LIBRARY] = player.ambient.library
            it[AMBIENT_SEARCH] = player.ambient.search
            it[AMBIENT_SETTINGS] = player.ambient.settings
            it[AMBIENT_BAR] = player.ambient.bar
            it[AMBIENT_PAGE_ARTWORK] = player.ambient.pageArtwork
            it[REDUCE_MOTION] = player.reduceMotion
            it[CAST_RENDERERS] = player.castRenderers
            it[CAST_KEEP_PLAYING] = player.castKeepPlaying
            it[LIBRARY_ONLY] = player.libraryOnlyChoice
            it[SWIPE_ACTION] = player.swipeAction.name
            it[ACCENT] = player.accent.name
            it[GLASS_TINT] = player.glassTint
            it[ANIMATED_ART] = player.animatedArt.key
            it[COPIES] = stream.copies.name
            it[STREAM_WIFI] = stream.wifi.name
            it[STREAM_MOBILE] = stream.mobile.name
            it[STREAM_FORMAT] = stream.sentAs.name
            it[START_AFTER] = stream.startAfter.name
            when (val between = restoredOf(player)) {
                RestoredBetweenSongs.Untouched -> BetweenSongsKeys.UNTOUCHED_RESTORE_REMOVES.forEach { name -> it -= betweenSongsKeyNamed.getValue(name) }
                is RestoredBetweenSongs.Chosen -> it.putBetweenSongs(between.write)
            }
        }
    }

    suspend fun setCopies(preference: CopyPreference) {
        store.edit { it[COPIES] = preference.name }
    }

    suspend fun setStreamWifi(quality: StreamQuality) {
        store.edit { it.putStreamSize(STREAM_WIFI, quality) }
    }

    suspend fun setStreamMobile(quality: StreamQuality) {
        store.edit { it.putStreamSize(STREAM_MOBILE, quality) }
    }

    suspend fun setStreamFormat(format: DownloadFormat) {
        store.edit { it[STREAM_FORMAT] = format.name }
    }

    suspend fun setStartAfter(startAfter: StartAfter) {
        store.edit { it[START_AFTER] = startAfter.name }
    }
}

private fun MutablePreferences.putBackground(prefs: BackgroundPrefs) {
    this[BACKGROUND_MODE] = prefs.mode.name
    this[BACKGROUND_BRIGHTNESS_CAP] = prefs.brightnessCap
    this[BACKGROUND_SATURATION] = prefs.saturation
    this[BACKGROUND_CONTRAST] = prefs.contrast
    this[BACKGROUND_USE_BPM] = prefs.useBpm
    this[BACKGROUND_FPS] = prefs.fps
    this[BACKGROUND_SPEED] = prefs.speed
}

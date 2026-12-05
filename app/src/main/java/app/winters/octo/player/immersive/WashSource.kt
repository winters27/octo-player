package app.winters.octo.player.immersive

import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.animated.AnimatedArts
import app.winters.octo.animated.PlayerLoop
import app.winters.octo.animated.playerLoop
import app.winters.octo.playback.PlaybackConnection
import app.winters.octo.player.PlayerSettings
import app.winters.octo.subsonic.AnimatedArt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

// What the player's wash, its base and mesh colors, and the words' color
// read from it, are made from: the tall loop's first frame while it plays
// full screen, else the song's cover. A poster keeps the cover to fall back
// on when it cannot be had.
sealed interface WashSource {
    data class Cover(val ref: String?) : WashSource
    data class Poster(val address: String, val cover: String?) : WashSource
}

fun washSource(artwork: String?, loopPoster: String?): WashSource =
    loopPoster?.takeIf(String::isNotBlank)?.let { WashSource.Poster(it, artwork) } ?: WashSource.Cover(artwork)

// The poster of the tall loop the full player shows for these settings
// (playerLoop), or null when it shows none or the loop has no poster.
fun tallPoster(setting: AnimatedArtSetting, art: AnimatedArt?, upright: Boolean, live: Boolean): String? =
    (playerLoop(setting, art, upright, live) as? PlayerLoop.Backdrop)?.clip?.poster?.takeIf(String::isNotBlank)

// The song's animated art and the poster of the tall loop the full player
// shows, worked out from the song, the setting and which way the screen
// stands, for the player, its background, their colors and the words to
// follow. One for the app, shared by every collector, and worked out only
// while one collects.
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class LoopPosters @Inject constructor(
    playback: PlaybackConnection,
    settings: PlayerSettings,
    animatedArts: AnimatedArts,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val upright = MutableStateFlow(true)

    // Whether the screen stands upright, as the full player last said;
    // sideways, Full screen plays the square loop instead.
    fun setUpright(value: Boolean) {
        upright.value = value
    }

    // The animated art of the song's album, from its server, while the
    // setting has it on; none for a live station.
    val art: StateFlow<AnimatedArt?> = settings.prefs
        .map { it.animatedArt != AnimatedArtSetting.Off }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on) {
                flowOf(null)
            } else {
                playback.now
                    .map { now -> now.trackId.takeIf { now.live == null } }
                    .distinctUntilChanged()
                    // The song's album, or null with no song on.
                    .mapLatest { id -> id?.let { AlbumOnServer(animatedArts.serverAlbumOf(it)) } }
                    .distinctUntilChanged()
                    .flatMapLatest { album -> if (album == null) flowOf(null) else animatedArts.artOf(album.id) }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    // The poster of the tall loop the full player shows, if any.
    val shown: StateFlow<String?> = combine(
        settings.prefs.map { it.animatedArt }.distinctUntilChanged(),
        art,
        upright,
        playback.now.map { it.live != null }.distinctUntilChanged(),
    ) { setting, art, standing, live -> tallPoster(setting, art, standing, live) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)
}

// A song's album by its id on the server; null when the server has none.
private data class AlbumOnServer(val id: String?)

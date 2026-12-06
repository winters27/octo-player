package app.winters.octo.desktop

import app.winters.octo.animated.LoopShelf
import app.winters.octo.desktop.animated.LOOP_SHELF_BYTES
import app.winters.octo.desktop.audio.openPlayer
import app.winters.octo.desktop.settings.AppPlaces
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.system.PortalWatcher
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.OCTO_TRANSITIONS
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

// Makes the app from what Startup got ready, on the window's thread, the
// same way for every window host. Server songs are signed with whoever is
// signed in when they queue, and name this computer to the server; a find
// fetched into the library plays from its file.
fun makeApp(
    settings: SettingsStore,
    places: AppPlaces,
    os: DesktopOs,
    parts: StartupParts,
    scope: CoroutineScope,
    deviceDark: MutableStateFlow<Boolean>,
    portal: PortalWatcher?,
): AppState {
    var made: AppState? = null
    val player = openPlayer(
        settings,
        scope,
        { made?.connection?.client },
        { made?.connection?.headers.orEmpty() + parts.accounts.security.deviceHeaders() },
        { id -> made?.fetches?.landedId(id) },
        transitions = { made?.connection?.supports(OCTO_TRANSITIONS) == true },
        params = { made?.streamParams() ?: mapOf("format" to "raw") },
        kept = { id -> made?.offline?.localFile(id) },
        gatewayOrigins = { made?.connection?.gatewayOrigins.orEmpty() },
        identity = parts.accounts.engineIdentity,
        opened = parts.engine,
        beforeProfile = { song -> made?.versions?.beforeOpening(song) },
        reportsPlayback = { settings.current.listening.reportPlays && made?.connection?.supports(OCTO_PLAYBACK_REPORT, 1) == true },
    )
    val app = AppState(settings, parts.accounts, parts.http, scope, os, player.player, restored = parts.restored, listeningRoot = places.config, updates = parts.updates, homeShelves = File(places.cache, "home"), deviceDark = deviceDark, portal = portal).also {
        made = it
        player.problem?.let { problem -> it.notice = problem }
    }
    app.playlistArt.folder = File(places.cache, "playlist-art")
    app.animated.shelf = LoopShelf(File(places.cache, "loops"), LOOP_SHELF_BYTES)
    app.coverImages = { SingletonImageLoader.get(PlatformContext.INSTANCE) }
    // Kept songs carry on fetching, and play from this computer.
    app.offline.start()
    return app
}

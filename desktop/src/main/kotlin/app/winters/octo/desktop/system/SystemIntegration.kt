package app.winters.octo.desktop.system

import app.winters.octo.desktop.library.LibraryState
import app.winters.octo.desktop.pages.openFamilyLink
import app.winters.octo.server.READ_FAILED_TITLE
import app.winters.octo.subsonic.parseFamilyLink
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.TrayState
import androidx.compose.ui.window.isTraySupported
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.drawnStationPicture
import app.winters.octo.desktop.liveSongCover
import androidx.compose.runtime.snapshotFlow
import app.winters.octo.desktop.audio.CHECK_PLAY
import app.winters.octo.desktop.settings.AppPlaces
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.systemReducesMotion
import app.winters.octo.desktop.window.screenAreas
import app.winters.octo.desktop.discord.DiscordArt
import app.winters.octo.desktop.discord.DiscordArtwork
import app.winters.octo.desktop.discord.artQueryOf
import app.winters.octo.desktop.discord.DiscordPresence
import app.winters.octo.desktop.discord.DiscordSync
import app.winters.octo.desktop.discord.discordActivityFor
import app.winters.octo.desktop.discord.discordAppId
import app.winters.octo.desktop.discord.discordPipes
import app.winters.octo.desktop.hotkeys.GlobalShortcuts
import app.winters.octo.desktop.hotkeys.HotkeyAction
import app.winters.octo.desktop.hotkeys.HotkeyBackend
import app.winters.octo.desktop.nav.SettingsKey
import app.winters.octo.desktop.nav.VOLUME_STEP
import app.winters.octo.desktop.ui.GpuCacheTrim
import app.winters.octo.desktop.ui.SETTINGS_NOT_SAVED
import app.winters.octo.desktop.ui.anyOutside
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.desktop.AppReopenedListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import app.winters.octo.desktop.family.FamilyWatch
import app.winters.octo.desktop.family.NoticeFile
import java.io.File

// The system integration, for the settings page and the now-playing bar.
val LocalSystem = staticCompositionLocalOf<SystemIntegration?> { null }

// Everything that ties Octo into the operating system: the media controls
// and media keys, the tray icon and its menu, notifications, the mini
// player, files and links handed over by later launches or dropped on the
// window, and pausing when the machine goes to sleep.
@Stable
class SystemIntegration(
    private val app: AppState,
    places: AppPlaces,
    val os: DesktopOs,
    private val instance: SingleInstance?,
    // Started with --tray (at sign-in, when asked to): the window waits in
    // the tray until opened from there.
    startInTray: Boolean = false,
    // Where global shortcuts are claimed; the system's own unless a test
    // hands in a pretend one.
    hotkeys: HotkeyBackend? = null,
    val nativeHost: Boolean = false,
    // Where notices go; the system's own unless a test hands in a pretend one.
    notifications: Notifier? = null,
) : AutoCloseable {
    val controls: SystemMediaControls = when (os) {
        DesktopOs.Windows -> NativeMediaControls.load("System media controls") ?: NoMediaControls()
        DesktopOs.Mac -> NativeMediaControls.load("Now Playing") ?: NoMediaControls()
        DesktopOs.Linux -> LinuxMediaControls(app.player::positionMs)
    }

    private val serverCovers = ServerCovers(
        app.http,
        { app.connection?.client },
        File(places.cache, "now-playing"),
        images = { app.coverImages?.invoke() },
        drawn = { name, stream -> app.drawnStationPicture(name, stream) },
    )

    private val session = MediaSession(
        player = app.player,
        controls = controls,
        // A station's song on air shows its cover from Octo once found there.
        covers = object : CoverSource by serverCovers {
            override suspend fun live(now: NowPlaying): CoverArt? =
                app.liveSongCover(now.title, now.artist)?.let { serverCovers.load(it) } ?: serverCovers.live(now)
        },
        scope = app.scope,
        others = ::otherEvent,
        elsewhere = ::controlElsewhere,
        remote = { app.connect.remoteNow.value?.takeIf { app.controls.remote } },
        remoteChanges = app.connect.remoteNow,
    )

    // The system's play, pause, skip and seek reach the device being
    // controlled, never this computer's player, while one is.
    private fun controlElsewhere(event: SystemEvent): Boolean {
        val routed = app.controls
        if (!routed.remote) return false
        when (event) {
            SystemEvent.Play -> routed.play()
            SystemEvent.Pause, SystemEvent.Stop -> routed.pause()
            SystemEvent.Toggle -> routed.togglePlay()
            SystemEvent.Next -> routed.next()
            SystemEvent.Previous -> routed.previous()
            is SystemEvent.SeekTo -> routed.seekTo(event.positionMs)
            is SystemEvent.SeekBy -> routed.seekBy(event.offsetMs)
            is SystemEvent.SetShuffle -> routed.setShuffle(event.on)
            is SystemEvent.SetRepeat -> routed.setRepeat(event.mode)
            else -> return false
        }
        return true
    }

    private val sleepWatch = if (os == DesktopOs.Linux) LinuxSleepWatch() else null

    val trayAvailable: Boolean = !nativeHost && runCatching { isTraySupported }.getOrDefault(false)
    val trayState = TrayState()
    // The tray's icon, drawn from the vector at the size the tray asks for.
    val trayIcon: Painter? = OctoIconPainter(FlatShape)

    // On Linux the desktop's tray can go away while Octo runs (GNOME
    // reloading its AppIndicator extension), and Compose's Tray then throws
    // as it leaves, so there the icon is made by hand and put back when lost.
    // Windows puts AWT's tray icons back itself when Explorer restarts and
    // the macOS menu bar stays, so both keep Compose's Tray, which also
    // shows their notices.
    private val keptTray = if (os == DesktopOs.Linux && trayAvailable) AwtTray(::onTray) else null
    private val trayKeeper = keptTray?.let { tray -> TrayKeeper(tray, onGaveUp = ::trayGaveUp).also { keeper -> tray.listen(keeper::hear) } }

    // Whether Octo's icon is in the tray now, to bring a hidden window back from.
    val trayShowing: Boolean get() = trayKeeper?.showing ?: trayAvailable

    private val notifier: Notifier? = notifications ?: when (noticeRoute(os, trayAvailable)) {
        NoticeRoute.Desktop -> LinuxNotifier(null)
        NoticeRoute.Tray -> TrayNotifier(trayState)
        null -> null
    }
    private val notices = NowPlayingNotices()

    val notificationsAvailable: Boolean get() = notifier != null

    // The song in the listener's Discord status, in a build that carries
    // Octo's Discord application; null otherwise.
    val discord: DiscordPresence? = discordAppId()?.let { id -> DiscordPresence(DiscordSync(id, discordPipes(os))) }

    // Whether Discord is open and showing Octo's status, for the settings page.
    var discordConnected by mutableStateOf(false)
        private set

    // Keys that reach Octo from any app (Windows only for now).
    val shortcuts = if (hotkeys != null) GlobalShortcuts(app.settings, app.scope, os, ::onShortcut, hotkeys) else GlobalShortcuts(app.settings, app.scope, os, ::onShortcut)

    // Whether the media keys reach Octo, for the settings page.
    var mediaKeysWork by mutableStateOf(false)
        private set

    // The main window: shown or hidden in the tray, and in front or not.
    var windowVisible by mutableStateOf(!(startInTray && trayAvailable))
        private set
    private var windowInFront = true

    var miniPlayerOpen by mutableStateOf(app.settings.current.system.miniPlayerOpen)
        private set

    // Set by the window: bring it forward, and quit the app.
    var focusWindow: () -> Unit = {}
    var minimizeWindow: () -> Unit = {}
    var quit: () -> Unit = {}

    // Closing the window keeps Octo in the tray, when its icon is there.
    val closesToTray: Boolean get() = closeKeepsInTray(app.settings.current.system.closeToTray, trayShowing)

    // Whether the Mac's Octo menu has a Settings item that Octo answers,
    // which then takes Cmd+comma from the window.
    val macSettingsMenu: Boolean = os == DesktopOs.Mac && runCatching {
        Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_PREFERENCES)
    }.getOrDefault(false)

    // The Windows taskbar button, jump list and starting at sign-in.
    val shell = ShellIntegration(app, os, places.config)

    // Family requests told as notifications, and a family link offered from
    // the clipboard.
    val family = FamilyWatch(app, NoticeFile(File(places.config, "family-notices.json")), show = { notice -> notifier?.show(notice.title, notice.text) })

    fun start(launchArgs: List<String>) {
        session.start { works -> mediaKeysWork = works }
        app.scope.launch { snapshotFlow { app.liveHeart.match }.collect { if (it != null) session.refreshCover() } }
        shell.start()
        family.start()
        startDiscord()
        shortcuts.start()
        // The system bus can be slow to answer, so it is reached off the window's thread.
        sleepWatch?.let { watch -> app.scope.launch(Dispatchers.IO) { watch.start { event -> app.scope.launch { session.handle(event) } } } }
        app.scope.launch {
            app.player.state.collect { state ->
                val notice = notices.noticeFor(nowPlayingOf(state), app.settings.current.system.nowPlayingNotices, windowVisible && windowInFront)
                notice?.let { (title, text) -> notifier?.show(title, text) }
            }
        }
        tellSettingsHolds()
        // A read of the library that fails while the window is in the tray says so.
        app.scope.launch {
            snapshotFlow { app.library }.collectLatest { store ->
                store?.state?.collect { state -> if (state is LibraryState.Failed && !windowVisible) notifier?.show(READ_FAILED_TITLE, state.message) }
            }
        }
        instance?.onLaunch { args -> app.scope.launch { arrived(args) } }
        // octo:// links open the installed app (macOS knows from the app's details).
        if (System.getProperty(CHECK_PLAY) == null) installedProgram()?.let { program ->
            app.scope.launch(Dispatchers.IO) {
                when (os) {
                    DesktopOs.Windows -> registerLinksOnWindows(program)
                    DesktopOs.Linux -> registerWithLinuxDesktop(program, linuxApplicationsFolder())
                    DesktopOs.Mac -> Unit
                }
            }
        }
        listenToMac()
        open(parseLaunchArgs(launchArgs))
    }

    // A settings file another program holds is told once per hold; the
    // banner over the pages says it too, with Try again.
    internal fun tellSettingsHolds() {
        app.scope.launch {
            val holds = SettingsHoldNotices()
            app.settings.hold.collect { hold -> holds.noticeFor(hold)?.let { notifier?.show(SETTINGS_NOT_SAVED, it) } }
        }
    }

    // A later launch handed its command line over. One that only plays
    // from the jump list, or starts in the tray, leaves the window be.
    private fun arrived(args: List<String>) {
        if (launchWantsWindow(args)) raise()
        open(parseLaunchArgs(args))
    }

    // On macOS files and links come as events, not on the command line, and
    // a click on the Dock icon should bring a hidden window back. Quitting
    // from the menu or with Cmd+Q goes through the app's own quit, which
    // saves and lets go of everything, before macOS ends it. Octo > Settings
    // opens and leaves Settings as Cmd+comma does, and Octo > About opens
    // Settings on About, while signed in.
    private fun listenToMac() {
        if (os != DesktopOs.Mac || !Desktop.isDesktopSupported()) return
        val desktop = Desktop.getDesktop()
        if (macSettingsMenu) {
            runCatching {
                desktop.setPreferencesHandler {
                    app.scope.launch {
                        if (app.connection != null) {
                            raise()
                            app.toggleSettings()
                        }
                    }
                }
            }
        }
        if (desktop.isSupported(Desktop.Action.APP_ABOUT)) {
            runCatching {
                desktop.setAboutHandler {
                    app.scope.launch {
                        if (app.connection != null) {
                            raise()
                            app.openSettings(SettingsKey.About)
                        }
                    }
                }
            }
        }
        runCatching { desktop.setOpenFileHandler { event -> app.scope.launch { open(parseLaunchArgs(event.files.map { it.path })) } } }
        runCatching { desktop.setOpenURIHandler { event -> app.scope.launch { raise(); open(parseLaunchArgs(listOf(event.uri.toString()))) } } }
        runCatching { desktop.addAppEventListener(AppReopenedListener { app.scope.launch { raise() } }) }
        runCatching {
            desktop.setQuitHandler { _, response ->
                EventQueue.invokeLater {
                    try {
                        quit()
                    } finally {
                        response.performQuit()
                    }
                }
            }
        }
    }

    // Plays opened files as one-off songs, or follows a link.
    fun open(requests: List<LaunchRequest>) {
        for (request in requests) {
            when (request) {
                is LaunchRequest.OpenFiles -> app.play(request.files.map(::openedFileSong))
                is LaunchRequest.OpenLink -> {
                    // A family link joins this computer to the family.
                    parseFamilyLink(request.link)?.let { link ->
                        app.openFamilyLink(link)
                        continue
                    }
                    val page = pageForLink(request.link)
                    val play = playLinkOf(request.link)
                    when {
                        play != null -> shell.play(play.first, play.second)
                        page == null -> app.notice = "Octo doesn't know that link."
                        app.connection == null -> app.notice = "Sign in to open that link."
                        else -> {
                            app.fullPlayer = false
                            app.navigator.go(page)
                        }
                    }
                }
            }
        }
    }

    fun openFiles(files: List<File>) = open(listOf(LaunchRequest.OpenFiles(files)))

    private fun otherEvent(event: SystemEvent) {
        when (event) {
            SystemEvent.Raise -> raise()
            SystemEvent.Quit -> quit()
            is SystemEvent.SetVolume -> app.setVolume(event.volume)
            is SystemEvent.OpenUri -> open(parseLaunchArgs(listOf(event.uri)))
            SystemEvent.Wake -> app.connect.reconnect()
            else -> {}
        }
    }

    fun raise() {
        windowVisible = true
        app.connect.cameBack()
        focusWindow()
    }

    fun hideWindow() {
        windowVisible = false
        app.connect.wentAway()
        if (!nativeHost) GpuCacheTrim.soon()
    }

    fun toggleMiniPlayer() = setMiniPlayer(!miniPlayerOpen)

    // The mini player stands in for the window: opening it puts the window
    // away, and closing it brings the window back.
    fun setMiniPlayer(open: Boolean) {
        if (open == miniPlayerOpen) return
        miniPlayerOpen = open
        app.settings.update { it.copy(system = it.system.copy(miniPlayerOpen = open)) }
        if (open) hideWindow() else raise()
    }

    // Tells Discord what plays, as it changes and every few seconds (a seek
    // moves the times), while the listener has it on.
    private fun startDiscord() {
        val presence = discord ?: return
        presence.onConnected = { connected -> app.scope.launch { discordConnected = connected } }
        presence.start()
        val art = DiscordArt()
        // The song the status last moved to, and when, so a new song can
        // wait a moment for its pictures.
        var song: Long? = null
        var songSince = 0L
        fun tell() {
            val prefs = app.settings.current.discord
            val state = app.player.state.value
            val now = nowPlayingOf(state)
            val clock = System.currentTimeMillis()
            // A station naming no song has no pictures to look up.
            val query = now?.takeUnless { it.live && !it.liveNamed }?.let { artQueryOf(it) }
            val pictures = query?.let { art.known(it) } ?: DiscordArtwork()
            val shown = discordActivityFor(now, app.player.positionMs(), clock, prefs, pictures)
            if (now?.entryKey != song) {
                song = now?.entryKey
                songSince = clock
                // Told again once the wait is over, found or not.
                if (shown != null) app.scope.launch {
                    delay(PICTURE_HOLD_MS)
                    tell()
                }
            }
            // A new song waits a moment for its pictures, as Cider waits for
            // its artwork, so its status goes out once and whole rather than
            // with Octo's icon first (Discord then takes seconds to change it).
            val holding = shown != null && query != null && clock - songSince < PICTURE_HOLD_MS && art.pending(query, prefs)
            if (!holding) presence.want(prefs.on, shown)
            // A picture not looked for yet is fetched once, then the status is told again.
            // Only for a song that shows: a file kept private never has its names sent anywhere.
            if (shown != null && query != null && art.wants(query, prefs)) {
                app.scope.launch {
                    art.look(query, prefs)
                    tell()
                }
            }
            // The next song's pictures, ahead of time, so they are there when it starts.
            val next = state.upcoming.firstOrNull()?.song
            if (shown != null && next != null && (!isOpenedFile(next.id) || prefs.openedFiles)) {
                val ahead = artQueryOf(next)
                if (art.wants(ahead, prefs)) app.scope.launch { art.look(ahead, prefs) }
            }
        }
        app.scope.launch { app.player.state.collect { tell() } }
        app.scope.launch { app.settings.state.map { it.discord }.distinctUntilChanged().collect { tell() } }
        // Kept in step while a song plays and the status is on; otherwise
        // nothing moves, so nothing is looked at.
        app.scope.launch {
            combine(app.player.state.map { it.playing }, app.settings.state.map { it.discord.on }) { playing, on -> playing && on }
                .distinctUntilChanged()
                .collectLatest { moving ->
                    while (moving) {
                        delay(DISCORD_CHECK_MS)
                        tell()
                    }
                }
        }
    }

    // A global shortcut was pressed.
    private fun onShortcut(action: HotkeyAction) {
        val player = app.player
        val routed = app.controls
        when (action) {
            HotkeyAction.PlayPause -> routed.togglePlay()
            HotkeyAction.Next -> routed.next()
            HotkeyAction.Previous -> routed.previous()
            HotkeyAction.VolumeUp -> app.stepVolume(VOLUME_STEP)
            HotkeyAction.VolumeDown -> app.stepVolume(-VOLUME_STEP)
            HotkeyAction.ShowHide -> if (windowVisible && windowInFront) putWindowAway() else raise()
            HotkeyAction.MiniPlayer -> toggleMiniPlayer()
            HotkeyAction.Like -> player.state.value.current?.song?.let { song ->
                if (!isOpenedFile(song.id) && !app.anyOutside(listOf(song))) app.setStarred(listOf(song), !app.isStarred(song))
            }
        }
    }

    // Hides the window in the tray where there is one, and to the taskbar
    // where there is not, so it can always be found again.
    internal fun putWindowAway() {
        if (trayShowing) {
            hideWindow()
        } else {
            if (nativeHost) return minimizeWindow()
            (mainWindow as? java.awt.Frame)?.let { it.extendedState = it.extendedState or java.awt.Frame.ICONIFIED }
        }
    }

    // No tray icon could be kept, so a window hidden in the tray comes back.
    private fun trayGaveUp() {
        if (!windowVisible && !miniPlayerOpen) raise()
    }

    fun onTray(action: TrayAction) {
        when (action) {
            TrayAction.PlayPause -> app.controls.togglePlay()
            TrayAction.Next -> app.controls.next()
            TrayAction.Previous -> app.controls.previous()
            TrayAction.ShowWindow -> raise()
            TrayAction.MiniPlayer -> toggleMiniPlayer()
            TrayAction.Quit -> quit()
        }
    }

    private var mainWindow: java.awt.Window? = null

    // Whether the system asks for less motion, read once, for the mini player.
    private val systemCalm by lazy { systemReducesMotion(os) }

    fun focusChanged(focused: Boolean) {
        windowInFront = focused
        if (focused) {
            app.windowCameBack()
            family.offerClipboard()
        }
    }

    // Follows the window's focus, for the notices, and takes on its
    // taskbar button.
    fun watch(window: java.awt.Window) {
        mainWindow = window
        shell.attach(window)
        window.addWindowFocusListener(object : WindowAdapter() {
            override fun windowGainedFocus(e: WindowEvent?) {
                focusChanged(true)
            }

            override fun windowLostFocus(e: WindowEvent?) {
                focusChanged(false)
            }
        })
    }

    // The tray icon and the mini player, which live beside the main window.
    @Composable
    fun ApplicationScope.Surfaces(windowIcon: Painter?) {
        val state by app.player.state.collectAsState()
        val now = nowPlayingOf(state)
        val icon = trayIcon ?: windowIcon
        if (trayAvailable && icon != null) {
            val read by remember(app.library) { app.library?.progress ?: MutableStateFlow(null) }.collectAsState()
            val kept = keptTray
            val keeper = trayKeeper
            if (kept != null && keeper != null) {
                KeptTray(kept, keeper, icon, now, miniPlayerOpen, read.takeIf { !windowVisible })
            } else {
                OctoTray(icon, trayState, now, miniPlayerOpen, ::onTray, read.takeIf { !windowVisible })
            }
        }
        if (miniPlayerOpen) {
            val spot = placeMiniPlayer(app.settings.current.system.miniPlayer, screenAreas())
            val settings by app.settings.state.collectAsState()
            MiniPlayerWindow(
                app = app,
                spot = spot,
                os = os,
                icon = windowIcon,
                onMoved = { moved -> app.settings.update { it.copy(system = it.system.copy(miniPlayer = moved)) } },
                onClose = { setMiniPlayer(false) },
                reduceMotion = settings.appearance.calmMotion || systemCalm,
            )
        }
    }

    // The listener for later launches goes first, so a launch made while
    // quitting starts its own Octo instead of being taken and lost.
    override fun close() {
        runCatching { instance?.close() }
        runCatching { shell.close() }
        runCatching { session.close() }
        runCatching { sleepWatch?.close() }
        runCatching { notifier?.close() }
        runCatching { discord?.close() }
        runCatching { shortcuts.close() }
    }
}

// How often the Discord status is checked against the player (for seeks).
private const val DISCORD_CHECK_MS = 3_000L

// How long a new song's Discord status waits for its pictures at most.
private const val PICTURE_HOLD_MS = 1_500L

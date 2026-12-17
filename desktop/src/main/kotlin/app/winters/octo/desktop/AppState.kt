package app.winters.octo.desktop

import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.desktop.animated.AnimatedArtModel
import app.winters.octo.desktop.animated.KeptLoops
import app.winters.octo.desktop.animated.PowerSaving
import app.winters.octo.desktop.settings.animatedArtSetting
import app.winters.octo.subsonic.AnimatedArtAnswer
import app.winters.octo.subsonic.OCTO_ANIMATED_ART
import app.winters.octo.serverupdate.LaterStore
import app.winters.octo.serverupdate.ServerUpdateHttp
import app.winters.octo.serverupdate.ServerUpdateWatcher
import app.winters.octo.serverupdate.ownAddresses
import app.winters.octo.ui.family.streamParams as streamParamsFor
import app.winters.octo.ui.family.appPicksQuality
import app.winters.octo.subsonic.StreamQuality
import app.winters.octo.desktop.offline.DesktopOffline
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotApplyResult
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.IntRect
import app.winters.octo.design.PopupHost
import app.winters.octo.desktop.audio.SoundTarget
import app.winters.octo.desktop.health.HealthModel
import app.winters.octo.desktop.home.HomeStore
import app.winters.octo.desktop.home.KeptShelves
import app.winters.octo.desktop.library.LibraryIndex
import app.winters.octo.desktop.library.LibraryState
import app.winters.octo.home.HomeShelfStore
import app.winters.octo.home.homeSectionOrder
import app.winters.octo.desktop.library.LibraryStore
import app.winters.octo.desktop.listening.PlayReporter
import app.winters.octo.desktop.livelists.LiveListStore
import app.winters.octo.desktop.listening.listeningFolder
import app.winters.octo.desktop.lyrics.LyricsModel
import app.winters.octo.desktop.lyrics.LyricsSources
import app.winters.octo.desktop.nav.Navigator
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.SEEK_STEP_MS
import app.winters.octo.desktop.nav.SettingsUi
import app.winters.octo.desktop.nav.Shortcut
import app.winters.octo.desktop.nav.VOLUME_STEP
import app.winters.octo.desktop.pages.SignInForm
import app.winters.octo.desktop.pages.askAboutChangedCertificate
import app.winters.octo.desktop.player.DEFAULT_OUTPUT
import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.player.SleepTimer
import app.winters.octo.desktop.player.wash.WashCovers
import app.winters.octo.desktop.queue.Autoplay
import app.winters.octo.desktop.queue.QueueKeeper
import app.winters.octo.desktop.queue.ServerQueueSync
import app.winters.octo.desktop.queue.autoplaySongs
import app.winters.octo.desktop.queue.queueNameFor
import app.winters.octo.desktop.search.COMMAND_MARK
import app.winters.octo.playback.DownloadFormat
import app.winters.octo.playback.QueueSource
import app.winters.octo.playback.queueAddWords
import app.winters.octo.desktop.system.PortalWatcher
import app.winters.octo.desktop.system.DesktopCrashRuntime
import app.winters.octo.desktop.system.CrashNeedles
import app.winters.octo.desktop.system.logFolder
import app.winters.octo.desktop.ui.ThemeState
import app.winters.octo.desktop.ui.coverSeed
import app.winters.octo.theme.ResolvedPalette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import app.winters.octo.desktop.search.Fetches
import app.winters.octo.desktop.upgrade.UpgradeModel
import app.winters.octo.desktop.versions.StreamVersionFeed
import app.winters.octo.desktop.versions.streamVersionTakenForSong
import app.winters.octo.desktop.versions.streamVersionsDropped
import app.winters.octo.desktop.songfix.OCTO_MANAGE_EXTENSION
import app.winters.octo.desktop.songfix.SongFixWatcher
import app.winters.octo.desktop.songfix.handleSongFixDone
import app.winters.octo.desktop.downloads.DownloadsModel
import kotlinx.coroutines.delay
import app.winters.octo.desktop.search.OmniboxState
import app.winters.octo.desktop.search.SearchModel
import app.winters.octo.desktop.search.SearchFilter
import app.winters.octo.desktop.liveradio.FoundSong
import app.winters.octo.desktop.liveradio.LiveHeart
import app.winters.octo.desktop.search.FetchPhase
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.ReturnReads
import app.winters.octo.server.refusalNote
import app.winters.octo.ui.family.OutsideActions
import app.winters.octo.ui.family.outsideActions
import app.winters.octo.ui.family.upgradeAllowed
import app.winters.octo.playback.stoppedLine
import app.winters.octo.playback.PlayFailure
import app.winters.octo.playback.isRadio
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.Connection
import app.winters.octo.desktop.server.PasswordOutcome
import app.winters.octo.desktop.server.ServerFactsModel
import app.winters.octo.desktop.server.SwitchOutcome
import app.winters.octo.desktop.settings.SavedServer
import app.winters.octo.desktop.settings.key
import app.winters.octo.desktop.settings.name
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.winters.octo.desktop.server.userMessage
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.FramePrefs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.settings.TablePrefs
import app.winters.octo.desktop.sound.SoundController
import app.winters.octo.desktop.system.JumpListHooks
import app.winters.octo.desktop.system.jumpTargetFor
import app.winters.octo.desktop.system.openInBrowser
import app.winters.octo.desktop.update.DesktopUpdates
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.playback.skippedLine
import app.winters.octo.server.PasswordChange
import app.winters.octo.server.switchNotice
import app.winters.octo.sort.SortList
import app.winters.octo.sort.SortOrder
import app.winters.octo.subsonic.FAMILY_PLAYLISTS_EXTENSION
import app.winters.octo.playlists.PlaylistFolderTree
import app.winters.octo.subsonic.PLAYLIST_FOLDERS_EXTENSION
import app.winters.octo.subsonic.PLAYLIST_SONGS_EXTENSION
import app.winters.octo.subsonic.PlaylistFolders
import app.winters.octo.subsonic.playlistFolders
import app.winters.octo.subsonic.FORM_POST_EXTENSION
import app.winters.octo.subsonic.Playlist
import app.winters.octo.subsonic.PlaylistAccess
import app.winters.octo.subsonic.access
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.ui.family.FamilyModel
import app.winters.octo.ui.family.Left
import app.winters.octo.desktop.player.PlayProblem
import app.winters.octo.desktop.player.PlayProblemKind
import app.winters.octo.desktop.player.WebWaits
import app.winters.octo.ui.imports.webRateLimitWords
import app.winters.octo.ui.imports.webSkipWords
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filterNotNull
import app.winters.octo.ui.imports.ImportModel
import app.winters.octo.ui.search.withRecent
import app.winters.octo.desktop.library.PlaylistArtStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import coil3.ImageLoader
import okhttp3.OkHttpClient
import app.winters.octo.desktop.queue.StationRefill
import app.winters.octo.playback.STATION_BATCH
import app.winters.octo.playback.isStationId
import app.winters.octo.radio.ALL_NEW_EMPTY_NOTICE
import app.winters.octo.radio.ActiveRadioSession
import app.winters.octo.radio.effectiveDiscoveryPercent
import app.winters.octo.subsonic.OCTO_STATIONS
import app.winters.octo.desktop.liveradio.LiveRadioModel
import app.winters.octo.liveradio.RadioBrowser
import app.winters.octo.desktop.connect.DesktopConnect
import app.winters.octo.desktop.connect.PlayerControls
import app.winters.octo.desktop.liveradio.liveSong
import app.winters.octo.liveradio.radioId
import app.winters.octo.subsonic.ConnectApi
import app.winters.octo.subsonic.ConnectTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

// How long quitting waits for Octo Connect to sign this computer off.
const val CONNECT_LEAVE_MS = 1_500L

// How long a notice said in passing stays up.
const val PASSING_NOTICE_MS = 6_000L

// How many songs that could not play keep their mark in their rows.
const val FAILED_SONGS_KEPT = 500

// How many open playlist views are kept in memory at once.
internal const val MAX_PLAYLIST_VIEWS = 24

internal const val MAX_OVERRIDES = 2_048

// The panel that can open on the right of the main area.
enum class SidePanel(val key: String) {
    Queue("queue"),
    Lyrics("lyrics"),
    Info("info"),

    // The downloads drawer, on a server that keeps a log of its downloads.
    Downloads("downloads"),
    ;

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}

// Everything the window shares: the settings, the server, the player,
// where the listener is, and the actions every page offers on songs.
@Stable
class AppState(
    val settings: SettingsStore,
    val accounts: Accounts,
    val http: OkHttpClient,
    val scope: CoroutineScope,
    val os: DesktopOs,
    val player: DesktopPlayer = SilentPlayer(scope = scope, volume = settings.current.playback.volume),
    // The online lyrics library; tests give one at a pretend address.
    lyricsLibrary: OnlineLyrics = OnlineLyrics(http),
    // The saved server, read from the password store before the window
    // opens, since the store can keep the caller waiting.
    restored: Connection? = accounts.restore(),
    // Where each account's plays and queue are kept, or null to keep none
    // (the screenshot tests).
    private val listeningRoot: File? = null,
    // Looking for new versions of Octo; none in the tests and screenshots.
    val updates: DesktopUpdates? = null,
    // Where Home's server shelves are kept for each account, or null to
    // keep none (the tests and screenshots).
    homeShelves: File? = null,
    // Opens a web page for the Import page; the screenshots open none.
    browse: (String) -> Unit = { openInBrowser(it) },
    // The live radio catalog; tests give one at a pretend address.
    radioCatalog: RadioBrowser = RadioBrowser(catalogHttp(http), liveRadioAgent()),
    // Whether the computer is in dark mode, as read before the window
    // opened, and the desktop portal's watcher on Linux.
    deviceDark: MutableStateFlow<Boolean> = MutableStateFlow(true),
    val portal: PortalWatcher? = null,
    // How Octo Connect reaches the server; tests give a pretend one.
    connectTransport: (Connection) -> ConnectTransport = { ConnectApi(it.client) },
) {
    // Opens a web page in the listener's browser.
    val openUrl: (String) -> Unit = browse

    // Crash reports: made once the app is, null in the tests and screenshots.
    var crash: DesktopCrashRuntime? = null

    // The Sound page's settings, kept on the engine; none for the silent player.
    val sound: SoundController? = (player as? SoundTarget)?.let { SoundController(it, settings, scope) }

    // The sleep timer: a countdown with a fade, or stop after some songs.
    val sleep = SleepTimer(player, scope)

    // The lyrics of the song playing, for the side panel and the full player.
    val lyrics = LyricsModel(player, LyricsSources({ connection }, http, lyricsLibrary, settings, player.lengths), settings, scope)

    val navigator = Navigator()
    val popups = PopupHost()
    val searchFocus = FocusRequester()
    internal var searchFocusAttachments by mutableIntStateOf(0)
    internal val searchFocusAttached: Boolean get() = searchFocusAttachments > 0
    internal var pendingSearchFocus by mutableStateOf(false)
    internal var pendingSearchText by mutableStateOf("")

    // Whether the keyboard is in the side panel, where Escape closes it.
    var panelHasKeyboard by mutableStateOf(false)

    // Settings' page, the row asked for and its search.
    val settingsUi = SettingsUi()

    // Whether Settings is the page on screen.
    val inSettings: Boolean get() = navigator.current.page == Page.Settings

    init {
        // A host of the server in use showing another certificate than the
        // one trusted there: asked about again, over whatever is open.
        scope.launch {
            accounts.security.certificateChange.collect { asked ->
                if (asked != null) askAboutChangedCertificate(popups, accounts.security, asked)
            }
        }
        navigator.onMove = { from, to ->
            // The side panel is not drawn in Settings, so it cannot keep the
            // keyboard; leaving Settings clears its search.
            if (to == Page.Settings) panelHasKeyboard = false
            if (from == Page.Settings && to != Page.Settings) {
                settingsUi.query = ""
                settingsUi.aim(null)
            }
        }
    }

    // Opens Settings on `page` (or the page it last showed), bringing `row`
    // into view when given. Already in Settings, it only moves there.
    fun openSettings(page: String? = null, row: String? = null) {
        if (!popups.dismissAll()) return
        fullPlayer = false
        if (page != null) settingsUi.page = page
        settingsUi.aim(row)
        if (!inSettings) navigator.go(Page.Settings)
    }

    // Goes back to where Settings was opened from, or Home when it was the
    // first page.
    fun leaveSettings() {
        if (!inSettings) return
        if (!navigator.back()) navigator.replace(Page.Home)
    }

    // Settings' shortcut: leaves Settings when in it, else opens it on the
    // page it last showed. Every pop-up open closes first.
    fun toggleSettings() {
        if (!popups.dismissAll()) return
        if (inSettings) leaveSettings() else openSettings()
    }

    // Bumped by the search shortcut, so a Search page already open brings
    // its field back into view.
    var searchAsks by mutableStateOf(0)
        private set

    var connection by mutableStateOf<Connection?>(null)
        private set

    // The kept server being switched to, while it is asked whether it
    // answers; none otherwise.
    var switching by mutableStateOf<SavedServer?>(null)
        private set

    // A change of the signed-in user's password is on its way; only one at
    // a time goes.
    var changingPassword by mutableStateOf(false)
        private set

    // The sign-in page's fields, started from the server signed in to last.
    var signInForm by mutableStateOf(SignInForm(accounts.last))
        private set
    var library by mutableStateOf<LibraryStore?>(null)
        private set
    var fetches by mutableStateOf<Fetches?>(null)
        private set

    // "Find higher quality" on an Octo server; null on any other.
    var upgrades by mutableStateOf<UpgradeModel?>(null)
        private set

    // The downloads drawer on an Octo server; null on any other.
    var downloads by mutableStateOf<DownloadsModel?>(null)
        private set
    var search by mutableStateOf<SearchModel?>(null)
        private set
    var home by mutableStateOf<HomeStore?>(null)
        private set

    // The Library health page's report, its fixes and what the server lets
    // this user do to its files (deleting from disk too), for this sign-in.
    val health = HealthModel({ connection?.client }, scope)

    // The server's list of songs given another version, read at sign-in,
    // when the window comes back, after a pick here and before a song found
    // online is asked about; what it lists loses what this computer kept of
    // its old file.
    val versions = StreamVersionFeed(scope, settings, { connection }) { plan -> streamVersionsDropped(plan) }

    val songFix = SongFixWatcher(
        scope = scope,
        client = { connection?.client },
        onDone = { target, done -> handleSongFixDone(target, done) },
        onManualPick = { target, manual -> followFoundSearch(target.songId, target.title, manual.searchId) },
        onDetachedTerminalNotice = { line -> passingNotice(line) },
        onStreamVersionPicked = { target, answer ->
            streamVersionTakenForSong(target.songId, target.entryId?.toLongOrNull(), answer)
        },
    )

    // The Import page, on an Octo server.
    val imports = ImportModel({ connection?.client }, scope, openUrl = browse)

    // Live radio near the listener, from the Radio Browser catalog, and the
    // stations kept on this computer.
    val liveRadio = LiveRadioModel(settings, radioCatalog, { connection }, scope)

    // The live player's heart, for the song a station has on air.
    val liveHeart = LiveHeart(
        scope,
        find = { query -> search?.search(query, SearchFilter.Songs)?.let { found -> found.library.songs.map { FoundSong(it, true) } + found.outside.songs.map { FoundSong(it, false) } } },
        star = { song, on -> setStarred(listOf(fetches?.landedId(song.id)?.let { id -> song.copy(id = id) } ?: song), on) },
        missed = { _, query -> searchFor(query) },
        add = { song -> addOutside(song) },
        landed = { song -> fetches?.phase(song.id) == FetchPhase.Done },
        outsideAdd = { outside.add },
    )

    // Family, on an Octo server with it on: the account's abilities, which song actions and
    // the Family page follow.
    val family = FamilyModel({ connection?.client }, { connection?.family == true }, scope, account = { connection?.server?.id })

    var familyStartOpened = false

    // The server's Outside music, as the connection in use reports it; an
    // older server, or none, streams and saves.
    val outsideMusic: OutsideMusic get() = connection?.outsideMusic ?: OutsideMusic.Unreported

    // What a song found online offers this account on this server: the one
    // value every add, menu and button reads.
    val outside: OutsideActions get() = outsideActions(family.me.takeIf { connection?.family == true }, outsideMusic)

    // Library songs only as it holds now: the person's choice, or a server
    // with songs found online off.
    val libraryOnlyNow: Boolean get() = settings.current.libraryOnly(outsideMusic)

    // The animated art kept with downloaded albums.
    private val keptLoops: KeptLoops = KeptLoops(http) { offline.folder }

    // Songs kept on this computer to play without a connection.
    val offline = DesktopOffline(
        settings,
        http,
        scope,
        File(System.getProperty("user.home"), "Music${File.separator}Octo offline"),
        { connection },
        { library?.index?.songs },
        family,
        { words -> notice = words },
        keptLoops,
        askArt = { artAsker() },
    )

    // How to ask the server in use about an album's animated art, for the
    // albums kept here; none when it offers none or the setting is Off.
    private fun artAsker(): (suspend (String) -> AnimatedArtAnswer)? {
        val now = connection ?: return null
        if (settings.current.appearance.animatedArtSetting == AnimatedArtSetting.Off || !now.supports(OCTO_ANIMATED_ART)) return null
        return { id -> now.client.animatedArt(id) }
    }

    // Animated album covers on the server in use, and their loop files.
    val animated = AnimatedArtModel(http, scope, { connection }, keptLoops, PowerSaving(os).also { it.start(scope) })

    // What a stream asks the server for: this app's own quality without a
    // family, or when this device is left to the app; otherwise the file as
    // it is, and the server applies the account's choice.
    fun streamParams(): Map<String, String> {
        val quality = StreamQuality.entries.firstOrNull { it.name == settings.current.playback.streamQuality } ?: StreamQuality.Original
        val format = DownloadFormat.named(settings.current.playback.streamFormat)
        return streamParamsFor(appPicksQuality(connection?.family == true, family.deviceMode), quality, format)
    }


    // How the kept servers answer, and the scan and user of the one in use,
    // for Settings > Servers.
    val serverFacts = ServerFactsModel(accounts, { connection }, scope)

    // A newer Octo for the server in use, for its admin, and updating it.
    // Once an update followed here is in, the server's facts are read again.
    val serverUpdate = ServerUpdateWatcher(
        scope,
        object : LaterStore {
            override suspend fun dismissed(server: String): String? = settings.current.serverUpdateLater[server]

            override suspend fun dismiss(server: String, tag: String) {
                settings.update { it.copy(serverUpdateLater = it.serverUpdateLater + (server to tag)) }
            }
        },
        onFinished = { serverFacts.refresh() },
    )

    // Asked only at the server's own addresses, signed as every other call;
    // the shared client adds the server's headers where they may go.
    private val serverUpdateCalls = ServerUpdateHttp(http) { connection?.let { ownAddresses(it.client) } }

    private fun followServerUpdate(connection: Connection?) {
        serverUpdate.bind(connection?.takeIf { it.isOcto }?.server?.id, serverUpdateCalls)
    }

    // Octo's dashboard on the server in use, for what the app leaves to it.
    fun openDashboard() {
        val base = connection?.client?.baseUrl ?: return
        openUrl(base.newBuilder().encodedPath("/admin/").query(null).build().toString())
    }

    // The user's playlists, for the sidebar and "Add to playlist".
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set

    // The listener's playlist folders on a server listing
    // octoPlaylistFolders, as last read or changed (PlaylistFolderActions.kt).
    var folderTree by mutableStateOf(PlaylistFolderTree.Empty)
        private set

    // Takes the folders a folder call or read answered: the server's whole
    // list, as it stands after the call.
    internal fun takeFolders(answer: PlaylistFolders) {
        folderTree = PlaylistFolderTree(answer.folders, answer.places)
    }

    private val keptShelves = homeShelves?.let { HomeShelfStore(it, KeptShelves.serializer()) }

    var sidePanel by mutableStateOf(SidePanel.of(settings.current.sidePanel))
        private set

    var fullPlayer by mutableStateOf(false)

    // Where the player bar is in the window, for its pop-ups to open clear of it and its notices to center on it.
    var playerBarBounds by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    var remoteBannerBounds by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)

    // How tall the strip over the player is while it shows, for the page, notices and the
    // downloads pill to keep clear of it; null while it is hidden.
    var stripHeight by mutableStateOf<androidx.compose.ui.unit.Dp?>(null)

    // The bar with the controlling banner over it, as one block a bar pop-up opens clear of.
    val barBlock: androidx.compose.ui.unit.IntRect?
        get() {
            val bar = playerBarBounds ?: return null
            val banner = remoteBannerBounds?.takeIf { !it.isEmpty && it.bottom <= bar.top + 1 } ?: return bar
            return androidx.compose.ui.unit.IntRect(bar.left, minOf(bar.top, banner.top), bar.right, bar.bottom)
        }

    // The color the full player draws its words and controls in while it
    // shows, dark over a light loop or wash, for the window's own controls
    // above it; null while it is closed.
    var playerInk by mutableStateOf<androidx.compose.ui.graphics.Color?>(null)

    // What the full player shows beside the cover: the lyrics, the queue,
    // or nothing.
    var playerPanel by mutableStateOf<SidePanel?>(SidePanel.Lyrics)
        private set

    fun togglePlayerPanel(panel: SidePanel) {
        playerPanel = if (playerPanel == panel) null else panel
    }

    fun openFullPlayerPanel(panel: SidePanel) {
        playerPanel = panel
    }

    // The app's image loader, for what needs a cover outside a picture on
    // screen (the background, the system's player). Main sets it; with none
    // they download covers themselves.
    var coverImages: (() -> ImageLoader)? = null

    // Covers made ready for the full player's background.
    val washCovers = WashCovers(http, images = { coverImages?.invoke() })

    // The theme and accent every window is drawn in.
    val theme = ThemeState(settings.state, deviceDark, coverSeed(settings.state, player.state, { connection }, washCovers), scope)
    val palette: StateFlow<ResolvedPalette> get() = theme.palette

    // Playlists' designed covers; Main gives them a folder in the cache.
    val playlistArt = PlaylistArtStore(http)

    // One quiet line at the top of the main area, for something the
    // listener should know once (never a stack of toasts).
    var notice by mutableStateOf<String?>(null)

    private val starOverrides = mutableStateMapOf<String, Boolean>()
    private val starOrder = ArrayDeque<String>()

    internal val ratingOverrides = mutableStateMapOf<String, Int>()
    private val ratingOrder = ArrayDeque<String>()

    internal fun starOverridesCount(): Int = starOverrides.size

    private fun putStarOverride(key: String, value: Boolean) {
        synchronized(starOrder) {
            starOverrides[key] = value
            starOrder.remove(key)
            starOrder.addLast(key)
            while (starOrder.size > MAX_OVERRIDES) starOverrides.remove(starOrder.removeFirst())
        }
    }

    private fun removeStarOverride(key: String) {
        synchronized(starOrder) {
            starOverrides.remove(key)
            starOrder.remove(key)
        }
    }

    internal fun putRatingOverride(id: String, value: Int) {
        synchronized(ratingOrder) {
            ratingOverrides[id] = value
            ratingOrder.remove(id)
            ratingOrder.addLast(id)
            while (ratingOrder.size > MAX_OVERRIDES) ratingOverrides.remove(ratingOrder.removeFirst())
        }
    }

    internal fun removeRatingOverride(id: String) {
        synchronized(ratingOrder) {
            ratingOverrides.remove(id)
            ratingOrder.remove(id)
        }
    }

    private fun clearOverrides() {
        synchronized(starOrder) {
            starOverrides.clear()
            starOrder.clear()
        }
        synchronized(ratingOrder) {
            ratingOverrides.clear()
            ratingOrder.clear()
        }
    }

    private fun reconcileOverrides(index: LibraryIndex) {
        val starSnapshot: Map<String, Boolean> = synchronized(starOrder) {
            if (starOverrides.isEmpty()) emptyMap() else HashMap(starOverrides)
        }
        val ratingSnapshot: Map<String, Int> = synchronized(ratingOrder) {
            if (ratingOverrides.isEmpty()) emptyMap() else HashMap(ratingOverrides)
        }
        if (starSnapshot.isEmpty() && ratingSnapshot.isEmpty()) return

        val matchedStars = ArrayList<String>()
        val matchedRatings = ArrayList<String>()
        var remainingSongStars = 0
        var remainingAlbumStars = 0
        var remainingArtistStars = 0
        for (key in starSnapshot.keys) {
            when {
                key.startsWith("album:") -> remainingAlbumStars++
                key.startsWith("artist:") -> remainingArtistStars++
                else -> remainingSongStars++
            }
        }
        var remainingRatings = ratingSnapshot.size

        if (remainingSongStars > 0 || remainingRatings > 0) {
            for (song in index.songs) {
                if (remainingSongStars > 0) {
                    val expected = starSnapshot[song.id]
                    if (expected != null) {
                        if ((song.starred != null) == expected) matchedStars += song.id
                        remainingSongStars--
                    }
                }
                if (remainingRatings > 0) {
                    val expected = ratingSnapshot[song.id]
                    if (expected != null) {
                        if (cleanRating(song.userRating) == expected) matchedRatings += song.id
                        remainingRatings--
                    }
                }
                if (remainingSongStars == 0 && remainingRatings == 0) break
            }
        }
        if (remainingAlbumStars > 0) {
            val albumOverrides = HashMap<String, Boolean>(remainingAlbumStars)
            for ((key, value) in starSnapshot) {
                if (key.startsWith("album:")) albumOverrides[key.removePrefix("album:")] = value
            }
            for (album in index.albums) {
                val expected = albumOverrides[album.id]
                if (expected != null) {
                    if ((album.starred != null) == expected) matchedStars += "album:${album.id}"
                    if (--remainingAlbumStars == 0) break
                }
            }
        }
        if (remainingArtistStars > 0) {
            val artistOverrides = HashMap<String, Boolean>(remainingArtistStars)
            for ((key, value) in starSnapshot) {
                if (key.startsWith("artist:")) artistOverrides[key.removePrefix("artist:")] = value
            }
            for (artist in index.artists) {
                val expected = artistOverrides[artist.id]
                if (expected != null) {
                    if ((artist.starred != null) == expected) matchedStars += "artist:${artist.id}"
                    if (--remainingArtistStars == 0) break
                }
            }
        }
        if (matchedStars.isNotEmpty()) {
            synchronized(starOrder) {
                for (key in matchedStars) {
                    if (starOverrides[key] == starSnapshot[key]) {
                        starOverrides.remove(key)
                        starOrder.remove(key)
                    }
                }
            }
        }
        if (matchedRatings.isNotEmpty()) {
            synchronized(ratingOrder) {
                for (id in matchedRatings) {
                    if (ratingOverrides[id] == ratingSnapshot[id]) {
                        ratingOverrides.remove(id)
                        ratingOrder.remove(id)
                    }
                }
            }
        }
    }

    // The search box at the top of the sidebar: open or not, and its line.
    val omnibox = OmniboxState()

    // Keeps a search that led somewhere, as the phone does.
    fun rememberSearch(text: String) =
        settings.update { it.copy(recentSearches = withRecent(it.recentSearches, text)) }

    fun forgetSearches() = settings.update { it.copy(recentSearches = emptyList()) }

    // Opens the search box with the keyboard in it, for commands only with
    // `commands`.
    fun openSearch(commands: Boolean = false) {
        val closingPopup = popups.open
        if (!popups.dismissAll()) return
        fullPlayer = false
        pendingSearchText = ""
        if (commands) search?.type(COMMAND_MARK)
        omnibox.open = true
        omnibox.highlight = 0
        if (!closingPopup && !inSettings && omnibox.trigger == IntRect.Zero && searchFocusAttached) {
            runCatching { searchFocus.requestFocus() }
        } else {
            pendingSearchFocus = true
        }
    }

    // Opens or closes the mini player; the system side sets it.
    var toggleMiniPlayer: (() -> Unit)? = null

    // The Windows jump list, told what is played; null where there is none.
    // The system side sets it.
    var jumpList: JumpListHooks? = null

    // Songs that could not play this run, by id, with why, for their rows:
    // the last FAILED_SONGS_KEPT of them.
    val failedSongs = mutableStateMapOf<String, String>()
    private val failedOrder = ArrayDeque<String>()

    // The engine's own words for the notice's last failure, shown on asking.
    var noticeDetail by mutableStateOf<String?>(null)

    // Plays reach the server and this computer's play log; the queue is
    // kept on disk and on the server.
    val plays = PlayReporter(player, settings, { connection }, listeningRoot, scope)
    val queueKeeper = QueueKeeper(player, scope)
    val queueSync = ServerQueueSync(player, settings, { connection }, scope)

    // Octo Connect: this computer among the person's devices, and the
    // transport every control goes through (here, or the device controlled).
    val connect = DesktopConnect(
        player = player,
        settings = settings,
        queueSync = queueSync,
        sleep = sleep,
        scope = scope,
        transportFor = connectTransport,
        station = ::connectStation,
        canPlayOutside = { !libraryOnlyNow },
        computerName = { accounts.security.deviceName() },
        renamed = { accounts.security.deviceRenamed() },
        offerFolder = { c -> listeningRoot?.let { listeningFolder(it, c.server) } },
    )
    val controls = PlayerControls(player, connect)

    val mac: Boolean get() = os == DesktopOs.Mac

    // The filter field of the page on screen, when it has one (the song
    // lists' filter bar sets it while shown), so the find shortcut can go
    // there before the sidebar's search.
    var pageFilterFocus: FocusRequester? = null

    // Playlists as last read or changed here, for their pages, so an edit
    // shows at once and goes back if the server refuses it. Each is kept
    // with the server it came from. See PlaylistActions.kt.
    internal val playlistViews = mutableStateMapOf<String, PlaylistView>()
    private val playlistViewOrder = ArrayDeque<String>()

    // How many edits of each playlist are on their way to the server. A
    // fresh read is not shown until none are, so it cannot undo one.
    internal val playlistSaves = mutableStateMapOf<String, Int>()

    internal fun putPlaylistView(id: String, view: PlaylistView) {
        playlistViews[id] = view
        playlistViewOrder.remove(id)
        playlistViewOrder.addLast(id)
        while (playlistViews.size > MAX_PLAYLIST_VIEWS) {
            val victim = playlistViewOrder.firstOrNull { it != id && (playlistSaves[it] ?: 0) == 0 } ?: break
            playlistViewOrder.remove(victim)
            playlistViews.remove(victim)
        }
    }

    internal fun removePlaylistView(id: String) {
        playlistViews.remove(id)
        playlistViewOrder.remove(id)
    }

    // ---- The queue's edits and Autoplay (see QueueActions.kt) ----

    // A word the notice line offers beside its text, like Undo after a
    // queue edit; shown only while the notice is still the one it came with.
    var noticeAction by mutableStateOf<NoticeAction?>(null)
    // Whether the pointer is on the notice; a passing notice waits for it to move off.
    var noticeHovered by mutableStateOf(false)
    // The passing notice now showing, so an older one's timer never takes a newer one away.
    private var passingTurn = 0L

    // Keeps a station going, on a server that sends a station's next songs.
    val stationRefill = StationRefill(
        player,
        scope,
        supported = { connection?.supports(OCTO_STATIONS) == true },
        more = { id, after -> connection?.client?.stationSongs(id, STATION_BATCH, after).orEmpty() },
    ).also { it.start() }

    var activeRadioSession by mutableStateOf<ActiveRadioSession<Song>?>(null)
    internal var activeRadioSeeds: List<Song> = emptyList()
    internal var activeRadioSource: QueueSource? = null
    internal var activeRadioAnchorKey: Long? = null
    internal var replacingRadioQueue: Boolean = false
    internal var radioClearedUpcomingForKey: Long? = null
    internal var radioJob: Job? = null
    internal var radioSessionSeq: Long = 0L
    @Volatile internal var radioStarting: Boolean = false
    internal val radioStandsDownTick = MutableStateFlow(0)

    internal fun clearActiveRadioSession(cancelJob: Boolean = false) {
        if (cancelJob) {
            radioJob?.cancel()
            radioJob = null
        }
        radioStarting = false
        radioSessionSeq++
        activeRadioSession = null
        activeRadioSeeds = emptyList()
        activeRadioSource = null
        activeRadioAnchorKey = null
        radioClearedUpcomingForKey = null
        radioStandsDownTick.value = radioStandsDownTick.value + 1
    }

    // Keeps music playing when the queue runs out, when the listener wants it.
    val autoplay = Autoplay(
        player,
        settings.state.map { it.playback.autoplay }.stateIn(scope, SharingStarted.Eagerly, settings.current.playback.autoplay),
        scope,
        pick = { seed, exclude ->
            val state = player.state.value
            val playHistory = (state.played + listOfNotNull(state.current)).takeLast(30)
            val before = playHistory.map { it.song }.let { list ->
                if (list.lastOrNull()?.id == seed.id) list.dropLast(1) else list
            }
            // The listener's own songs keep Autoplay near their taste.
            val anchors = playHistory
                .filter { it.source != QueueSource.Autoplay && it.song.id != seed.id }
                .map { it.song }
                .takeLast(10)
                .reversed()
            val libOnly = libraryOnlyNow
            val baseTuning = settings.current.playback.radioTuning
            val effPct = effectiveDiscoveryPercent(baseTuning.clampedDiscoveryPercent, activeRadioSession?.overridePercent, libOnly)
            val tuning = baseTuning.copy(discoveryPercent = effPct)
            withContext(Dispatchers.Default) {
                autoplaySongs(
                    seed, exclude, connection?.client, library?.index, before, anchors,
                    rating = { ratingOf(it) }, tuning = tuning,
                    libraryOnly = libOnly,
                )
            }
        },
        standsDown = { state ->
            stationRefill.keepsGoing(state) ||
                radioStarting ||
                radioJob?.isActive == true ||
                activeRadioSession?.isRetuning == true ||
                (activeRadioSession?.appliedPercent == 100 &&
                    activeRadioSession?.shortfallNotice == ALL_NEW_EMPTY_NOTICE)
        },
        standsDownChanged = merge(stationRefill.settled, radioStandsDownTick),
        effectiveDiscoveryPercent = {
            effectiveDiscoveryPercent(
                settings.current.playback.radioDiscoveryPercent,
                activeRadioSession?.overridePercent,
                libraryOnlyNow,
            )
        },
        onCommitted = { seed, songs, effPct ->
            onAutoplayCommitted(seed, songs, effPct)
        },
    ).also { it.start() }

    // ---- End of the queue's edits ----

    // The account's live lists: songs picked by rules, kept on this
    // computer (see LiveListActions.kt).
    val liveLists = LiveListStore(scope)

    // A song whose details the Info tab shows instead of the playing one's,
    // until it is let go.
    var infoSong by mutableStateOf<Song?>(null)

    // The real lengths of songs whose listing was wrong, learned by playing
    // them, as screen state so rows already showing pick them up.
    var realLengths by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    // A song's real length in whole seconds, once playing it found its
    // listing wrong; null while the listing stands.
    fun realSeconds(song: Song): Int? = realLengths[song.id]?.let { ((it + 500) / 1_000).toInt() }

    // The start's second look at what the restored server offers (see
    // refreshExtensions), while it runs or once it is done.
    internal var extensionsAsked: Job? = null
        private set

    // When the server's extensions were last read on coming back to the
    // window; the start's own read counts.
    private val returnReads = ReturnReads()

    init {
        scope.launch { player.lengths.corrected.collect { realLengths = it } }
        if (listeningRoot != null) {
            plays.start()
            queueKeeper.start()
        }
        queueSync.start()
        connect.notices = { said ->
            val action = said.action
            val label = said.actionLabel
            passingNotice(said.line, if (action != null && label != null) NoticeAction(said.line, label) { action(); notice = null } else null)
        }
        connect.stripHidden = { fullPlayer }
        connect.start()
        watchProblems()
        followWebPlays()
        followFamilyLeft()
        followLive()
        followAnimatedArt()
        followRadioSession()
        // Songs queued at one of the server's addresses are asked for again
        // at the other once it moves between them.
        accounts.onRouteMoved = {
            player.reconnect()
            connect.reconnect()
        }
        // The server in use when Octo closed that could not be signed in to
        // as kept fills the sign-in page, saying why.
        if (restored != null) {
            signedIn(restored)
            refreshExtensions(restored)
        } else {
            accounts.takeStartAsk()?.let { ask -> accounts.find(ask.id)?.let { fillSignIn(it, ask.words, ask.certificate) } }
        }
    }

    // The server signed in to when Octo closed is asked again what it
    // offers, as the phone asks at each start, so an Octo updated since
    // shows what it gained. The pages read it afresh only when its list
    // changed, and only while it is still the one shown.
    private fun refreshExtensions(restored: Connection) {
        returnReads.sent(System.currentTimeMillis())
        extensionsAsked = scope.launch {
            val fresh = accounts.refreshExtensions(restored) ?: return@launch
            if (connection !== restored) return@launch
            useConnection(fresh)
            if (!fresh.outsideMusic.showsOutside) leaveFoundSongs()
        }
    }

    // The window came back: what the server offers is read again, at most
    // once a minute, counted from the last read sent, so a change to its
    // Outside music shows without signing in again. The pages are read
    // afresh only when the mode changed; another change to the list is
    // kept. Answers the read, or null when none was sent (`nowMs` is the
    // clock, for tests).
    fun refreshOnReturn(nowMs: Long = System.currentTimeMillis()): Job? {
        val asked = connection ?: return null
        if (!returnReads.due(nowMs)) return null
        returnReads.sent(nowMs)
        return scope.launch {
            val fresh = accounts.refreshExtensions(asked) ?: return@launch
            if (connection !== asked) return@launch
            if (fresh.outsideMusic == asked.outsideMusic) {
                connection = fresh
                connect.follow(fresh)
                return@launch
            }
            useConnection(fresh)
            if (!fresh.outsideMusic.showsOutside) leaveFoundSongs()
        }
    }

    // A song that could not play says so in the one notice line, and its
    // rows are marked, rather than it being skipped in silence.
    private fun watchProblems() {
        scope.launch {
            player.state.map { it.problem }.distinctUntilChanged().collect { problem ->
                if (problem == null) return@collect
                if (problem.kind == PlayProblemKind.WebBusy) {
                    webBusy(problem)
                    return@collect
                }
                val song = problem.song
                if (song != null) {
                    failedSongs[song.id] = problem.words
                    failedOrder.remove(song.id)
                    failedOrder.addLast(song.id)
                    while (failedOrder.size > FAILED_SONGS_KEPT) failedSongs.remove(failedOrder.removeFirst())
                }
                // A station that fails stops there; a song is skipped.
                notice = when {
                    song == null -> problem.words
                    isRadio(song.id) -> stoppedLine(song.title, problem.words)
                    problem.kind == PlayProblemKind.WebGone -> webSkipWords(song.title)
                    else -> skippedLine(song.title, problem.words)
                }
                noticeDetail = problem.detail
                if (song != null && problem.words == PlayFailure.Unreachable.words) askServerAfterFailure()
            }
        }
    }

    val webWaits = WebWaits()
    private var webRetry: Job? = null

    private fun webBusy(problem: PlayProblem) {
        val song = problem.song ?: return
        val seconds = problem.retryAfterSeconds ?: webWaits.next()
        notice = webRateLimitWords(seconds)
        noticeDetail = problem.detail
        webRetry?.cancel()
        webRetry = scope.launch {
            delay(seconds * 1_000L)
            val now = player.state.value
            if (now.problem === problem && now.current?.song?.id == song.id && !now.playing) player.resume()
        }
    }

    private fun followWebPlays() {
        scope.launch {
            player.state.map { it.soundPlaying && it.current?.song?.isExternal == true }.distinctUntilChanged().collect { heard -> if (heard) webWaits.reset() }
        }
    }

    // When the server was asked last after a song could not reach it.
    private var serverAskedAt = 0L

    // A song that could not reach the server: the server is asked once
    // through the app's own client, which notices a certificate that
    // changed there and asks about it again (ServerSecurity's
    // certificateChange); the audio engine fetches songs with a client of
    // its own. At most once every 10 s, and not while a question is up.
    private fun askServerAfterFailure() {
        val client = connection?.client ?: return
        val now = System.currentTimeMillis()
        if (now - serverAskedAt < 10_000 || accounts.security.certificateChange.value != null) return
        serverAskedAt = now
        scope.launch(Dispatchers.IO) { runCatching { client.ping() } }
    }

    // Each song's album and the next one's are asked about as it starts,
    // and the next song's loop is fetched ahead.
    private fun followAnimatedArt() {
        scope.launch {
            player.state.map { it.current?.song?.albumId to it.upcoming.firstOrNull()?.song?.albumId }.distinctUntilChanged().collect { (playing, next) ->
                animated.songChanged(playing, next, settings.current.appearance.animatedArtSetting)
            }
        }
    }

    private fun followRadioSession() {
        scope.launch {
            settings.state.map { it.libraryOnlyChoice }.distinctUntilChanged().drop(1).collect {
                val session = activeRadioSession
                autoplay.clearDoneFor(recheck = session == null)
                if (session == null) return@collect
                val target = effectiveDiscoveryPercent(
                    settings.current.playback.radioDiscoveryPercent,
                    session.overridePercent,
                    libraryOnlyNow,
                )
                retuneActiveRadio(target, isSessionOverride = false)
            }
        }
        scope.launch {
            settings.state.map { it.playback.radioDiscoveryPercent }.distinctUntilChanged().drop(1).collect { newPct ->
                val session = activeRadioSession
                if (session != null && session.overridePercent != null) return@collect
                autoplay.clearDoneFor(recheck = session == null)
                if (session == null) return@collect
                retuneActiveRadio(newPct, isSessionOverride = false)
            }
        }
        scope.launch {
            var prevCurrentKey: Long? = null
            var prevHadUpcoming = false
            player.state.collect { state ->
                val currentKey = state.current?.key
                val hadUpcoming = prevHadUpcoming
                val sameCurrent = prevCurrentKey != null && prevCurrentKey == currentKey
                prevCurrentKey = currentKey
                prevHadUpcoming = state.upcoming.isNotEmpty()
                if (state.upcoming.isNotEmpty()) radioClearedUpcomingForKey = null
                val session = activeRadioSession ?: return@collect
                if (replacingRadioQueue) return@collect
                val liveNow = state.live != null || state.current?.song?.id?.let(::isRadio) == true
                val clearedUpcoming = sameCurrent && hadUpcoming && state.upcoming.isEmpty() && !session.isRetuning
                if (clearedUpcoming && radioClearedUpcomingForKey != null && radioClearedUpcomingForKey == currentKey) {
                    radioClearedUpcomingForKey = null
                    return@collect
                }
                val source = activeRadioSource
                val anchor = activeRadioAnchorKey
                val queueReplaced = state.current != null &&
                    !session.isRetuning &&
                    state.queue.none { (source != null && it.source == source) || (anchor != null && it.key == anchor) }
                if (state.current == null || liveNow || clearedUpcoming || queueReplaced) {
                    clearActiveRadioSession()
                }
            }
        }
    }

    fun beforeQuit() {
        runBlocking(Dispatchers.IO) { withTimeoutOrNull(CONNECT_LEAVE_MS) { connect.leave() } }
        songFix.cancelAll()
        versions.clearHandled()
        clearActiveRadioSession(cancelJob = true)
        plays.flush()
        if (listeningRoot != null) queueKeeper.saveNow()
        liveLists.saveNow()
        libraryWatch?.cancel()
        libraryWatch = null
        library?.close()
        home?.close()
        search?.close()
        upgrades?.close()
        downloads?.close()
        fetches?.close()
        offline.close()
        washCovers.close()
    }

    fun signedIn(connection: Connection, note: String? = null, page: Page = Page.Home) {
        val views = viewsOf(connection)
        val old = upgrades
        val oldDownloads = downloads
        val oldFetches = fetches
        val oldLibrary = library
        val oldHome = home
        val oldSearch = search
        songFix.cancelAll()
        versions.clearHandled()
        offline.clearServerState()
        washCovers.clear()
        app.winters.octo.desktop.library.CoverRevisions.clear()
        lyrics.sources.clear()
        clearOverrides()
        clearActiveRadioSession(cancelJob = true)
        together {
            show(connection, views)
            notice = note
            noticeDetail = null
            failedSongs.clear()
            failedOrder.clear()
            playlistViews.clear()
            playlistViewOrder.clear()
            playlistSaves.clear()
            infoSong = null
            navigator.startOver(page)
        }
        old?.close()
        oldDownloads?.close()
        oldFetches?.close()
        oldLibrary?.close()
        oldHome?.close()
        oldSearch?.close()
        startReading(views)
        startListening(connection)
        crash?.signedIn()
    }

    private fun useConnection(connection: Connection) {
        val views = viewsOf(connection)
        val old = upgrades
        val oldDownloads = downloads
        val oldFetches = fetches
        val oldLibrary = library
        val oldHome = home
        val oldSearch = search
        together { show(connection, views) }
        old?.close()
        oldDownloads?.close()
        oldFetches?.close()
        oldLibrary?.close()
        oldHome?.close()
        oldSearch?.close()
        startReading(views)
    }

    // Follows the library read of the server in use.
    private var libraryWatch: Job? = null

    // What the pages read a server through: its library, finds, search and
    // Home. Made before any of it shows, and read only after.
    private class ServerViews(
        val library: LibraryStore,
        val fetches: Fetches?,
        val search: SearchModel,
        val home: HomeStore,
        val upgrades: UpgradeModel?,
        val downloads: DownloadsModel?,
    )

    private fun viewsOf(connection: Connection): ServerViews {
        val store = LibraryStore(connection.client, scope, connection.server.name)
        return ServerViews(
            store,
            if (connection.acquires) {
                Fetches(
                    connection.client, scope, onArrived = { store.load() }, onAsked = { downloads?.wake() },
                    outsideAdd = { outside.add }, mode = { connection.outsideMusic }, onRefused = { passingNotice(it) },
                ).also { it.resume() }
            } else {
                null
            },
            SearchModel(connection, { store.index }, { playlists }, scope, { settings.current.libraryOnly(connection.outsideMusic) }, store::takeIn),
            HomeStore(connection, scope, kept = keptShelves, sections = { homeSectionOrder(settings.current.appearance.homeSections) }),
            // Any Octo server: whether it can look for FLACs is asked live,
            // since the extensions saved at sign-in may be older than it.
            // How the looking goes is the drawer's to show; only a refusal
            // stays in the notice.
            if (connection.isOcto) {
                UpgradeModel(
                    connection.client, scope, reload = { store.load() }, notify = { notice = it },
                    asked = ::upgradeAsked, done = ::upgradeDone, health = health,
                    mayUpgrade = { upgradeAllowed(family.me.takeIf { connection.family }, connection.outsideMusic) },
                )
            } else {
                null
            },
            // The same for the downloads drawer.
            if (connection.isOcto) DownloadsModel(connection.client, scope, ended = { replaceEnded(it) }, removed = ::downloadRemoved) else null,
        )
    }

    // A download taken off the drawer with Remove: the song it was asked for
    // is no longer asked for or on its way here, so its "+" asks for it
    // again, and its heart is as the server has it now.
    private fun downloadRemoved(id: String) {
        fetches?.forgetAsked(listOf(id))
        removeStarOverride(id)
    }

    // Songs the server took on for a higher quality copy: said in passing,
    // with the drawer one click away when there is one.
    private fun upgradeAsked(line: String) {
        val drawer = downloads?.takeIf { it.supported == true }
        drawer?.wake()
        passingNotice(line, drawer?.let { NoticeAction(line, "Show downloads") { showSidePanel(SidePanel.Downloads) } })
    }

    // Some are done: the drawer says how each went. Without one, said in
    // passing, never left at the top of the page.
    private fun upgradeDone(line: String) {
        val drawer = downloads?.takeIf { it.supported == true }
        if (drawer != null) drawer.wake() else passingNotice(line)
    }

    // A notice that leaves on its own a few seconds later (once the pointer is off it), unless
    // another took its place meanwhile.
    fun passingNotice(line: String, action: NoticeAction? = null, showFor: Long = PASSING_NOTICE_MS, poll: Long = 100) {
        notice = line
        noticeDetail = null
        noticeAction = action
        val mine = ++passingTurn
        scope.launch {
            delay(showFor)
            while (noticeHovered && passingTurn == mine) delay(poll)
            if (passingTurn == mine && notice == line) {
                notice = null
                if (noticeAction?.text == line) noticeAction = null
            }
        }
    }

    // Opens the downloads drawer on a song's download, or on the list when
    // the server has not listed it yet.
    fun followDownload(id: String) {
        val drawer = downloads?.takeIf { it.supported == true } ?: return
        if (!drawer.showLogOf(id)) drawer.showList()
        showSidePanel(SidePanel.Downloads)
    }

    // Opens the downloads drawer on Find songs for one song.
    fun findSongs(song: Song) {
        if (!outsideMusic.savesOutside) return passingNotice(refusalNote(outsideMusic, OutsideAdd.None))
        val drawer = downloads?.takeIf { it.supported == true } ?: return
        drawer.find(song.id, song.title)
        showSidePanel(SidePanel.Downloads)
    }

    fun followFoundSearch(songId: String, title: String, searchId: String) {
        val drawer = downloads ?: return
        drawer.follow(songId, title, searchId)
        if (fullPlayer) {
            playerPanel = SidePanel.Downloads
        } else {
            showSidePanel(SidePanel.Downloads)
        }
    }

    private fun show(connection: Connection, views: ServerViews) {
        this.connection = connection
        library = views.library
        fetches = views.fetches
        upgrades = views.upgrades
        downloads = views.downloads
        search = views.search
        home = views.home
        health.forget()
        imports.forget()
        family.forget()
        serverFacts.forget()
        liveRadio.forget()
        followServerUpdate(connection)
        animated.follow(connection)
        // The family decides what adding an outside song does and who picks
        // the stream quality, so it is read before the first song plays.
        if (connection.family) scope.launch { family.plan() }
        offline.poke()
        versions.refreshSoon()
        connect.follow(connection)
    }

    private fun startReading(views: ServerViews) {
        views.library.load()
        // Kept songs are checked against each read of the library, such as
        // the one after a song's file is swapped for a better copy, and a
        // song brought in here that has since been deleted offers its "+".
        libraryWatch?.cancel()
        libraryWatch = scope.launch {
            views.library.state.filterIsInstance<LibraryState.Ready>().collect { ready ->
                reconcileOverrides(ready.index)
                offline.poke()
                views.fetches?.forgetGone(ready.index::hasSong)
            }
        }
        views.upgrades?.start()
        views.downloads?.start()
        // Whether songs can be deleted from disk, for every song menu.
        if (connection?.isOcto == true) health.askServer()
        if (connection?.supports(OCTO_MANAGE_EXTENSION) == true) {
            scope.launch { serverFacts.refreshUser() }
        }
        refreshPlaylists()
    }

    // Makes the changes all show at once. Should another thread have written
    // one of the same values meanwhile, they are made again directly, so
    // nothing is lost; each change here can safely run twice.
    private fun together(change: () -> Unit) {
        val snapshot = Snapshot.takeMutableSnapshot()
        try {
            snapshot.enter(change)
            if (snapshot.apply() !is SnapshotApplyResult.Success) change()
        } finally {
            snapshot.dispose()
        }
    }

    // This account's queue comes back, its waiting plays are sent, and a
    // queue saved on another device may be offered.
    private fun startListening(connection: Connection) {
        val folder = listeningRoot?.let { listeningFolder(it, connection.server) }
        queueKeeper.folder = folder
        queueSync.folder = folder
        queueSync.reset()
        liveLists.open(folder?.let { File(it, LiveListStore.FILE_NAME) })
        scope.launch {
            if (folder != null) {
                queueKeeper.restore()?.let {
                    queueSync.restored(it)
                    queueSync.putBack()
                    leaveFoundSongs()
                }
            }
            queueSync.check(force = true)
        }
        plays.signedIn()
    }

    // Leaves the server in use: what was playing counts, the queue and live
    // lists are kept in its own folder for next time, and the player stops.
    private fun leaveServer() {
        songFix.cancelAll()
        versions.clearHandled()
        clearActiveRadioSession(cancelJob = true)
        plays.flush()
        if (listeningRoot != null) queueKeeper.saveNow()
        queueKeeper.folder = null
        queueSync.folder = null
        queueSync.reset()
        liveLists.saveNow()
        liveLists.open(null)
        player.clear()
    }

    // Signs out of the server in use. It stays in the list of servers,
    // without its password, and the sign-in page opens. Its ticket is taken
    // now, so a sign-in, edit or switch still on its way does not bring a
    // server back after.
    fun signOut() {
        // The server the window shows, whatever a change still on its way
        // made the one in use meanwhile; the ticket lets go of that one.
        val shown = connection?.server?.id
        leaveServer()
        val stop = accounts.stopTicket(shown)
        // The server is forgotten at once; the password store is left to
        // finish off the window's thread.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { accounts.signOut(shown, stop) }
        signedOut()
    }

    private fun signedOut() {
        connect.follow(null)
        songFix.cancelAll()
        versions.clearHandled()
        clearActiveRadioSession(cancelJob = true)
        val form = SignInForm(accounts.last)
        libraryWatch?.cancel()
        libraryWatch = null
        upgrades?.close()
        downloads?.close()
        fetches?.close()
        library?.close()
        home?.close()
        search?.close()
        together {
            signInForm = form
            connection = null
            library = null
            fetches = null
            upgrades = null
            downloads = null
            search = null
            home = null
            health.forget()
            family.forget()
            serverFacts.forget()
            liveRadio.forget()
            followServerUpdate(null)
            animated.follow(null)
            playlists = emptyList()
            folderTree = PlaylistFolderTree.Empty
            fullPlayer = false
            failedSongs.clear()
            failedOrder.clear()
            playlistViews.clear()
            playlistViewOrder.clear()
            playlistSaves.clear()
            infoSong = null
            navigator.startOver()
        }
        clearOverrides()
        washCovers.clear()
        offline.clearServerState()
        app.winters.octo.desktop.library.CoverRevisions.clear()
        lyrics.sources.clear()
    }

    // Fills the sign-in page with a kept server, asking for its password;
    // signing in then brings that server up to date rather than keeping
    // another. With `certificate`, its client certificate could not be
    // read: its saved password stays, and the page opens on the certificate.
    fun fillSignIn(server: SavedServer, note: String? = null, certificate: Boolean = false) {
        val carried = signInForm.linkNote
        signInForm = SignInForm(server, keepsSecret = certificate).also { form ->
            form.keptId = server.id
            note?.let { form.result = false to it }
            if (certificate) form.askForCertificate()
            carried?.let(form::noteLink)
        }
    }

    // Makes another kept server the one in use. It is asked first, so one out
    // of reach leaves everything as it was and says why. Then what was
    // playing stops, its queue kept on its own server's side for next time,
    // and the library, queue, live lists and covers become the new server's.
    // `done` hears how it went (a server whose password is not kept asks
    // for it there).
    fun switchTo(id: String, page: Page = Page.Home, done: (SwitchOutcome) -> Unit = {}) {
        val target = accounts.find(id) ?: return
        if (switching != null || id == connection?.server?.id) return
        switching = target
        val ticket = accounts.ticket()
        scope.launch {
            val outcome = try {
                accounts.switchTo(id, ticket)
            } finally {
                switching = null
            }
            when (outcome) {
                is SwitchOutcome.Done -> arrive(outcome.connection, page)
                is SwitchOutcome.Failed -> if (connection == null) signInForm.result = false to outcome.message else notice = outcome.message
                is SwitchOutcome.NeedsPassword -> Unit
                is SwitchOutcome.NeedsCertificate -> Unit
                SwitchOutcome.Overtaken -> Unit
            }
            done(outcome)
        }
    }

    // Moves the window over to another server's connection, saying so in
    // the notice line, and plainly when music was stopped for it. A
    // connection begun before a later switch, sign-out or removal is left
    // alone, as the accounts left it.
    fun arrive(connection: Connection, page: Page = Page.Home, note: String? = null) {
        if (accounts.isInUse(connection)) moveTo(connection, page, note)
    }

    private fun moveTo(connection: Connection, page: Page, note: String?) {
        val from = this.connection?.server
        val playing = player.state.value.let { it.current != null && it.playing }
        if (from != null) leaveServer()
        val words = switchNotice(connection.server.name, from?.name, playing)
        signedIn(connection, listOfNotNull(words, note).joinToString(" ").ifEmpty { null }, page)
    }

    // A kept server's connection changed (its address, headers, sign-in
    // page or way of signing in were edited). The same account keeps
    // playing, its queued songs asked for afresh with the new details;
    // another account on it is a switch. An edit that finishes after a later
    // switch, sign-out or removal is left alone.
    fun reconnected(connection: Connection) {
        if (!accounts.isInUse(connection)) return
        val now = this.connection
        if (now != null && now.server.key == connection.server.key) {
            useConnection(connection)
            player.reconnect()
        } else {
            moveTo(connection, Page.Settings, null)
        }
    }

    // Changes the signed-in user's password on the server in use. Songs
    // queued with the old one are asked for again with the new.
    suspend fun changePassword(connection: Connection, current: String, new: String, family: Boolean = false): PasswordOutcome {
        changingPassword = true
        try {
            val outcome = accounts.changePassword(connection, current, new, family)
            if (outcome.result == PasswordChange.Changed) player.reconnect()
            return outcome
        } finally {
            changingPassword = false
        }
    }

    // Signs out of a kept server that is not the one in use; the one in use
    // signs out as above.
    fun signOutOf(id: String) {
        if (id == connection?.server?.id) return signOut()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { accounts.signOut(id) }
    }

    private fun followFamilyLeft() {
        scope.launch { snapshotFlow { family.left }.filterNotNull().collect(::familyLeft) }
    }

    fun familyLeft(left: Left) {
        family.leftHandled()
        val shown = connection?.server?.id
        val id = left.accountId ?: shown
        val onScreen = id != null && id == shown && switching == null
        if (id != null) removeServer(id, forgetHere = true)
        if (onScreen) signInForm = SignInForm(null).also { it.result = true to left.line } else passingNotice(left.line)
    }

    // Takes a server off the list. Its songs and playlists stay on the
    // server; with `forgetHere`, this computer's plays, queue and live lists
    // for it are deleted too, otherwise they stay in case it is added again.
    fun removeServer(id: String, forgetHere: Boolean) {
        val server = accounts.find(id) ?: return
        CrashNeedles.record(logFolder(os), CrashNeedles.ofServer(server), System.currentTimeMillis())
        val inUse = id == connection?.server?.id
        if (inUse) leaveServer()
        // Taken now, as a sign-out takes its own.
        val stop = if (inUse) accounts.stopTicket(id, removing = true) else null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            accounts.remove(id, stop)
            if (forgetHere && listeningRoot != null) {
                withContext(Dispatchers.IO) { runCatching { listeningFolder(listeningRoot, server).deleteRecursively() } }
            }
        }
        if (inUse) signedOut()
    }

    fun refreshPlaylists() {
        val client = connection?.client ?: return
        val home = home
        val folders = playlistFoldersOffered
        scope.launch {
            try {
                playlists = client.playlists()
                playlistsReadAt = System.currentTimeMillis()
                home?.playlistsAnswered(playlists)
            } catch (e: SubsonicException) {
                // The sidebar keeps what it had.
            }
            if (folders) {
                try {
                    val answer = client.playlistFolders()
                    // Not for a server left meanwhile.
                    if (connection?.client === client) takeFolders(answer)
                } catch (e: SubsonicException) {
                    // The folders keep what they had.
                }
            }
        }
    }

    // Takes a playlist out of the sidebar's list at once.
    internal fun dropPlaylist(id: String) {
        playlists = playlists.filterNot { it.id == id }
    }

    // When the sidebar's playlists were last read.
    private var playlistsReadAt = 0L

    // The window is in front again: playlists may have been deleted or
    // made on another device, and Octo makes its mixes and stations anew
    // now and then, so a list older than a minute is read again.
    // Songs other devices gave another version meanwhile are read too.
    fun windowCameBack(now: Long = System.currentTimeMillis()) {
        refreshPlaylistsIfOld(now)
        versions.refreshSoon()
        connect.cameBack()
    }

    // Home is opened: the lists Octo makes for the listener are made on the
    // server when playlists are asked for, so a first sign-in can read them
    // a moment before they exist. A list older than a minute is read again.
    fun refreshPlaylistsIfOld(now: Long = System.currentTimeMillis()) {
        if (now - playlistsReadAt >= PLAYLISTS_FRESH_MS) refreshPlaylists()
    }

    // The side panel as drawn: none in Settings, where the open one waits
    // for the way out.
    val shownPanel: SidePanel? get() = sidePanel.takeIf { !inSettings }

    fun toggleSidePanel(panel: SidePanel) = showSidePanel(if (shownPanel == panel) null else panel)

    // Opens the panel on a tab, or closes it with null. Opening one from
    // Settings leaves Settings first, so it shows.
    fun showSidePanel(panel: SidePanel?) {
        if (panel != null) leaveSettings()
        sidePanel = panel
        settings.update { it.copy(sidePanel = panel?.key) }
    }

    fun showInfo(song: Song?) {
        infoSong = song
        showSidePanel(SidePanel.Info)
    }

    // The frame's own settings, changed as the listener drags and folds it.
    fun updateFrame(change: (FramePrefs) -> FramePrefs) =
        settings.update { it.copy(frame = change(it.frame)) }

    // One song table's own columns and widths, changed from its heading.
    fun updateTable(id: String, change: (TablePrefs) -> TablePrefs) =
        settings.update { it.copy(tables = it.tables + (id to change(it.tables[id] ?: TablePrefs()))) }

    fun isPinned(playlistId: String) = playlistId in settings.current.frame.pinnedPlaylists

    fun setPinned(playlistId: String, pinned: Boolean) = updateFrame { frame ->
        frame.copy(pinnedPlaylists = if (pinned) (frame.pinnedPlaylists - playlistId) + playlistId else frame.pinnedPlaylists - playlistId)
    }

    // Playing and queueing.

    // `source` names the list for the queue ("OK Computer"); without one,
    // the page it was played from names it (queueNameFor).
    fun play(songs: List<Song>, start: Int = 0, shuffle: Boolean = false, source: String? = null) {
        if (songs.isEmpty()) return
        if (connect.routesControls) return connect.playTracks(songs, start, shuffle)
        // A station's page plays the station, which keeps going.
        val page = navigator.current.page
        if (source == null && page is Page.Playlist && isStationId(page.id)) {
            playlists.firstOrNull { it.id == page.id && (it.octoGroup == null || it.octoGroup == "station") }
                ?.let { return playStation(songs, start, shuffle, page.id, it.name) }
        }
        val listName = { id: String -> playlists.firstOrNull { it.id == id }?.name ?: liveLists.byId(id)?.name }
        val name = source ?: queueNameFor(navigator.current.page, songs, listName)
        clearActiveRadioSession()
        player.play(songs, if (shuffle) (songs.indices).random() else start, shuffle, QueueSource.Played(name))
        jumpList?.let { list -> jumpTargetFor(navigator.current.page, songs, listName)?.let(list::played) }
    }

    // Plays a station's songs from one of them, under its name; as they run
    // low, more of its kind are added. Shuffled, its songs are put in a new
    // order, so the songs added later still come after them.
    fun playStation(songs: List<Song>, start: Int, shuffle: Boolean, id: String, name: String) {
        if (songs.isEmpty()) return
        if (connect.routesControls) return connect.playTracks(songs, start, shuffle)
        clearActiveRadioSession()
        val order = if (shuffle) songs.shuffled() else songs
        player.play(order, if (shuffle) 0 else start, false, QueueSource.Station(id, name))
    }

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (connect.routesControls) return connect.playNext(songs)
        player.playNext(songs)
        queueAdded(queueAddWords(songs.size, next = true))
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (connect.routesControls) return connect.addToQueue(songs)
        player.addToQueue(songs)
        queueAdded(queueAddWords(songs.size, next = false))
    }

    fun setVolume(volume: Float) {
        if (connect.routesControls) return connect.remoteVolume(volume)
        player.setVolume(volume)
        keepVolume()
    }

    // A station another device asked this computer to play: one of the
    // server's by its id, or one kept on Live radio by its catalog id.
    private suspend fun connectStation(stationId: String?, stationUuid: String?): Song? {
        val client = connection?.client
        if (stationId != null && client != null) {
            val found = runCatching { client.radioStations() }.getOrNull()?.firstOrNull { it.id == stationId && it.streamUrl.isNotBlank() }
            if (found != null) return liveSong(found.radioId())
        }
        if (stationUuid.isNullOrBlank()) return null
        return liveRadio.kept().stations.firstOrNull { it.uuid == stationUuid }?.let { liveSong(it.radioId()) }
    }

    fun setMuted(muted: Boolean) {
        if (connect.routesControls) return connect.remoteMute(muted)
        player.setMuted(muted)
        keepVolume()
    }

    fun stepVolume(delta: Float) {
        if (connect.routesControls) return connect.remoteStepVolume(delta)
        player.stepVolume(delta)
        keepVolume()
    }

    private fun keepVolume() {
        val level = player.state.value.volume
        settings.update { it.copy(playback = it.playback.copy(volume = level)) }
    }

    // Plays to another output, remembered for the next run.
    fun selectOutput(id: String) {
        player.selectOutput(id)
        settings.update { it.copy(playback = it.playback.copy(outputDevice = id.takeUnless { it == DEFAULT_OUTPUT })) }
    }

    // Favourites, as server stars. A heart set or cleared here shows from
    // the overrides until the next library read brings the server's own,
    // so the library is not read or sorted again for it.

    fun isStarred(song: Song): Boolean = starOverrides[song.id] ?: (song.starred != null)

    fun setStarred(songs: List<Song>, starred: Boolean) {
        val client = connection?.client ?: return
        val ids = songs.map { it.id }.distinct()
        ids.forEach { putStarOverride(it, starred) }
        scope.launch {
            try {
                if (starred) client.star(ids) else client.unstar(ids)
                offline.poke()
            } catch (e: SubsonicException) {
                ids.forEach { removeStarOverride(it) }
                notice = "Couldn't change favorites: ${e.userMessage()}"
            }
        }
    }

    fun isAlbumStarred(id: String, starred: String?): Boolean = starOverrides["album:$id"] ?: (starred != null)

    fun isArtistStarred(id: String, starred: String?): Boolean = starOverrides["artist:$id"] ?: (starred != null)

    // Albums and artists as favourites. Only for what is in the library: on
    // Octo, starring an album found online would download it.
    fun setAlbumStarred(id: String, starred: Boolean) = starWhole("album:$id", starred) { client ->
        if (starred) client.starAlbums(listOf(id)) else client.unstarAlbums(listOf(id))
    }

    fun setArtistStarred(id: String, starred: Boolean) = starWhole("artist:$id", starred) { client ->
        if (starred) client.starArtists(listOf(id)) else client.unstarArtists(listOf(id))
    }

    private fun starWhole(key: String, starred: Boolean, call: suspend (app.winters.octo.subsonic.SubsonicClient) -> Unit) {
        val client = connection?.client ?: return
        putStarOverride(key, starred)
        scope.launch {
            try {
                call(client)
            } catch (e: SubsonicException) {
                removeStarOverride(key)
                notice = "Couldn't change favorites: ${e.userMessage()}"
            }
        }
    }

    // Playlists.

    fun addToPlaylist(playlistId: String, songs: List<Song>) {
        val client = connection?.client ?: return
        val formPost = connection?.server?.extensions?.any { it.startsWith("$FORM_POST_EXTENSION:") } == true
        scope.launch {
            try {
                client.updatePlaylist(playlistId, songIdsToAdd = songs.map { it.id }, formPost = formPost)
                refreshPlaylists()
            } catch (e: SubsonicException) {
                notice = "Couldn't add to the playlist: ${e.userMessage()}"
            }
        }
    }

    fun createPlaylist(name: String, songs: List<Song>, then: (String?) -> Unit = {}) {
        val client = connection?.client ?: return
        val formPost = connection?.server?.extensions?.any { it.startsWith("$FORM_POST_EXTENSION:") } == true
        scope.launch {
            try {
                val made = client.createPlaylist(name.trim(), songs.map { it.id }, formPost)
                refreshPlaylists()
                then(made?.id)
            } catch (e: SubsonicException) {
                notice = "Couldn't make the playlist: ${e.userMessage()}"
                then(null)
            }
        }
    }

    // Songs of an album, for the menus on album cards.
    suspend fun albumSongs(id: String): List<Song> = connection?.client?.album(id)?.song.orEmpty()

    // What the listener may do with a playlist: their own, a family
    // playlist under Octo's rules, or nothing (playlistAccess). Octo's own
    // answers decide where the server gives them.
    fun access(playlist: Playlist): PlaylistAccess =
        playlist.access(connection?.client?.username, family.me, removesById = connection?.supports(FAMILY_PLAYLISTS_EXTENSION) == true)

    // Whether the server takes playlist changes in a form body.
    internal val formPost: Boolean
        get() = connection?.server?.extensions?.any { it.startsWith("$FORM_POST_EXTENSION:") } == true

    // Whether the server keeps songs found online in the listener's own
    // playlists (octoPlaylistSongs): only then do such songs go to Add to
    // playlist and to drops, a reorder carries the page's changed time, and
    // removals go by song.
    val playlistSongs: Boolean
        get() = connection?.supports(PLAYLIST_SONGS_EXTENSION) == true

    // Whether the server keeps the listener's playlist folders.
    val playlistFoldersOffered: Boolean
        get() = connection?.supports(PLAYLIST_FOLDERS_EXTENSION) == true

    // Sort orders kept between runs.

    var songOrder by mutableStateOf(SortList.Songs.decode(settings.current.songSort))
        private set

    fun sortSongs(order: SortOrder) {
        songOrder = order
        settings.update { it.copy(songSort = SortList.Songs.encode(order)) }
    }

    var albumOrder by mutableStateOf(SortList.Albums.decode(settings.current.albumSort))
        private set

    fun sortAlbums(order: SortOrder) {
        albumOrder = order
        settings.update { it.copy(albumSort = SortList.Albums.encode(order)) }
    }

    // The window's keyboard shortcuts. `typing`: a text field has the keyboard.
    fun perform(shortcut: Shortcut, typing: Boolean = false): Boolean {
        when (shortcut) {
            Shortcut.PlayPause -> controls.togglePlay()
            Shortcut.SeekBack -> return controls.seekBy(-SEEK_STEP_MS)
            Shortcut.SeekForward -> return controls.seekBy(SEEK_STEP_MS)
            Shortcut.VolumeUp -> stepVolume(VOLUME_STEP)
            Shortcut.VolumeDown -> stepVolume(-VOLUME_STEP)
            Shortcut.Search -> if (connection != null) openSearch() else return false
            // The list's own filter when the page has one, else the search box.
            Shortcut.Filter -> when {
                connection == null -> return false
                pageFilterFocus != null && !fullPlayer -> runCatching { pageFilterFocus?.requestFocus() }.getOrElse { openSearch() }
                else -> openSearch()
            }
            Shortcut.Commands -> if (connection != null) openSearch(commands = true) else return false
            Shortcut.Lyrics -> if (connection != null) toggleSidePanel(SidePanel.Lyrics) else return false
            Shortcut.Queue -> if (connection != null) toggleSidePanel(SidePanel.Queue) else return false
            Shortcut.Info -> if (connection != null) toggleSidePanel(SidePanel.Info) else return false
            // Settings holds the sidebar's place, so there is nothing to fold.
            Shortcut.Sidebar -> if (connection != null && !inSettings) updateFrame { it.copy(sidebarRail = !it.sidebarRail) } else return false
            Shortcut.MiniPlayer -> toggleMiniPlayer?.invoke() ?: return false
            Shortcut.Settings -> if (connection != null) toggleSettings() else return false
            Shortcut.Back -> navigator.back()
            Shortcut.Forward -> navigator.forward()
            Shortcut.CloseLayer -> return closeLayer(typing)
        }
        return true
    }

    // Escape closes the topmost thing open: a menu, the full player, then
    // the side panel holding the keyboard. The search box's field and other
    // text fields deal with it themselves, except Settings' search, which
    // is cleared and then leaves. Last, Escape leaves Settings.
    private fun closeLayer(typing: Boolean): Boolean {
        val ui = settingsUi
        when {
            // A sheet whose sign-in commits stays, and Escape goes no further.
            popups.open -> popups.dismiss()
            fullPlayer -> fullPlayer = false
            omnibox.open -> if (pendingSearchFocus) {
                omnibox.open = false
                pendingSearchFocus = false
                pendingSearchText = ""
            } else return false
            shownPanel != null && panelHasKeyboard -> showSidePanel(null)
            typing && inSettings && ui.searchHasKeyboard -> if (ui.query.isNotEmpty()) ui.query = "" else leaveSettings()
            typing -> return false
            inSettings -> leaveSettings()
            else -> return false
        }
        return true
    }
}

// How long the sidebar's playlists count as fresh when the window comes back.
const val PLAYLISTS_FRESH_MS = 60_000L

// What the app calls itself to the radio catalog: "Octo/1.7.0 (desktop)".
fun liveRadioAgent(version: String? = System.getProperty("octo.version")): String =
    "Octo/${version?.trim()?.takeIf(String::isNotEmpty) ?: "dev"} (desktop)"

// The app's connections, naming the app to the catalog as liveRadioAgent
// does, over the name every other host hears.
private fun catalogHttp(http: OkHttpClient): OkHttpClient {
    val agent = liveRadioAgent()
    return http.newBuilder().addNetworkInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", agent).build()) }.build()
}

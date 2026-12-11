package app.winters.octo.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.winters.octo.design.LocalPopups
import app.winters.octo.design.PopupLayer
import app.winters.octo.design.ProvideWindowLook
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.audio.LOCAL_PREFIX
import app.winters.octo.desktop.downloads.DownloadsModel
import app.winters.octo.desktop.downloads.DrawerView
import app.winters.octo.desktop.lyrics.LyricsSong
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.songfix.ADMIN_ACTION_EDIT_TAGS
import app.winters.octo.desktop.songfix.ADMIN_ACTION_FIX_COVER
import app.winters.octo.desktop.songfix.ADMIN_ACTION_MOVE_TO_TRASH
import app.winters.octo.desktop.songfix.OCTO_MANAGE_EXTENSION
import app.winters.octo.desktop.songfix.TagDraft
import app.winters.octo.desktop.songfix.computeTagEdits
import app.winters.octo.desktop.songfix.isOctoLibraryAdmin
import app.winters.octo.desktop.songfix.tagDraftOf
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.playback.QueueSource
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.LibraryActions
import app.winters.octo.subsonic.SONG_FIX_EXTENSION
import app.winters.octo.subsonic.STREAM_VERSIONS_EXTENSION
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SongTag
import app.winters.octo.versions.StreamVersionWords
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
class FullPlayerAndInfoPanelTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val silent = SilentPlayer()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun waitFor(label: String = "condition", check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("Timed out waiting for $label", check())
    }

    private fun find(node: SemanticsNode, test: (SemanticsNode) -> Boolean): SemanticsNode? {
        if (test(node)) return node
        return node.children.firstNotNullOfOrNull { find(it, test) }
    }

    private fun ImageComposeScene.node(test: (SemanticsNode) -> Boolean): SemanticsNode? =
        semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode, test) }

    private fun ImageComposeScene.click(spot: Offset) {
        sendPointerEvent(PointerEventType.Move, spot)
        sendPointerEvent(PointerEventType.Press, spot, buttons = PointerButtons(isPrimaryPressed = true))
        sendPointerEvent(PointerEventType.Release, spot)
        repeat(3) { render() }
    }

    private fun ImageComposeScene.textNode(label: String): SemanticsNode? =
        node { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } == label }

    private fun ImageComposeScene.descNode(label: String): SemanticsNode? =
        node { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() == label }

    private fun app(
        extensions: List<String> = emptyList(),
        adminRole: Boolean? = null,
    ): AppState {
        val extJson = extensions.joinToString(",") { raw ->
            val name = raw.substringBefore(':')
            val version = raw.substringAfter(':', "1").toIntOrNull() ?: 1
            """{"name":"$name","versions":[$version]}"""
        }
        server.answer("getOpenSubsonicExtensions", """"openSubsonicExtensions":[$extJson]""", type = if (extensions.isNotEmpty()) "octo" else "navidrome")
        server.answer("getAlbumList2", """"albumList2":{"album":[]}""")
        server.answer("getArtists", """"artists":{"index":[]}""")
        server.answer("getPlaylists", """"playlists":{"playlist":[]}""")
        server.answer("search3", """"searchResult3":{"song":[]}""")
        if (adminRole != null) {
            server.answer("getUser", """"user":{"username":"winters","adminRole":$adminRole}""", type = "octo")
        }
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        val http = OkHttpClient()
        val app = AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            scope,
            DesktopOs.Windows,
            silent,
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = server.connection(extensions),
        )
        if (adminRole != null && "$OCTO_MANAGE_EXTENSION:1" in extensions) {
            waitFor("user adminRole loaded") { app.serverFacts.user != null }
        }
        return app
    }

    @Test
    fun fullPlayerRendersMoreButtonAndOpensFixThisSongWithoutCollapsingOnEscape() {
        server.answer(
            "getSongFixOptions",
            """"songFixOptions":{"id":"tr-1","origin":"library","canReplace":true,"canRequestFix":false,"canEditMetadata":true,"canPickManually":true,"canPickStreamVersion":false,"canOpenManage":false,"serverMode":"octo","putBack":{"available":true,"wasSummary":"MP3 320 kbps","nowSummary":"FLAC"},"metadataPaths":{"canLookupTags":true,"canSwapCover":true,"canChooseLyrics":true,"canOpenManage":false}}""",
            type = "octo",
        )
        val app = app(extensions = listOf("$SONG_FIX_EXTENSION:1"))
        silent.play(listOf(Song("tr-1", "Wick Man", artist = "Drake")), 0, false, QueueSource.You)
        app.fullPlayer = true

        val scene = ImageComposeScene(1200, 900, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides app.popups) {
                    Box(Modifier.fillMaxSize()) {
                        FullPlayer(app, Modifier.fillMaxSize())
                        PopupLayer(app.popups, haze)
                    }
                }
            }
        }
        try {
            repeat(3) { scene.render() }
            val more = scene.descNode("More")
            assertNotNull(more)
            assertEquals(Role.Button, more!!.config.getOrNull(SemanticsProperties.Role))
            assertTrue(more.boundsInRoot.width >= 24f)
            assertTrue(more.boundsInRoot.height >= 24f)

            scene.click(more.boundsInRoot.center)
            val fixRow = scene.textNode(SongFixWords.MENU_ROW)
            assertNotNull(fixRow)
            assertNull(scene.textNode("Open the player"))

            scene.click(fixRow!!.boundsInRoot.center)
            waitFor("song fix options loaded") { "getSongFixOptions" in server.endpoints() }
            repeat(4) { scene.render() }
            assertTrue(app.popups.open)
            assertTrue(app.fullPlayer)
            assertNotNull(scene.textNode(SongFixWords.PUT_BACK_TITLE))
            assertNotNull(scene.textNode(SongFixWords.ISSUE_INSTRUMENTAL))

            assertTrue(app.popups.dismiss())
            repeat(2) { scene.render() }
            assertFalse(app.popups.open)
            assertTrue("Closing dialog must not collapse FullPlayer", app.fullPlayer)
        } finally {
            scene.close()
        }
    }

    @Test
    fun fullPlayerMoreMenuOmitsFixThisSongWhenExtensionAbsent() {
        val app = app(extensions = emptyList())
        silent.play(listOf(Song("tr-1", "Wick Man", artist = "Drake")), 0, false, QueueSource.You)
        app.fullPlayer = true

        val scene = ImageComposeScene(1200, 900, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides app.popups) {
                    Box(Modifier.fillMaxSize()) {
                        FullPlayer(app, Modifier.fillMaxSize())
                        PopupLayer(app.popups, haze)
                    }
                }
            }
        }
        try {
            repeat(3) { scene.render() }
            val more = scene.descNode("More")!!
            scene.click(more.boundsInRoot.center)
            assertNull(scene.textNode(SongFixWords.MENU_ROW))
        } finally {
            scene.close()
        }
    }

    @Test
    fun nowPlayingMoreMenuUnifiesFixThisSongAndFallsBackCleanly() {
        val appWithFix = app(extensions = listOf("$SONG_FIX_EXTENSION:1", "$STREAM_VERSIONS_EXTENSION:1"))
        silent.play(listOf(Song("tr-1", "Wick Man", artist = "Drake")), 0, false, QueueSource.You)
        val sceneWithFix = ImageComposeScene(1200, 900, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides appWithFix.popups) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerBar(appWithFix, haze)
                        PopupLayer(appWithFix.popups, haze)
                    }
                }
            }
        }
        try {
            repeat(3) { sceneWithFix.render() }
            sceneWithFix.click(sceneWithFix.descNode("More")!!.boundsInRoot.center)
            assertNotNull(sceneWithFix.textNode(SongFixWords.MENU_ROW))
        } finally {
            sceneWithFix.close()
        }

        val appFallback = app(extensions = listOf("$STREAM_VERSIONS_EXTENSION:1"))
        silent.play(listOf(Song("ext-1", "Glory Box", artist = "Portishead", isExternal = true)), 0, false, QueueSource.You)
        val sceneFallback = ImageComposeScene(1200, 900, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides appFallback.popups) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerBar(appFallback, haze)
                        PopupLayer(appFallback.popups, haze)
                    }
                }
            }
        }
        try {
            repeat(3) { sceneFallback.render() }
            sceneFallback.click(sceneFallback.descNode("More")!!.boundsInRoot.center)
            assertNotNull(sceneFallback.textNode(StreamVersionWords.MENU_ROW))
            assertNull(sceneFallback.textNode(SongFixWords.MENU_ROW))
        } finally {
            sceneFallback.close()
            appFallback.beforeQuit()
        }

        silent.play(listOf(Song("file:/tmp/local.flac", "Local File")), 0, false, QueueSource.You)
        val sceneLocal = ImageComposeScene(1200, 900, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides appWithFix.popups) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerBar(appWithFix, haze)
                        PopupLayer(appWithFix.popups, haze)
                    }
                }
            }
        }
        try {
            repeat(3) { sceneLocal.render() }
            sceneLocal.click(sceneLocal.descNode("More")!!.boundsInRoot.center)
            assertNull(sceneLocal.textNode(SongFixWords.MENU_ROW))
            assertNull(sceneLocal.textNode(StreamVersionWords.MENU_ROW))
        } finally {
            sceneLocal.close()
            appWithFix.beforeQuit()
        }
    }

    @Test
    fun infoPanelShowsFixThisSongForBothPlayingAndInspectedSongsAndHidesForLocalFiles() {
        val app = app(extensions = listOf("$SONG_FIX_EXTENSION:1"))
        val playingOwned = Song("tr-1", "Wick Man", artist = "Drake")
        val inspectedOwned = Song("tr-2", "Another Song", artist = "Artist")
        val inspectedOutside = Song("ext-1", "Glory Box", artist = "Portishead", isExternal = true)
        val inspectedLocal = Song("${LOCAL_PREFIX}C:/Music/local.flac", "Local Copy")

        silent.play(listOf(playingOwned), 0, false, QueueSource.You)
        val scene = ImageComposeScene(480, 800, Density(1f)) {
            val haze = rememberHazeState()
            ProvideWindowLook(reduceMotion = true) {
                CompositionLocalProvider(LocalPopups provides app.popups) {
                    Box(Modifier.fillMaxSize()) {
                        InfoPanel(app, Modifier.fillMaxSize())
                        PopupLayer(app.popups, haze)
                    }
                }
            }
        }
        try {
            app.infoSong = null
            repeat(3) { scene.render() }
            assertNotNull("picked == null owned", scene.textNode(SongFixWords.MENU_ROW))

            app.infoSong = inspectedOwned
            repeat(3) { scene.render() }
            assertNotNull("picked != null owned", scene.textNode(SongFixWords.MENU_ROW))

            app.infoSong = inspectedOutside
            repeat(3) { scene.render() }
            assertNotNull("picked != null outside", scene.textNode(SongFixWords.MENU_ROW))

            app.infoSong = inspectedLocal
            repeat(3) { scene.render() }
            assertNull("picked != null local file", scene.textNode(SongFixWords.MENU_ROW))
        } finally {
            scene.close()
        }
    }

    @Test
    fun infoPanelGatesFixThisSongOnExtension() {
        val app = app(extensions = emptyList())
        silent.play(listOf(Song("tr-1", "Wick Man", artist = "Drake")), 0, false, QueueSource.You)
        val scene = ImageComposeScene(480, 800, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                InfoPanel(app, Modifier.fillMaxSize())
            }
        }
        try {
            repeat(3) { scene.render() }
            assertNull(scene.textNode(SongFixWords.MENU_ROW))
        } finally {
            scene.close()
        }
    }

    @Test
    fun adminLibraryActionsStrictlyGateOnOctoManageAndAdminRole() {
        assertFalse(isOctoLibraryAdmin(supportsManage = false, familyRole = FamilyRole.Owner, healthActions = LibraryActions(admin = true, adminKnown = true), userAdminRole = true))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Owner, healthActions = null, userAdminRole = false))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.CoAdmin, healthActions = null, userAdminRole = false))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.CoAdmin, healthActions = LibraryActions(admin = true, adminKnown = true), userAdminRole = true))
        assertTrue(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Owner, healthActions = null, userAdminRole = true))
        assertTrue(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Unmanaged, healthActions = null, userAdminRole = true))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Member, healthActions = LibraryActions(admin = true, adminKnown = true), userAdminRole = true))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Listener, healthActions = null, userAdminRole = true))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = FamilyRole.Kid, healthActions = null, userAdminRole = true))
        assertTrue(isOctoLibraryAdmin(supportsManage = true, familyRole = null, healthActions = null, userAdminRole = true))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = null, healthActions = LibraryActions(admin = true, adminKnown = true), userAdminRole = false))
        assertTrue(isOctoLibraryAdmin(supportsManage = true, familyRole = null, healthActions = LibraryActions(admin = true, adminKnown = true), userAdminRole = null))
        assertFalse(isOctoLibraryAdmin(supportsManage = true, familyRole = null, healthActions = LibraryActions(admin = false, adminKnown = false), userAdminRole = null))

        val adminApp = app(extensions = listOf("$SONG_FIX_EXTENSION:1", "$OCTO_MANAGE_EXTENSION:1"), adminRole = true)
        val owned = Song("tr-1", "Wick Man", artist = "Drake")
        val outside = Song("ext-1", "Glory Box", artist = "Portishead", isExternal = true)
        silent.play(listOf(owned), 0, false, QueueSource.You)

        val adminScene = ImageComposeScene(480, 900, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                InfoPanel(adminApp, Modifier.fillMaxSize())
            }
        }
        try {
            repeat(3) { adminScene.render() }
            assertNotNull(adminScene.textNode(ADMIN_ACTION_EDIT_TAGS))
            assertNotNull(adminScene.textNode(ADMIN_ACTION_FIX_COVER))
            assertNotNull(adminScene.textNode(ADMIN_ACTION_MOVE_TO_TRASH))

            adminApp.infoSong = outside
            repeat(3) { adminScene.render() }
            assertNull(adminScene.textNode(ADMIN_ACTION_EDIT_TAGS))
            assertNull(adminScene.textNode(ADMIN_ACTION_FIX_COVER))
            assertNull(adminScene.textNode(ADMIN_ACTION_MOVE_TO_TRASH))
        } finally {
            adminScene.close()
            adminApp.beforeQuit()
        }

        val nonAdminApp = app(extensions = listOf("$SONG_FIX_EXTENSION:1", "$OCTO_MANAGE_EXTENSION:1"), adminRole = false)
        val nonAdminScene = ImageComposeScene(480, 900, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                InfoPanel(nonAdminApp, Modifier.fillMaxSize())
            }
        }
        try {
            repeat(3) { nonAdminScene.render() }
            assertNull(nonAdminScene.textNode(ADMIN_ACTION_EDIT_TAGS))
            assertNull(nonAdminScene.textNode(ADMIN_ACTION_FIX_COVER))
            assertNull(nonAdminScene.textNode(ADMIN_ACTION_MOVE_TO_TRASH))
        } finally {
            nonAdminScene.close()
            nonAdminApp.beforeQuit()
        }

        val navidromeApp = app(extensions = emptyList(), adminRole = true)
        val navidromeScene = ImageComposeScene(480, 900, Density(1f)) {
            ProvideWindowLook(reduceMotion = true) {
                InfoPanel(navidromeApp, Modifier.fillMaxSize())
            }
        }
        try {
            repeat(3) { navidromeScene.render() }
            assertNull(navidromeScene.textNode(ADMIN_ACTION_EDIT_TAGS))
            assertNull(navidromeScene.textNode(ADMIN_ACTION_FIX_COVER))
            assertNull(navidromeScene.textNode(ADMIN_ACTION_MOVE_TO_TRASH))
        } finally {
            navidromeScene.close()
            navidromeApp.beforeQuit()
        }

        val menuGroups = songMenuActions(
            count = 1,
            place = SongPlace.Library,
            canFix = true,
            canEditTags = true,
            canFixCover = true,
            canMoveToTrash = true,
            canDelete = true,
        )
        val flat = menuGroups.flatten()
        assertTrue(SongAction.FixSong in flat)
        assertTrue(SongAction.EditTags in flat)
        assertTrue(SongAction.FixCoverArt in flat)
        assertTrue(SongAction.MoveToTrash in flat)
        assertFalse(SongAction.DeleteFromDisk in flat)

        val outsideMenu = songMenuActions(
            count = 1,
            place = SongPlace.Library,
            outside = true,
            canFix = true,
            canEditTags = true,
            canFixCover = true,
            canMoveToTrash = true,
        ).flatten()
        assertTrue(SongAction.FixSong in outsideMenu)
        assertFalse(SongAction.EditTags in outsideMenu)
        assertFalse(SongAction.FixCoverArt in outsideMenu)
        assertFalse(SongAction.MoveToTrash in outsideMenu)
    }

    @Test
    fun tagDraftAndDiffCoverAllEightEditableTagFields() {
        val song = Song(
            id = "tr-1",
            title = "Wick Man",
            artist = "Drake",
            album = "For All The Dogs",
            albumArtists = listOf(ArtistRef("a-1", "Drake")),
            genre = "Hip-Hop",
            year = 2023,
            track = 12,
            discNumber = 1,
        )
        val initial = tagDraftOf(song)
        assertEquals(
            TagDraft(
                title = "Wick Man",
                artist = "Drake",
                album = "For All The Dogs",
                albumArtist = "Drake",
                genre = "Hip-Hop",
                year = "2023",
                track = "12",
                disc = "1",
            ),
            initial,
        )
        assertTrue(computeTagEdits(initial, initial).isEmpty())

        val edited = initial.copy(
            title = "Wick Man (Explicit)",
            artist = "Drake ",
            album = "Scary Hours 3",
            albumArtist = "Drake & Co",
            genre = "Rap",
            year = "2024",
            track = "3",
            disc = "2",
        )
        assertEquals(
            mapOf(
                SongTag.TITLE to "Wick Man (Explicit)",
                SongTag.ALBUM to "Scary Hours 3",
                SongTag.ALBUM_ARTIST to "Drake & Co",
                SongTag.GENRE to "Rap",
                SongTag.YEAR to "2024",
                SongTag.TRACK to "3",
                SongTag.DISC to "2",
            ),
            computeTagEdits(initial, edited),
        )
    }

    @Test
    fun downloadsModelFollowAttachesToExistingSearchWithoutStartingDuplicateFindSongs() = runBlocking {
        server.answer(
            "getFoundSongs",
            """"foundSongs":{"id":"srch-77","state":"done","song":{"title":"Wick Man","artist":"Drake","libraryId":"tr-1"},"candidate":[{"source":"Soulseek","peer":"p1","format":"flac","index":0,"id":"c-1"}]}""",
            type = "octo",
        )
        val model = DownloadsModel(server.client(), scope)
        try {
            model.open = true
            model.follow(songId = "tr-1", title = "Wick Man", searchId = "srch-77")
            waitFor("found search attached") { model.found.value?.id == "srch-77" }
            assertEquals(DrawerView.Find("tr-1", "Wick Man"), model.view)
            assertFalse("findSongs must not be called on follow()", "findSongs" in server.endpoints())
            val readCall = server.calls.first { it.url.pathSegments.last() == "getFoundSongs" }
            assertEquals("srch-77", readCall.url.queryParameter("search"))
        } finally {
            model.close()
        }
    }

    @Test
    fun lyricsSongCapturesExplicitNonPlayingTarget() {
        val song = Song("tr-9", "Deep Cut", artist = "Artist", album = "Album", duration = 215)
        val target = LyricsSong.of(song)
        assertEquals("tr-9", target.id)
        assertEquals("Deep Cut", target.title)
        assertEquals("Artist", target.artist)
        assertEquals("Album", target.album)
        assertEquals(215, target.duration)
        assertEquals(song, target.song)
    }
}

package app.winters.octo.ui

import androidx.compose.ui.unit.dp
import app.winters.octo.playback.ServerDurationCache
import app.winters.octo.player.currentSongListIndex
import app.winters.octo.ui.common.DownloadsPillClearance
import app.winters.octo.ui.common.feedbackBottomPaddingDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Automated UX & craft guardrails for Android (Check #23).
class UxGuardrailsTest {
    private fun source(path: String): String =
        File("src/main/java/app/winters/octo/$path").readText().replace("\r\n", "\n")

    private val root = File("src/main/java/app/winters/octo")

    private val sources: Map<String, String> by lazy {
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText().replace("\r\n", "\n") }
    }

    private fun count(text: String, needle: String): Int = text.split(needle).size - 1

    // Each file that holds `needle`, with how many times.
    private fun sitesOf(needle: String): Map<String, Int> =
        sources.mapValues { (_, text) -> count(text, needle) }.filterValues { it > 0 }

    @Test
    fun feedbackHostUsesNonFocusablePopupAndClearsDownloadsPillAndPlayer() {
        val feedback = source("ui/common/Feedback.kt")
        assertTrue("FeedbackHost must use Popup( to render above GlassPopup windows", feedback.contains("Popup("))
        assertTrue("FeedbackHost Popup must be non-focusable pass-through", feedback.contains("focusable = false"))

        val base = feedbackBottomPaddingDp(navBarBottom = 24.dp, downloadsVisible = false, playerOpen = false)
        val withDownloads = feedbackBottomPaddingDp(navBarBottom = 24.dp, downloadsVisible = true, playerOpen = false)
        assertEquals(base + DownloadsPillClearance, withDownloads)

        val overPlayer = feedbackBottomPaddingDp(navBarBottom = 24.dp, downloadsVisible = false, playerOpen = true)
        assertTrue("Feedback over PlayerOverlay must sit well above the nav bar", overPlayer >= 100.dp)
    }

    @Test
    fun downloadsLongPressOpensSongMenuInsteadOfDeleting() {
        val screen = source("ui/offline/DownloadsScreen.kt")
        val longClickIdx = screen.indexOf("onLongClick = {")
        assertTrue("DownloadsScreen must handle onLongClick", longClickIdx > 0)
        val longClickSnippet = screen.substring(longClickIdx, (longClickIdx + 220).coerceAtMost(screen.length))
        assertFalse("onLongClick must never call onRemove() directly", longClickSnippet.contains("onRemove("))
        assertTrue("DownloadsScreen must open LocalSongMenu on long press", screen.contains("songMenu.open(row.trackId)"))
    }

    @Test
    fun queueSheetJumpToPlayingAccountsForPastHeadSize() {
        assertEquals(52, currentSongListIndex(pastHeadSize = 40, playedSize = 12))
        assertEquals(7, currentSongListIndex(pastHeadSize = 0, playedSize = 7))
        assertEquals(0, currentSongListIndex(pastHeadSize = 0, playedSize = 0))
    }

    @Test
    fun searchViewModelDoesNotTriggerRedundantPreFetchLocalRequery() {
        val vm = source("ui/search/SearchViewModel.kt")
        val delayIdx = vm.indexOf("delay(DISCOVER_AFTER_MS)")
        val searchIdx = vm.indexOf("discovery.search(q)")
        assertTrue("Expected discover delay and search call", delayIdx > 0 && searchIdx > delayIdx)
        val between = vm.substring(delayIdx, searchIdx)
        assertFalse("Must not bump rounds before discovery.search(q)", between.contains("rounds.update"))
    }

    @Test
    fun serverDurationCacheStoresAndEvictsInMemoryWithoutDisk() {
        val cache = ServerDurationCache(maxEntries = 2)
        cache.put("src|a", 215_000L)
        cache.put("src|b", 180_000L)
        cache.put("src|bad", 0L)
        assertNull(cache.get("src|bad"))
        assertEquals(215_000L, cache.get("src|a")) // marks "src|a" recently used
        cache.put("src|c", 240_000L) // evicts "src|b"
        assertEquals(215_000L, cache.get("src|a"))
        assertNull(cache.get("src|b"))
        assertEquals(240_000L, cache.get("src|c"))
    }

    @Test
    fun onlyTheDispatcherMakesTheDownloadToken() {
        assertEquals(mapOf("discovery/OutsideMode.kt" to 1), sitesOf(": OutsideDownloadOk()"))
        assertEquals(mapOf("discovery/OutsideMode.kt" to 1), sitesOf("downloads.requestResult("))
    }

    @Test
    fun everyAddOfASongFoundOnlineGoesThroughTheDispatcher() {
        assertEquals(
            mapOf(
                "playback/OctoPlaybackService.kt" to 1,
                "player/LivePlayerViewModel.kt" to 1,
                "ui/album/AlbumScreen.kt" to 2,
                "ui/common/AddToLibraryButton.kt" to 1,
                "ui/imports/ImportScreen.kt" to 1,
                "ui/menu/SongMenu.kt" to 1,
            ),
            sitesOf(".addOutside("),
        )
        assertEquals(mapOf("ui/common/AlbumAddButton.kt" to 1), sitesOf(".startOutsideAlbum("))
        assertEquals(mapOf("ui/online/OnlineAlbumScreen.kt" to 1), sitesOf(".addOutsideAlbum("))
    }

    @Test
    fun libraryOnlyChoiceIsReadOnlyByItsSetting() {
        val sites = sitesOf("libraryOnlyChoice")
        assertEquals(setOf("player/PlayerSettings.kt", "ui/settings/LibraryPage.kt"), sites.keys)
        assertEquals(1, sites["ui/settings/LibraryPage.kt"])
    }

    @Test
    fun songsFoundOnlineAreCachedOnlyWhileTheServerSavesThem() {
        assertEquals(1, count(source("playback/Streams.kt"), "keeping = ::keepsCopy"))
        assertEquals(1, count(source("playback/Streams.kt"), "cachesFoundSongs(sessions.outsideMusic.value)"))
        assertEquals(1, count(source("offline/Prefetcher.kt"), "cachesFoundSongs(sessions.outsideMusic.value)"))
    }

    @Test
    fun theServersExtensionsAreReadWithRetryKeptAndReadAgainOnReturn() {
        val sessions = source("data/SessionRepository.kt")
        assertEquals(0, count(sessions, ".extensions()"))
        assertEquals(3, count(sessions, ".extensionsWithRetry()"))
        assertEquals(3, count(sessions, "keepExtensions("))
        assertEquals(1, count(source("data/ConnectionCheck.kt"), ".extensionsWithRetry()"))
        assertEquals(1, count(source("MainActivity.kt"), "sessions.refreshExtensions()"))
    }

    @Test
    fun theSongMenuFollowsTheAddAndTheServer() {
        val popup = source("ui/menu/SongMenuPopup.kt")
        assertEquals(1, count(popup, "outsideAdd = outsideActions.add"))
        assertEquals(1, count(popup, "savesOutside = outsideMusic.savesOutside"))
        assertEquals(1, count(popup, "vm.family.outside.collectAsStateWithLifecycle()"))
        assertEquals(0, count(popup, "vm.family.outside.offersRequest") + count(popup, "vm.family.outside.addLabel"))
    }
}

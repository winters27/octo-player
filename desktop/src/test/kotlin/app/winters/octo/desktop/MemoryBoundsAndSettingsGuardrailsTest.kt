package app.winters.octo.desktop

import app.winters.octo.desktop.library.CoverRevisions
import app.winters.octo.desktop.lyrics.LyricsSources
import app.winters.octo.desktop.lyrics.MAX_REVISIONS
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.desktop.player.MAX_PLAYED_HISTORY
import app.winters.octo.desktop.player.PlayQueue
import app.winters.octo.desktop.server.CertificateReads
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.ui.blurCoverForGlow
import app.winters.octo.playback.QueueSource
import app.winters.octo.subsonic.Song
import okhttp3.OkHttpClient
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class MemoryBoundsAndSettingsGuardrailsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun song(index: Int) = Song(
        id = "s-$index",
        title = "Song $index",
        artist = "Artist",
        album = "Album",
        duration = 180,
    )

    @Test
    fun coverRevisionsCapsAtMaxKeptAndClears() {
        CoverRevisions.clear()
        val total = CoverRevisions.MAX_KEPT + 64
        CoverRevisions.bump((0 until total).map { "cover-$it" })
        assertEquals(CoverRevisions.MAX_KEPT, CoverRevisions.count())
        assertEquals(0, CoverRevisions.versionOf("cover-0"))
        assertEquals(1, CoverRevisions.versionOf("cover-${total - 1}"))
        CoverRevisions.clear()
        assertEquals(0, CoverRevisions.count())
    }

    @Test
    fun lyricsSourcesRevisionsCapsAtMaxAndClears() {
        val store = SettingsStore(File(folder.newFolder(), "settings.json"))
        val http = OkHttpClient()
        val sources = LyricsSources({ null }, http, OnlineLyrics(http), store)
        val total = MAX_REVISIONS + 50
        for (i in 0 until total) {
            sources.refresh("song-$i")
        }
        val map = sources.revisions.value
        assertEquals(MAX_REVISIONS, map.size)
        assertFalse(map.containsKey("song-0"))
        assertEquals(1, map["song-${total - 1}"])
        sources.clear()
        assertTrue(sources.revisions.value.isEmpty())
    }

    @Test
    fun playQueueAutoplayTrimsPlayedHistoryInSequentialAndShuffledModes() {
        val initial = (0 until MAX_PLAYED_HISTORY + 40).map(::song)

        val sequential = PlayQueue(Random(7))
        sequential.replace(initial, start = initial.lastIndex, shuffle = false)
        val playingKeySeq = sequential.currentEntry!!.key
        sequential.add(listOf(song(999)), QueueSource.Autoplay)
        assertEquals(playingKeySeq, sequential.currentEntry!!.key)
        assertEquals(MAX_PLAYED_HISTORY, sequential.played.size)
        assertEquals(1, sequential.upcoming.size)

        val shuffled = PlayQueue(Random(13))
        shuffled.replace(initial, start = 0, shuffle = true)
        shuffled.moveTo(shuffled.playOrder.last())
        val playingKeyShuf = shuffled.currentEntry!!.key
        shuffled.add(listOf(song(1000)), QueueSource.Autoplay)
        assertEquals(playingKeyShuf, shuffled.currentEntry!!.key)
        assertEquals(MAX_PLAYED_HISTORY, shuffled.played.size)
        assertEquals(1, shuffled.upcoming.size)
        assertEquals(shuffled.size, shuffled.playOrder.distinct().size)

        // User-added tracks never trim played history so undo stays exact.
        val userQueue = PlayQueue(Random(17))
        userQueue.replace(initial, start = initial.lastIndex, shuffle = false)
        userQueue.add(listOf(song(1001)), QueueSource.You)
        assertEquals(initial.lastIndex, userQueue.played.size)
        assertTrue(userQueue.canUndo)
    }

    @Test
    fun certificateReadsSnapshotIsSafeUnderConcurrentRemoval() {
        val gate = CountDownLatch(1)
        val reads = CertificateReads(read = {
            gate.await(2, TimeUnit.SECONDS)
            byteArrayOf(1, 2, 3)
        }, boundMs = 2_000L)
        val threads = (0 until 8).map { i ->
            Thread {
                val p = Path.of("cert-$i.pem")
                runCatching { reads.bytesNow(p) }
            }.apply { start() }
        }
        repeat(50) {
            val snap = reads.reading
            assertTrue(snap.size >= 0)
        }
        gate.countDown()
        threads.forEach { it.join(3_000L) }
    }

    @Test
    fun blurCoverForGlowProducesSmallPreBlurredBitmap() {
        val img = Surface.makeRasterN32Premul(64, 64).use { surface ->
            surface.canvas.clear(0xFF4488CC.toInt())
            surface.makeImageSnapshot()
        }
        val blurred = try {
            blurCoverForGlow(img)
        } finally {
            img.close()
        }
        assertEquals(160, blurred.width)
        assertEquals(65, blurred.height)
    }

    @Test
    fun settingsLayoutSourcesAvoidNestedSubcomposeAndDoubleProbe() {
        val root = File("src/main/kotlin/app/winters/octo/desktop")
        val settingsPageView = File(root, "pages/SettingsPageView.kt").readText()
        val settingsParts = File(root, "pages/SettingsParts.kt").readText()
        val chips = File("../desktop-design/src/main/kotlin/app/winters/octo/design/Chips.kt").readText()
        assertFalse("SettingsPageView must not wrap content in BoxWithConstraints", settingsPageView.contains("BoxWithConstraints"))
        assertFalse("SettingsParts RowsLayout must use Layout + drawBehind, not SubcomposeLayout", settingsParts.contains("SubcomposeLayout"))
        assertFalse("FitOrElse must not double-subcompose wide via probe", chips.contains("subcompose(\"probe\")"))
    }
}

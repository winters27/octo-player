package app.winters.octo.playback

import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.listening.timed
import app.winters.octo.offline.BypassCacheTracker
import app.winters.octo.offline.DownloadBook
import app.winters.octo.offline.DownloadStatus
import app.winters.octo.offline.SongCopies
import app.winters.octo.offline.downloadRefFor
import app.winters.octo.offline.downloadRow
import app.winters.octo.offline.invalidateDownloadRow
import app.winters.octo.offline.normalizeDownloadPath
import app.winters.octo.player.dropStreamVersionsNow
import app.winters.octo.songfix.SONG_FIX_EXTENSION_V1
import app.winters.octo.songfix.STREAM_VERSIONS_EXTENSION_V1
import app.winters.octo.subsonic.OCTO_PLAYBACK_REPORT
import app.winters.octo.subsonic.StreamVersionChange
import app.winters.octo.subsonic.StreamVersionChanges
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.versions.StreamVersionCursor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OctoPlaybackReloadTest {
    private class FakeCopies : SongCopies {
        val fenced = mutableListOf<String>()
        val dropped = mutableListOf<String>()

        override fun fence(song: String) {
            fenced += song
        }

        override fun dropSong(song: String) {
            fence(song)
            dropped += song
        }

        override fun dropSongs(songs: Collection<String>) {
            songs.sorted().forEach(::dropSong)
        }

        override fun videoSongs(sourceId: String): List<String> = emptyList()
    }

    private class FakeFeedPort : FeedPort {
        override val signedIn = MutableStateFlow<String?>("server:a")
        var source: String? = "server:a"
        var answer: suspend () -> StreamVersionChanges = { StreamVersionChanges("e1", 1, true) }
        val cursors = HashMap<String, StreamVersionCursor>()

        override fun server(): String? = source

        override suspend fun changes(sourceId: String, epoch: String?, since: Long?): StreamVersionChanges = answer()

        override fun cursor(sourceId: String): StreamVersionCursor? = cursors[sourceId]

        override fun keep(sourceId: String, cursor: StreamVersionCursor) {
            cursors[sourceId] = cursor
        }
    }

    private class FakeDropper : VersionDropper {
        val dropped = mutableListOf<Pair<String, Set<String>>>()
        val droppedNowFlags = mutableListOf<Boolean>()
        val all = mutableListOf<String>()

        override suspend fun drop(sourceId: String, ids: Collection<String>, now: Boolean) {
            dropped += sourceId to ids.toSet()
            droppedNowFlags += now
        }

        override suspend fun dropOutside(sourceId: String) {
            all += sourceId
        }
    }

    @After
    fun closeRigs() = PlayerRig.closeAll()

    @Test
    fun versionDropsResetsLibraryTrackIdTimingFencesCacheAndEmitsEvents() = runTest {
        val copies = FakeCopies()
        val timings = mutableListOf<String>()
        val events = mutableListOf<DroppedVersions>()
        val drops = VersionDrops(
            saved = copies,
            finds = { emptyList() },
            resetTiming = { timings += it },
            movedTimings = { emptySet() },
            io = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
            libraryIds = { sourceId, serverId ->
                if (sourceId == "server:a" && serverId == "s1") listOf("track:lib-1", "track:lib-1") else emptyList()
            },
        )
        backgroundScope.launch { drops.events.collect { events += it } }
        runCurrent()

        drops.nowPlaying(setOf("server:a|s1"))
        drops.drop("server:a", listOf("s1"), now = false)
        runCurrent()

        assertTrue("server:a|s1" in copies.fenced)
        assertTrue(copies.dropped.isEmpty())
        assertEquals(listOf("find:s1", "track:lib-1"), timings)
        assertEquals(listOf(DroppedVersions("server:a", setOf("s1"), now = false)), events)

        timings.clear()
        drops.drop("server:a", listOf("s1"), now = true)
        runCurrent()

        assertEquals(listOf("server:a|s1"), copies.dropped)
        assertEquals(listOf("find:s1", "track:lib-1"), timings)
        assertEquals(DroppedVersions("server:a", setOf("s1"), now = true), events.last())
    }

    @Test
    fun offlineInvalidationDeletesStaleFileResetsRowMarksBypassCacheAndBumpsCounters() = timed(30) {
        val db = openTestCatalog()
        try {
            val book = DownloadBook(db.downloadDao())
            val staleFile = File.createTempFile("octo-stale-", ".flac")
            staleFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            assertTrue(staleFile.isFile)

            book.upsert(listOf(downloadRow(trackId = "track:1", serverId = "s1", sourceId = "server:h")))
            book.finish("server:h", "s1", staleFile.absolutePath, 4L, "audio/flac", 4L)
            val doneBefore = book.doneVersion.value
            val versionBefore = book.version.value
            val cancelled = mutableListOf<String>()
            val forgotten = mutableListOf<String>()
            val tracker = BypassCacheTracker()
            val capturedPaths = mutableListOf<Pair<String, String>>()

            val invalidated = invalidateDownloadRow(
                dao = db.downloadDao(),
                book = book,
                sourceId = "server:h",
                songId = "s1",
                cancelRunning = { cancelled += it },
                forgetTries = { forgotten += it },
                onInvalidating = { activeKey, path ->
                    tracker.mark(activeKey)
                    capturedPaths += activeKey to path
                },
            )

            assertTrue(invalidated)
            assertFalse("Stale local file must be deleted", staleFile.exists())
            assertEquals(listOf("server:h|s1"), cancelled)
            assertEquals(listOf("server:h|s1"), forgotten)
            assertEquals(listOf("server:h|s1" to staleFile.absolutePath), capturedPaths)
            val firstToken = tracker.tokenOf("server:h|s1")
            assertNotNull(firstToken)
            val secondToken = tracker.mark("server:h|s1")
            assertFalse(tracker.consumeIfMatching("server:h|s1", firstToken!!))
            assertTrue(tracker.consumeIfMatching("server:h|s1", secondToken))
            assertNull(tracker.tokenOf("server:h|s1"))

            val baseRef = StreamRef("server:h", "s1", "audio/flac", 900, size = 12_345L)
            val bypassRef = downloadRefFor(baseRef, StreamRequest(null), bypassCache = true)
            assertNull(bypassRef.size)
            assertEquals(StreamRequest(null), bypassRef.pinned)
            val cachedRef = downloadRefFor(baseRef, StreamRequest(null), bypassCache = false)
            assertEquals(12_345L, cachedRef.size)

            val row = db.downloadDao().get("server:h", "s1")!!
            assertEquals(DownloadStatus.Queued, row.state)
            assertEquals("", row.path)
            assertEquals(0L, row.sizeBytes)
            assertNull(row.fileSize)
            assertEquals(doneBefore + 1L, book.doneVersion.value)
            assertEquals(versionBefore + 1L, book.version.value)

            assertFalse(invalidateDownloadRow(db.downloadDao(), book, "server:h", "missing"))
        } finally {
            db.close()
        }
    }

    @Test
    fun directDownloadChainBypassesCacheAndRefreshSongRunsBeforeInvalidate() = runTest {
        val freshBytes = byteArrayOf(9, 8, 7, 6, 5)
        var upstreamOpens = 0
        var cacheLookups = 0
        val upstream = DataSource.Factory {
            upstreamOpens++
            ByteArrayDataSource(freshBytes)
        }
        val direct = downloadChain(upstream, { it.scheme == STREAM_SCHEME }, null) {
            cacheLookups++
            null
        }.createDataSource()
        val buf = ByteArray(freshBytes.size)
        try {
            direct.open(DataSpec(streamUri(StreamRef("server:h", "s1", "audio/flac", 900, size = null)).toUri()))
            val read = direct.read(buf, 0, buf.size)
            assertEquals(freshBytes.size, read)
        } finally {
            direct.close()
        }
        assertArrayEquals(freshBytes, buf)
        assertEquals(1, upstreamOpens)
        assertEquals(1, cacheLookups)

        val steps = mutableListOf<String>()
        runSongFixReloadSteps(
            drop = { steps += "drop" },
            refreshSong = { steps += "refreshSong" },
            invalidateDownload = { steps += "invalidateAndRefetch" },
            reloadPlayback = { steps += "reloadPlayback" },
        )
        assertEquals(listOf("drop", "refreshSong", "invalidateAndRefetch", "reloadPlayback"), steps)
    }

    @Test
    fun queueRewritesScopeFileUrisStrictlyToOwnedServerDownloads() {
        val serverAPath = "/data/user/0/app.winters.octo/files/Octo/serverA-s1.flac"
        val serverBPath = "/data/user/0/app.winters.octo/files/Octo/serverB-s1.flac"
        val phonePath = "/storage/emulated/0/Music/SharedTrack.flac"

        val serverAOfflineByPath = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file://$serverAPath")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Old Title").setDurationMs(180_000L).build())
            .build()
            .withEntry("q:1")
        val serverAOfflineByExtras = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file:///data/user/0/app.winters.octo/files/Octo/serverA-extra.flac")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Old Title")
                    .setDurationMs(180_000L)
                    .setExtras(
                        Bundle().apply {
                            putString(EXTRA_DOWNLOAD_SOURCE_ID, "server:a")
                            putString(EXTRA_DOWNLOAD_SERVER_ID, "s1")
                        },
                    )
                    .build(),
            )
            .build()
            .withEntry("q:2")
        val serverAStream = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri(streamUri(StreamRef("server:a", "s1", "audio/flac", 900, pinned = StreamRequest(192), size = 12_345L, entry = "q:3")))
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Old Title").setDurationMs(180_000L).build())
            .build()
            .withEntry("q:3")
        val serverBOfflineWithExtras = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file://$serverBPath")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Server B Copy")
                    .setExtras(
                        Bundle().apply {
                            putString(EXTRA_DOWNLOAD_SOURCE_ID, "server:b")
                            putString(EXTRA_DOWNLOAD_SERVER_ID, "s1")
                        },
                    )
                    .build(),
            )
            .build()
            .withEntry("q:4")
        val serverBOfflineWithoutExtras = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file://$serverBPath")
            .build()
            .withEntry("q:5")
        val localPhoneFile = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file://$phonePath")
            .build()
            .withEntry("q:6")
        val localPhoneContent = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("content://media/external/audio/media/7")
            .build()
            .withEntry("q:7")
        val serverBStream = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri(streamUri(StreamRef("server:b", "s1", "audio/flac", 900, size = 9_999L, entry = "q:8")))
            .build()
            .withEntry("q:8")

        val freshTrack = TrackEntity(
            id = "track:1",
            sourceId = "server:a",
            nativeId = "s1",
            title = "Fresh Title",
            searchKey = "fresh title",
            sortKey = "fresh title",
            artist = "Fresh Artist",
            artistId = "ar:1",
            album = "Fresh Album",
            albumId = "al:1",
            trackNo = 1,
            discNo = 1,
            year = 2026,
            durationMs = 215_000L,
            addedAt = 1L,
            mimeType = "audio/flac",
            sizeBytes = 25_000_000L,
            artwork = "art-new",
            uri = null,
            onPhone = false,
        )

        val ownedPaths = mapOf(normalizeDownloadPath(serverAPath) to "s1")
        val rewrites = planQueueRewrites(
            items = listOf(
                serverAOfflineByPath,
                serverAOfflineByExtras,
                serverAStream,
                serverBOfflineWithExtras,
                serverBOfflineWithoutExtras,
                localPhoneFile,
                localPhoneContent,
                serverBStream,
            ),
            sourceId = "server:a",
            songIds = setOf("s1"),
            ownedDownloadPaths = ownedPaths,
            freshTracks = mapOf("track:1" to freshTrack),
        )

        assertEquals(listOf(0, 1, 2), rewrites.map { it.index })
        assertEquals(listOf("q:1", "q:2", "q:3"), rewrites.map { it.entryId })
        rewrites.forEach { plan ->
            assertTrue(plan.uriChanged)
            val parsed = parseStreamUri(plan.item.localConfiguration!!.uri.toString())
            assertNotNull(parsed)
            assertEquals("server:a", parsed!!.sourceId)
            assertEquals("s1", parsed.serverId)
            assertNull(parsed.size)
            assertNull(parsed.pinned)
            assertEquals(plan.entryId, parsed.entry)
            assertEquals("Fresh Title", plan.item.mediaMetadata.title?.toString())
            assertEquals(215_000L, plan.item.mediaMetadata.durationMs)
            assertNull(plan.item.mediaMetadata.extra(EXTRA_DOWNLOAD_SOURCE_ID))
            assertNull(plan.item.mediaMetadata.extra(EXTRA_DOWNLOAD_SERVER_ID))
        }

        assertTrue(matchesFixedSong(serverAOfflineByPath, "server:a", "s1", ownedPaths))
        assertTrue(matchesFixedSong(serverAOfflineByExtras, "server:a", "s1", ownedPaths))
        assertTrue(matchesFixedSong(serverAStream, "server:a", "s1", ownedPaths))
        assertFalse(matchesFixedSong(serverBOfflineWithExtras, "server:a", "s1", ownedPaths))
        assertFalse(matchesFixedSong(serverBOfflineWithoutExtras, "server:a", "s1", ownedPaths))
        assertFalse(matchesFixedSong(localPhoneFile, "server:a", "s1", ownedPaths))
        assertFalse(matchesFixedSong(localPhoneContent, "server:a", "s1", ownedPaths))
        assertFalse(matchesFixedSong(serverBStream, "server:a", "s1", ownedPaths))

        val outsideItem = MediaItem.Builder()
            .setMediaId("find:ext-9")
            .setUri(streamUri(StreamRef("server:a", "ext-9", "audio/webm", 128, size = 4_000L, entry = "q:9", find = true)))
            .build()
            .withEntry("q:9")
        val dropAllPlans = planOutsideDropAllRewrites(listOf(serverAStream, outsideItem, localPhoneContent), "server:a")
        assertEquals(listOf(1), dropAllPlans.map { it.index })
        val outsideParsed = parseStreamUri(dropAllPlans.single().item.localConfiguration!!.uri.toString())!!
        assertNull(outsideParsed.size)
        assertTrue(outsideParsed.find)
    }

    @Test
    fun dropAllAndReloadModeNoneRewriteNonCurrentItemsOnly() = runTest {
        val currentOutside = MediaItem.Builder()
            .setMediaId("find:ext-1")
            .setUri(streamUri(StreamRef("server:a", "ext-1", "audio/webm", 128, size = 3_000L, entry = "q:0", find = true)))
            .build()
            .withEntry("q:0")
        val upcomingOutside = MediaItem.Builder()
            .setMediaId("find:ext-2")
            .setUri(streamUri(StreamRef("server:a", "ext-2", "audio/webm", 128, size = 4_000L, entry = "q:1", find = true)))
            .build()
            .withEntry("q:1")
        val dropAllApplied = mutableListOf<List<QueueRewritePlan>>()
        var dropAllReloads = 0
        var dropAllDrops = 0

        executeFeedDrop(
            event = DroppedVersions(sourceId = "server:a", ids = null, now = false),
            refreshSong = { fail("dropAll must not call refreshSong") },
            invalidateDownload = { _, _ -> fail("dropAll must not call invalidateDownload") },
            loadContext = { throw AssertionError("dropAll must not load context") },
            snapshotItems = { listOf(currentOutside, upcomingOutside) },
            currentIndex = { 0 },
            currentItem = { currentOutside },
            capturePlayback = { true to 15_000L },
            applyNonCurrent = { dropAllApplied += it },
            dropNow = { _, _ -> dropAllDrops++ },
            reloadCurrent = { _, _, _, _ ->
                dropAllReloads++
                true
            },
        )
        assertEquals(1, dropAllApplied.size)
        assertEquals(listOf(1), dropAllApplied.single().map { it.index })
        assertEquals(0, dropAllDrops)
        assertEquals(0, dropAllReloads)

        val currentOwned = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri(streamUri(StreamRef("server:a", "s1", "audio/flac", 900, size = 12_000L, entry = "q:cur")))
            .build()
            .withEntry("q:cur")
        val upcomingOwned = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri(streamUri(StreamRef("server:a", "s1", "audio/flac", 900, size = 12_000L, entry = "q:next")))
            .build()
            .withEntry("q:next")
        val noneModeApplied = mutableListOf<List<QueueRewritePlan>>()
        var noneModeReloads = 0

        val ok = executeSongReplaced(
            sourceId = "server:a",
            songId = "s1",
            preservePosition = false,
            reloadIfPlaying = false,
            loadContext = { emptyMap<String, TrackEntity>() to emptyMap() },
            snapshotItems = { listOf(currentOwned, upcomingOwned) },
            currentIndex = { 0 },
            currentItem = { currentOwned },
            capturePlayback = { true to 30_000L },
            applyNonCurrent = { noneModeApplied += it },
            reloadCurrent = { _, _, _, _, _ ->
                noneModeReloads++
                true
            },
        )
        assertTrue(ok)
        assertEquals(1, noneModeApplied.size)
        assertEquals(listOf(1), noneModeApplied.single().map { it.index })
        assertEquals(0, noneModeReloads)
    }

    @Test
    fun streamVersionFeedSuppressesLocalEchoWithinTtlWhileAdvancingCursor() = runTest {
        var now = 1_000L
        val port = FakeFeedPort().apply { cursors["server:a"] = StreamVersionCursor("e1", 9) }
        val dropper = FakeDropper()
        val feed = StreamVersionFeed(port, dropper, backgroundScope, nowMs = { now })

        feed.noteHandled("server:a", "s1")
        now = 5_000L
        port.answer = { StreamVersionChanges("e1", 10, true, listOf(StreamVersionChange(10, listOf("s1", "s2")))) }
        feed.refresh()

        assertEquals(StreamVersionCursor("e1", 10), port.cursors["server:a"])
        assertEquals(listOf("server:a" to setOf("s2")), dropper.dropped)

        feed.noteHandled("server:a", "s1")
        now = 8_000L
        port.answer = { StreamVersionChanges("e1", 11, true, listOf(StreamVersionChange(11, listOf("s1")))) }
        feed.refresh()

        assertEquals(StreamVersionCursor("e1", 11), port.cursors["server:a"])
        assertEquals(1, dropper.dropped.size)

        now = 9_000L
        port.answer = { StreamVersionChanges("e1", 12, true, listOf(StreamVersionChange(12, listOf("s1")))) }
        feed.refresh()

        assertEquals(StreamVersionCursor("e1", 12), port.cursors["server:a"])
        assertEquals("server:a" to setOf("s1"), dropper.dropped.last())

        feed.noteHandled("server:a", "s3")
        now += HANDLED_ECHO_TTL_MS + 1L
        port.answer = { StreamVersionChanges("e1", 13, true, listOf(StreamVersionChange(13, listOf("s3")))) }
        feed.refresh()

        assertEquals(StreamVersionCursor("e1", 13), port.cursors["server:a"])
        assertEquals("server:a" to setOf("s3"), dropper.dropped.last())
    }

    @Test
    fun siblingDeviceFeedDropCallsDropNowAndReloadsCurrentPreservingPosition() = runTest {
        val offlinePath = "/data/user/0/app.winters.octo/files/Octo/s1.flac"
        val currentOffline = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri("file://$offlinePath")
            .build()
            .withEntry("q:0")
        val upcomingStream = MediaItem.Builder()
            .setMediaId("track:1")
            .setUri(streamUri(StreamRef("server:a", "s1", "audio/flac", 900, size = 8_000L, entry = "q:1")))
            .build()
            .withEntry("q:1")
        val trace = mutableListOf<String>()
        var reloadedStartMs = -1L
        var reloadedWasPlaying = false
        var reloadedUri: String? = null

        executeFeedDrop(
            event = DroppedVersions(sourceId = "server:a", ids = setOf("s1"), now = false),
            refreshSong = { id -> trace += "refresh:$id" },
            invalidateDownload = { src, id -> trace += "invalidate:$src:$id" },
            loadContext = { emptyMap<String, TrackEntity>() to mapOf(normalizeDownloadPath(offlinePath) to "s1") },
            snapshotItems = { listOf(currentOffline, upcomingStream) },
            currentIndex = { 0 },
            currentItem = { currentOffline },
            capturePlayback = { true to 42_000L },
            applyNonCurrent = { plans -> trace += "nonCurrent:${plans.map { it.index }}" },
            dropNow = { src, ids -> trace += "dropNow:$src:$ids" },
            reloadCurrent = { entryId, startMs, wasPlaying, replacementItem ->
                trace += "reload:$entryId"
                reloadedStartMs = startMs
                reloadedWasPlaying = wasPlaying
                reloadedUri = replacementItem?.localConfiguration?.uri?.toString()
                true
            },
        )

        assertEquals(
            listOf(
                "refresh:s1",
                "invalidate:server:a:s1",
                "nonCurrent:[1]",
                "dropNow:server:a:[s1]",
                "reload:q:0",
            ),
            trace,
        )
        assertEquals(42_000L, reloadedStartMs)
        assertTrue(reloadedWasPlaying)
        val parsed = reloadedUri?.let(::parseStreamUri)
        assertNotNull(parsed)
        assertEquals("server:a", parsed!!.sourceId)
        assertEquals("s1", parsed.serverId)
        assertNull(parsed.size)
        assertEquals("q:0", parsed.entry)
    }

    @Test
    fun handleReplaceMediaItemsDetectsUriChangesAndInvalidatesPreloadedSpareDeck() {
        val newAUri = streamUri(StreamRef("server:h", "a", "audio/flac", 900, entry = "q:a"))
        val newBUri = streamUri(StreamRef("server:h", "b", "audio/flac", 900, entry = "q:b"))
        val before = listOf(ReplaceIdentity("b", "q:b", "file:///old/b.flac"))
        val sameUri = listOf(ReplaceIdentity("b", "q:b", "file:///old/b.flac"))
        val changedUri = listOf(ReplaceIdentity("b", "q:b", newBUri))
        assertTrue(wordsOnlyItems(before, sameUri))
        assertFalse(wordsOnlyItems(before, changedUri))

        val crossfade = AutomixSettings(maxOverlapMs = 1_500, smart = false)
        val rig = PlayerRig(listOf(PcmSong("a", 5_000), PcmSong("b", 2_500, sign = -1)))
        val itemA = rig.song("a").item("q:a").buildUpon().setUri(newAUri).build()
        val itemBOld = rig.song("b").item("q:b").buildUpon().setUri("file:///old/b.flac").build()
        val itemBNew = rig.song("b").item("q:b").buildUpon().setUri(newBUri).build()

        rig.player.automix = crossfade
        rig.player.setMediaItems(listOf(itemA, itemBOld))
        rig.player.prepare()
        rig.player.play()

        assertTrue(rig.runUntil(4_000) { rig.player.isPlaying && rig.decks[1].playbackState != Player.STATE_IDLE })
        assertEquals("q:a", rig.player.currentMediaItem?.entryId)
        assertEquals("file:///old/b.flac", rig.decks[1].currentMediaItem?.localConfiguration?.uri?.toString())
        val madeBefore = rig.sources.made["b"] ?: 0
        assertTrue(madeBefore >= 2)

        rig.player.replaceMediaItem(1, itemBNew)

        assertEquals("q:a", rig.player.currentMediaItem?.entryId)
        assertTrue(rig.player.playWhenReady)
        assertEquals("Spare deck must be unloaded on non-current URI replacement", Player.STATE_IDLE, rig.decks[1].playbackState)
        assertEquals("Spare deck must clear items on non-current URI replacement", 0, rig.decks[1].mediaItemCount)

        assertTrue(rig.runUntil(4_000) { rig.decks[1].playbackState != Player.STATE_IDLE })
        assertEquals(newBUri, rig.decks[1].currentMediaItem?.localConfiguration?.uri?.toString())
        assertTrue((rig.sources.made["b"] ?: 0) > madeBefore)
    }

    @Test
    fun streamsFreshenRunsForOwnedRefsAndPlayTokenEmitsForSongFixAndRestarts() {
        val opened = mutableListOf<String>()
        var refreshed = 0
        val ownedRef = StreamRef(sourceId = "server:h", serverId = "s1", mimeType = "audio/flac", bitrate = 900, entry = "q:1", find = false)
        val freshened = freshenStreamRef(
            ref = ownedRef,
            scout = false,
            restarts = { 0 },
            firstOpen = { true },
            songOf = { ref -> songKey(ref.sourceId!!, ref.serverId) },
            online = { true },
            hasSaved = { true },
            opening = { opened += it },
            refresh = { refreshed++ },
        )
        assertTrue(freshened)
        assertEquals(listOf("server:h|s1"), opened)
        assertEquals(1, refreshed)

        val (songFixToken, songFixBeats) = playStreamTokenAndBeats(
            played = true,
            scout = false,
            isOcto = false,
            extensions = setOf(SONG_FIX_EXTENSION_V1),
            ref = ownedRef,
            restarts = { 0 },
        )
        assertEquals("q:1.0", songFixToken)
        assertFalse(songFixBeats)

        val (versionsToken, _) = playStreamTokenAndBeats(
            played = true,
            scout = false,
            isOcto = false,
            extensions = setOf(STREAM_VERSIONS_EXTENSION_V1),
            ref = ownedRef,
            restarts = { 0 },
        )
        assertEquals("q:1.0", versionsToken)

        val (restartedToken, _) = playStreamTokenAndBeats(
            played = true,
            scout = false,
            isOcto = false,
            extensions = emptySet(),
            ref = ownedRef,
            restarts = { 2 },
        )
        assertEquals("q:1.2", restartedToken)

        val (unplayedToken, _) = playStreamTokenAndBeats(
            played = false,
            scout = false,
            isOcto = true,
            extensions = setOf(SONG_FIX_EXTENSION_V1),
            ref = ownedRef,
            restarts = { 1 },
        )
        assertNull(unplayedToken)
    }

    @Test
    fun reloadFreshReplacesCurrentItemAtomicallyInSingleLoadPreservingStateAndReporter() = runTest {
        val rig = PlayerRig(listOf(PcmSong("a", 5_000), PcmSong("b", 2_500, sign = -1)))
        val oldOfflineItem = rig.song("a").item("q:a").buildUpon().setUri("file:///old/a.flac").build()
        val newStreamUri = streamUri(StreamRef("srv-1", "s-a", "audio/flac", 900, entry = "q:a"))
        val newStreamItem = rig.song("a").item("q:a").buildUpon().setUri(newStreamUri).build()
        val itemB = rig.song("b").item("q:b")

        rig.player.setMediaItems(listOf(oldOfflineItem, itemB))
        rig.player.prepare()
        rig.player.play()
        assertTrue(rig.runUntil(6_000) { rig.player.currentPosition >= 1_500 })

        val madeBefore = rig.sources.made["a"] ?: 0
        var fenceState = -1
        assertTrue(
            rig.player.reloadFresh(
                entryId = "q:a",
                preservePosition = true,
                replacementItem = newStreamItem,
            ) {
                fenceState = rig.decks[0].playbackState
            },
        )
        assertEquals(Player.STATE_IDLE, fenceState)
        assertEquals("Atomic replacement inside reloadFresh must trigger exactly one load", madeBefore + 1, rig.sources.made["a"])
        assertEquals(newStreamUri, rig.player.currentMediaItem?.localConfiguration?.uri?.toString())
        assertTrue(rig.runUntil(6_000) { rig.player.isPlaying && rig.player.currentPosition >= 1_200 })

        assertTrue(rig.player.reloadFresh("q:a", preservePosition = false) {})
        assertTrue(rig.player.currentPosition < 500)
        assertTrue(rig.runUntil(6_000) { rig.player.isPlaying })

        rig.player.pause()
        assertTrue(rig.runUntil(2_000) { !rig.player.playWhenReady })
        var pausedFenceState = -1
        val refreshedStreamUri = streamUri(StreamRef("srv-1", "s-a", "audio/mpeg", 320, entry = "q:a"))
        val refreshedStreamItem = rig.song("a").item("q:a").buildUpon().setUri(refreshedStreamUri).build()
        assertTrue(
            rig.player.reloadFresh(
                entryId = "q:a",
                preservePosition = true,
                startMsOverride = 1_200L,
                wasPlayingOverride = false,
                replacementItem = refreshedStreamItem,
            ) {
                pausedFenceState = rig.decks[0].playbackState
            },
        )
        assertEquals(Player.STATE_IDLE, pausedFenceState)
        assertEquals(refreshedStreamUri, rig.player.currentMediaItem?.localConfiguration?.uri?.toString())
        rig.runFor(500)
        assertFalse("Paused reload must never auto-play", rig.player.playWhenReady)
        assertFalse("Paused reload must stay silent", rig.player.isPlaying)

        val offlineCurrent = MediaItem.Builder()
            .setMediaId("track:a")
            .setUri("file:///old/a.flac")
            .build()
            .withEntry("q:a")
        val streamItem = MediaItem.Builder()
            .setMediaId("track:a")
            .setUri(streamUri(StreamRef("srv-1", "s-a", "audio/flac", 900, entry = "q:a")))
            .build()
            .withEntry("q:a")
            .withPlayEntry()
        val otherItem = MediaItem.Builder()
            .setMediaId("track:b")
            .setUri(streamUri(StreamRef("srv-1", "s-b", "audio/flac", 900, entry = "q:b")))
            .build()
            .withEntry("q:b")
            .withPlayEntry()

        val remoteCalls = mutableListOf<Triple<Long, Boolean, String?>>()
        val reporterCalls = mutableListOf<Triple<String, Long, Boolean>>()
        val bumped = mutableListOf<String>()
        val forgottenProfiles = mutableListOf<String>()
        val remoteReloaded = reloadFreshOnPlayer(
            entryId = "q:a",
            preservePosition = true,
            currentItem = offlineCurrent,
            isRemote = true,
            localEntryId = null,
            wasPlaying = false,
            currentPositionMs = 42_000L,
            replacementItem = streamItem,
            bumpRestart = {
                bumped += it
                1
            },
            onReporterRestart = { item, startMs, playing -> reporterCalls += Triple(item.entryId!!, startMs, playing) },
            clearReopened = {},
            forgetProfile = { forgottenProfiles += it },
            whileRestarting = { block -> block() },
            reloadRemote = { startMs, playing, replacement ->
                remoteCalls += Triple(startMs, playing, replacement?.localConfiguration?.uri?.toString())
            },
            reloadLocal = { _, _, _, _, _ ->
                fail("remote reload must not call local")
                false
            },
            dropSaved = { fail("remote reload must not call local fence") },
        )
        assertTrue(remoteReloaded)
        assertEquals(listOf("q:a"), bumped)
        assertEquals(listOf(Triple("q:a", 42_000L, false)), reporterCalls)
        assertEquals(listOf("s-a"), forgottenProfiles)
        assertEquals(listOf(Triple(42_000L, false, streamItem.localConfiguration?.uri?.toString())), remoteCalls)

        val skipped = reloadFreshOnPlayer(
            entryId = "q:a",
            preservePosition = true,
            currentItem = otherItem,
            isRemote = false,
            localEntryId = "q:b",
            wasPlaying = true,
            currentPositionMs = 10_000L,
            bumpRestart = {
                fail("switched track must skip reload")
                0
            },
            onReporterRestart = { _, _, _ -> fail("switched track must skip reporter") },
            clearReopened = { fail("switched track must not clear reopened") },
            forgetProfile = { fail("switched track must not forget profile") },
            whileRestarting = {
                fail("switched track must not enter restarting")
                false
            },
            reloadRemote = { _, _, _ -> fail("switched track must not reload remote") },
            reloadLocal = { _, _, _, _, _ ->
                fail("switched track must not reload local")
                false
            },
            dropSaved = { fail("switched track must not drop") },
        )
        assertFalse(skipped)

        var pos = 0L
        var playing = false
        var restarts = 0
        var current: MediaItem? = streamItem
        val sent = mutableListOf<PlaybackReport>()
        val reporter = AndroidPlaybackReporter(
            scope = backgroundScope,
            currentItem = { current },
            positionMs = { pos },
            isPlaying = { playing },
            speed = { 1.0 },
            session = { ReportSession("srv-1", "srv-1", setOf("$OCTO_PLAYBACK_REPORT:1")) },
            fromAnotherServer = { ref, inUse -> ref.sourceId != null && ref.sourceId != inUse },
            restartCount = { restarts },
            send = { _, report ->
                sent += report
                true
            },
            nowMs = { testScheduler.currentTime },
        )
        reporter.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        advanceTimeBy(500L)
        playing = true
        pos = 25_000L
        reporter.onIsPlayingChanged(true)
        runCurrent()

        restarts = 1
        reporter.onRestart(streamItem, startMs = 25_000L, wasPlaying = true)
        runCurrent()
        assertEquals("starting", sent.last().state)
        assertEquals(25_000L, sent.last().positionMs)
        assertEquals("q:a.1", sent.last().octoPlay)

        restarts = 2
        playing = false
        reporter.onRestart(streamItem, startMs = 25_000L, wasPlaying = false)
        runCurrent()
        assertEquals("stopped", sent.last().state)
        assertFalse(sent.takeLast(1).any { it.state == "starting" || it.state == "playing" })
        reporter.release()
    }

    @Test
    fun dropStreamVersionsNowMarksHandledBeforeFeedRefreshToAvoidEcho() = runTest {
        val port = FakeFeedPort()
        val dropper = FakeDropper()
        val feed = StreamVersionFeed(port, dropper, backgroundScope)
        port.cursors["server:a"] = StreamVersionCursor("e1", 5L)
        port.answer = {
            StreamVersionChanges("e1", 6L, true, listOf(StreamVersionChange(6L, listOf("alias-1", "ext-5"))))
        }

        dropStreamVersionsNow("server:a", listOf("alias-1", "ext-5"), feed, dropper)
        assertEquals(listOf("server:a" to setOf("alias-1", "ext-5")), dropper.dropped)
        assertEquals(listOf(true), dropper.droppedNowFlags)

        feed.refresh()
        assertEquals(1, dropper.dropped.size)
        assertEquals(StreamVersionCursor("e1", 6L), port.cursors["server:a"])
    }
}

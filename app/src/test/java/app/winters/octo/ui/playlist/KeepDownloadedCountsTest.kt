package app.winters.octo.ui.playlist

import app.winters.octo.catalog.rawQuery
import app.winters.octo.offline.DownloadStatus
import app.winters.octo.offline.IN_USE
import app.winters.octo.offline.Reasons
import app.winters.octo.offline.RulesRig
import app.winters.octo.offline.keptRow
import app.winters.octo.offline.librarySong
import app.winters.octo.offline.likeAll
import app.winters.octo.offline.putKept
import app.winters.octo.offline.putLibrary
import app.winters.octo.offline.putPlaylist
import app.winters.octo.offline.putServerSongs
import app.winters.octo.offline.reasons
import app.winters.octo.offline.serverCopy
import app.winters.octo.testing.CurrentSqlite
import app.winters.octo.testing.OldSqlite
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.ui.offline.keptBy
import app.winters.octo.ui.paging.SqlValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Playlist download counts count each song once, however often the playlist
// holds it and whichever playlist downloaded it, count local files as on the
// phone, and stay index-led on SQLite 3.21 and current SQLite.
@RunWith(RobolectricTestRunner::class)
class KeepDownloadedCountsTest {
    private val db = openTestCatalog()

    @After
    fun close() = db.close()

    private suspend fun queryKeepCounts(playlistId: String): KeepCounts {
        val dao = db.listsDao()
        val sql = playlistKeepCountsSql()
        val args = listOf(SqlValue.Text(playlistId))
        return KeepCounts(
            serverOnly = dao.count(rawQuery(sql.serverOnly, args)),
            done = dao.count(rawQuery(sql.done, args)),
            total = dao.count(rawQuery(sql.total, args)),
            failed = dao.count(rawQuery(sql.failed, args)),
        )
    }

    @Test
    fun repeatedEntriesSharedDownloadsAndLocalFilesCountAsTheSongsOnThePhone() = runBlocking {
        val s1 = "$IN_USE:s1"
        val s2 = "$IN_USE:s2"
        val s3 = "$IN_USE:s3"
        val s4 = "$IN_USE:s4"
        val local = "device:local"
        db.putServerSongs(listOf(s1, s2, s3, s4))
        db.putLibrary(listOf(librarySong(local, onPhone = true)), emptyList())
        db.putPlaylist("pA", listOf(s1, s2))
        db.putPlaylist("pB", listOf(s1, s1, s2, s3, s4, local, "find:ext:1"))
        db.putKept(
            listOf(
                keptRow(s1, "n0", setOf(Reasons.playlist("pA"), Reasons.playlist("pB")), state = DownloadStatus.Done, path = "/m/s1.flac"),
                keptRow(s2, "n1", setOf(Reasons.playlist("pA")), state = DownloadStatus.Done, path = "/m/s2.flac"),
                keptRow(s3, "n2", setOf(Reasons.playlist("pB")), state = DownloadStatus.Queued),
                keptRow(s4, "n3", setOf(Reasons.playlist("pB")), state = DownloadStatus.Failed),
            ),
        )

        assertEquals(KeepCounts(serverOnly = 2, done = 2, total = 2), queryKeepCounts("pA"))

        val bCounts = queryKeepCounts("pB")
        assertEquals(KeepCounts(serverOnly = 4, done = 2, total = 5, failed = 1), bCounts)
        assertEquals(3, bCounts.onPhone)
        assertEquals(1, bCounts.onTheirWay)
        assertEquals("3 of 5 on this phone. 1 couldn't download", keepDetail(checked = true, counts = bCounts))
        assertEquals(
            "3 of 5 already on this phone. Turn on to download the rest and keep them in step",
            keepDetail(checked = false, counts = bCounts),
        )
        assertEquals(listOf(s4), db.listsDao().ids(rawQuery(playlistKeepCountsSql().failedIds, listOf(SqlValue.Text("pB")))))
    }

    @Test
    fun aSongWithAFinishedCopyOnAnotherServerIsNotCountedAsFailed() = runBlocking {
        val song = "$IN_USE:twice"
        db.putServerSongs(listOf(song))
        db.putPlaylist("p", listOf(song))
        db.putKept(
            listOf(
                keptRow(song, "n0", setOf(Reasons.playlist("p")), state = DownloadStatus.Done, path = "/m/twice.flac"),
                keptRow(song, "n1", setOf(Reasons.playlist("p")), state = DownloadStatus.Failed),
            ),
        )
        assertEquals(KeepCounts(serverOnly = 1, done = 1, total = 1, failed = 0), queryKeepCounts("p"))
        assertTrue(db.listsDao().ids(rawQuery(playlistKeepCountsSql().failedIds, listOf(SqlValue.Text("p")))).isEmpty())
    }

    @Test
    fun turningKeepOffOnOnePlaylistLeavesTheSharedSongsTheOtherKeeps() = runBlocking {
        val shared = "$IN_USE:shared"
        val onlyA = "$IN_USE:onlyA"
        val onlyB = "$IN_USE:onlyB"
        db.putLibrary(
            listOf(librarySong(shared), librarySong(onlyA), librarySong(onlyB)),
            listOf(serverCopy(shared, "n0"), serverCopy(onlyA, "n1"), serverCopy(onlyB, "n2")),
        )
        db.putPlaylist("pA", listOf(shared, onlyA))
        db.putPlaylist("pB", listOf(shared, onlyB, shared))
        val rig = RulesRig(db)

        rig.rules.walk(keepLiked = false, playlists = setOf("pA", "pB"), refused = null)
        val dao = db.downloadDao()
        dao.all().forEach { dao.finish(it.sourceId, it.serverId, "/m/${it.serverId}.flac", 1024, "audio/flac", null) }
        val names = mapOf("pA" to "Chill", "pB" to "Workout")
        assertEquals("Kept with Chill and Workout", keptBy(dao.forTrack(shared).single().reasons, names))
        assertEquals(KeepCounts(serverOnly = 2, done = 2, total = 2), queryKeepCounts("pA"))
        assertEquals(KeepCounts(serverOnly = 2, done = 2, total = 2), queryKeepCounts("pB"))

        rig.rules.walk(keepLiked = false, playlists = setOf("pB"), refused = null)
        assertTrue(dao.forTrack(onlyA).isEmpty())
        val survivingShared = dao.forTrack(shared).single()
        assertEquals(DownloadStatus.Done, survivingShared.state)
        assertEquals("Kept with Workout", keptBy(survivingShared.reasons, names))
        val aCounts = queryKeepCounts("pA")
        assertEquals(KeepCounts(serverOnly = 2, done = 1, total = 2), aCounts)
        assertEquals(KeepCounts(serverOnly = 2, done = 2, total = 2), queryKeepCounts("pB"))
        assertEquals(
            "1 of 2 already on this phone. Turn on to download the rest and keep them in step",
            keepDetail(checked = false, counts = aCounts),
        )
    }

    @Test
    fun likedAndPlaylistKeepCountsNeverUseWholeTableScansOfSongsOrDownloads() = runBlocking {
        db.putServerSongs(listOf("$IN_USE:a"))
        db.likeAll(listOf("$IN_USE:a"))
        db.putPlaylist("p1", listOf("$IN_USE:a", "$IN_USE:a"))
        val likedSql = likedKeepCountsSql()
        assertEquals(1, db.listsDao().count(rawQuery(likedSql.serverOnly, emptyList())))
        assertEquals(1, db.listsDao().count(rawQuery(playlistKeepCountsSql().total, listOf(SqlValue.Text("p1")))))

        val bad = mutableListOf<String>()
        for ((name, pair) in listOf("playlist" to (playlistKeepCountsSql() to listOf("p1")), "liked" to (likedSql to emptyList<String?>()))) {
            for (sql in listOf(pair.first.serverOnly, pair.first.done, pair.first.total, pair.first.failed, pair.first.failedIds)) {
                val lines = OldSqlite.open().use { conn -> OldSqlite.plan(conn, sql, pair.second) } + CurrentSqlite.plan(sql, pair.second)
                for (line in lines) {
                    val wholeScan = line.startsWith("SCAN") && "USING" !in line && Regex("""\b(playlist_item|track|download)\b""").containsMatchIn(line)
                    if ("AUTOMATIC" in line || wholeScan) bad += "$name ($sql): $line"
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}

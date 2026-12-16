package app.winters.octo.ui.offline

import app.winters.octo.offline.DownloadRow
import app.winters.octo.offline.DownloadStatus
import app.winters.octo.offline.Reasons
import app.winters.octo.ui.album.AlbumKeepCounts
import app.winters.octo.ui.album.albumDownloadLabel
import app.winters.octo.ui.album.albumDownloadRetries
import app.winters.octo.ui.playlist.KeepCounts
import app.winters.octo.ui.playlist.keptSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineWordsTest {
    private fun row(state: DownloadStatus, reasons: Set<String>, size: Long = 0, progress: Float = 0f) = DownloadRow(
        trackId = "t", sourceId = "server:a", serverId = "1", title = "Song", artist = "Artist", artwork = null,
        sizeBytes = size, state = state, progress = progress, reason = Reasons.join(reasons),
    )

    @Test
    fun sizesReadInTheirOwnUnits() {
        assertEquals("1 KB", sizeLabel(10))
        assertEquals("850 KB", sizeLabel(850 * 1024))
        assertEquals("12.5 MB", sizeLabel(12 * 1024 * 1024 + 512 * 1024))
        assertEquals("2.0 GB", sizeLabel(2L shl 30))
    }

    @Test
    fun eachDownloadSaysWhereItIsOrWhatKeepsIt() {
        val names = mapOf("gym" to "Gym")
        assertEquals("Waiting", downloadDetail(row(DownloadStatus.Queued, setOf(Reasons.MANUAL)), names))
        assertEquals("Downloading, 42%", downloadDetail(row(DownloadStatus.Downloading, setOf(Reasons.MANUAL), progress = 0.42f), names))
        assertEquals("3.0 MB", downloadDetail(row(DownloadStatus.Done, setOf(Reasons.MANUAL), size = 3L shl 20), names))
        assertEquals("3.0 MB · Kept with Gym", downloadDetail(row(DownloadStatus.Done, setOf(Reasons.playlist("gym")), size = 3L shl 20), names))
        assertEquals("Kept with Liked songs", keptBy(setOf(Reasons.LIKED), names))
        assertEquals("Kept with Liked songs and Gym", keptBy(setOf(Reasons.LIKED, Reasons.playlist("gym")), names))
        assertEquals("Kept with Liked songs and a playlist", keptBy(setOf(Reasons.LIKED, Reasons.playlist("gone")), names))
        assertEquals("Kept with a playlist", keptBy(setOf(Reasons.playlist("gone")), names))
        val multi = mapOf("gym" to "Gym", "road" to "Road trip", "chill" to "Chill", "dup" to "Gym")
        assertEquals("Kept with Gym and Road trip", keptBy(setOf(Reasons.playlist("road"), Reasons.playlist("gym")), multi))
        assertEquals("Kept with Chill and 2 other playlists", keptBy(setOf(Reasons.playlist("road"), Reasons.playlist("gym"), Reasons.playlist("chill")), multi))
        assertEquals("Kept with Gym and 1 other playlist", keptBy(setOf(Reasons.playlist("gone"), Reasons.playlist("gym")), multi))
        assertEquals("Kept with 2 playlists", keptBy(setOf(Reasons.playlist("g1"), Reasons.playlist("g2")), multi))
        assertEquals("Kept with Gym and 1 other playlist", keptBy(setOf(Reasons.playlist("gym"), Reasons.playlist("dup")), multi))
        assertEquals("Kept with Liked songs and 2 playlists", keptBy(setOf(Reasons.LIKED, Reasons.playlist("road"), Reasons.playlist("gym")), multi))
        assertNull(keptBy(setOf(Reasons.MANUAL, Reasons.LIKED), names))
    }

    @Test
    fun theAlbumButtonSaysWhatIsLeft() {
        assertEquals("Download album", albumDownloadLabel(songs = 10, held = 4, done = 4))
        assertEquals("Downloading", albumDownloadLabel(songs = 10, held = 10, done = 7))
        assertEquals("Downloaded", albumDownloadLabel(songs = 10, held = 10, done = 10))
    }

    // A song the server could not send ends the album's download without
    // it: the button offers it again, never "Downloading" for ever.
    @Test
    fun anAlbumWithSongsThatCouldNotDownloadOffersThemAgain() {
        assertEquals("Try 1 song again", albumDownloadLabel(songs = 3, held = 3, done = 2, failed = 1))
        assertEquals("Try 2 songs again", albumDownloadLabel(songs = 3, held = 3, done = 1, failed = 2, outside = 9))
        // Still on its way: it says so until the rest is done.
        assertEquals("Downloading", albumDownloadLabel(songs = 10, held = 10, done = 7, failed = 1))
        assertTrue(albumDownloadRetries(AlbumKeepCounts(serverOnly = 3, held = 3, done = 2, failed = 1)))
        assertFalse(albumDownloadRetries(AlbumKeepCounts(serverOnly = 3, held = 3, done = 3)))
    }

    @Test
    fun anAlbumWithSongsOutsideTheLibraryCountsWhatItSaves() {
        assertEquals("Download 1 song to this phone", albumDownloadLabel(songs = 1, held = 0, done = 0, outside = 29))
        assertEquals("Download 3 songs to this phone", albumDownloadLabel(songs = 3, held = 1, done = 1, outside = 9))
        assertEquals("Downloading", albumDownloadLabel(songs = 3, held = 3, done = 1, outside = 9))
        assertEquals("1 song downloaded", albumDownloadLabel(songs = 1, held = 1, done = 1, outside = 29))
        assertEquals("3 songs downloaded", albumDownloadLabel(songs = 3, held = 3, done = 3, outside = 9))
    }

    @Test
    fun aKeptListSaysHowFarItHasGot() {
        assertEquals("3 of 12 on this phone", keptSummary(KeepCounts(serverOnly = 12, done = 3)))
        assertEquals("5 of 14 on this phone", keptSummary(KeepCounts(serverOnly = 12, done = 3, total = 14)))
        assertEquals("All 14 on this phone", keptSummary(KeepCounts(serverOnly = 12, done = 12, total = 14)))
        assertEquals("Every song is already on this phone", keptSummary(KeepCounts(serverOnly = 0, done = 0, total = 4)))
    }
}

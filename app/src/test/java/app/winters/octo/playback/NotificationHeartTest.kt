package app.winters.octo.playback

import app.winters.octo.discovery.DownloadState
import app.winters.octo.server.OutsideAdd
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationHeartTest {
    private val download = OutsideAdd.Download

    @Test
    fun aLibrarySongShowsItsHeart() {
        assertEquals(NotificationHeart.Like(true), notificationHeart("t1", true, emptyMap(), add = download))
        assertEquals(NotificationHeart.Like(false), notificationHeart("t2", false, emptyMap(), add = download))
    }

    @Test
    fun aSongFoundOnlineOffersADownloadUntilOneIsAskedFor() {
        assertEquals(NotificationHeart.Download, notificationHeart("find:9", false, emptyMap(), add = download))
        assertEquals(NotificationHeart.None, notificationHeart("find:9", false, mapOf("find:9" to DownloadState.Requested), add = download))
        assertEquals(NotificationHeart.None, notificationHeart("find:9", false, mapOf("find:9" to DownloadState.Done), add = download))
    }

    @Test
    fun aSongFoundOnlineOffersNoDownloadToAnAccountWhoseAddDoesNotDownload() {
        assertEquals(NotificationHeart.None, notificationHeart("find:9", false, emptyMap(), add = OutsideAdd.Save))
        assertEquals(NotificationHeart.None, notificationHeart("find:9", false, emptyMap(), add = OutsideAdd.None))
        assertEquals(NotificationHeart.Like(true), notificationHeart("find:9", true, emptyMap(), owned = setOf("find:9"), add = OutsideAdd.None))
        assertEquals(NotificationHeart.Like(false), notificationHeart("t1", false, emptyMap(), add = OutsideAdd.None))
    }

    @Test
    fun aSongTheServerOwnsHasItsHeart() {
        assertEquals(NotificationHeart.Like(true), notificationHeart("find:9", true, emptyMap(), owned = setOf("find:9"), add = download))
        assertEquals(NotificationHeart.Like(false), notificationHeart("find:9", false, emptyMap(), owned = setOf("find:9"), add = download))
    }

    @Test
    fun aStationOrNothingPlayingShowsNeither() {
        assertEquals(NotificationHeart.None, notificationHeart("radio:x", false, emptyMap(), add = download))
        assertEquals(NotificationHeart.None, notificationHeart(null, false, emptyMap(), add = download))
        assertEquals(NotificationHeart.None, notificationHeart("connect:other-device:0", false, emptyMap(), add = download))
    }
}

package app.winters.octo.ui.imports

import app.winters.octo.subsonic.ImportListSummary
import app.winters.octo.subsonic.ImportOverview
import app.winters.octo.subsonic.ImportTrack
import app.winters.octo.subsonic.ImportTrackState
import app.winters.octo.subsonic.ServerWords
import app.winters.octo.subsonic.TrickleStatus
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// What both apps say about an import, in the words of fixtures/import-words.json.
class ImportWordsTest {
    private fun nb(text: String) = text.replace('~', Char(0xA0))

    @Test
    fun aListSaysWhereItIsFrom() {
        assertEquals("Link · by Spotify", ImportListSummary(source = "link", by = "Spotify").originLine())
        assertEquals("File", ImportListSummary(source = "file").originLine())
        assertEquals("", ImportListSummary(source = "textList").originLine())
    }

    @Test
    fun aListThatDoesNotPlayFromTheWebCountsWhatIsHereOfAll() {
        val list = ImportListSummary(total = 10, have = 6, missing = 2, queued = 1, downloading = 1, notFound = 1)
        assertEquals("6 of 10 on this server · 2 not here yet · 2 being kept · 1 no copy found", list.countsLine())
        assertEquals("All 10 on this server", ImportListSummary(total = 10, have = 4, done = 6).countsLine())
    }

    @Test
    fun aListThatPlaysFromTheWebCountsWhatPlaysFromTheWeb() {
        val list = ImportListSummary(total = 10, have = 6, missing = 3, notFound = 1, streamWithoutDownloading = true)
        assertEquals("6 on this server · 4 play from the web", list.countsLine())
        assertEquals("6 of 10 on this server · 3 not here yet · 1 no copy found", list.countsLine(cleanOnly = true))
    }

    @Test
    fun aSongsStateDependsOnWhetherItsListPlaysFromTheWeb_NeverReadyToPlay() {
        assertEquals("Plays from the web", ImportTrackState.Missing.label(streaming = true))
        assertEquals("Not on this server yet", ImportTrackState.Missing.label(streaming = false))
        assertEquals("Kept on this server", ImportTrackState.Done.label(streaming = false))
        assertEquals("Keeping a copy", ImportTrackState.Queued.label(streaming = true))
        assertEquals("No copy found to keep", ImportTrackState.NotFound.label(streaming = false))
        for (state in ImportTrackState.entries) {
            for (streaming in listOf(true, false)) assertFalse(state.label(streaming).contains("ready", ignoreCase = true))
        }
    }

    @Test
    fun aListFromASpotifySignInSaysItIsNotUpdating_AndIsNotReadAgain() {
        val playlist = ImportListSummary(source = "spotifyPlaylist", by = "Spotify", canRefresh = true)
        assertEquals("Spotify · by Spotify · not updating", playlist.originLine())
        assertFalse(playlist.readsAgain)
        val liked = ImportListSummary(source = "spotifyLiked", canRefresh = true)
        assertEquals("Spotify · not updating", liked.originLine())
        assertFalse(liked.readsAgain)
        assertTrue(ImportListSummary(source = "link", canRefresh = true).readsAgain)
        assertFalse(ImportListSummary(source = "link", canRefresh = false).readsAgain)
    }

    @Test
    fun removingAListSaysWhatGoesAndWhatStays() {
        assertEquals("Octo forgets Road trip. Songs already in your library stay.", ImportListSummary(name = "Road trip").removeLine())
        assertEquals(
            "Octo forgets Road trip and stops getting its missing songs. Songs already in your library stay, and so does its playlist.",
            ImportListSummary(name = "Road trip", getMissing = true, playlistId = "pl-1").removeLine(),
        )
    }

    @Test
    fun theTrickleSaysWhatItWaitsFor() {
        val running = TrickleStatus(state = "running", perHour = 20, queued = 3, nextUtc = "2026-10-04T14:05:00Z", done = 2)
        assertEquals("Waiting for the next turn", running.title())
        assertEquals(nb("Up to 20~songs an hour. Next song at 14:05. 3~waiting,~2~fetched."), running.line(ZoneOffset.UTC))
        assertEquals("Waiting for Soulseek", TrickleStatus(state = "waitingForSoulseek").title())
        val held = TrickleStatus(state = "waitingForMusicDatabase", perHour = 20, queued = 3)
        assertEquals("Waiting for MusicBrainz", held.title())
        assertEquals(nb("It goes on once MusicBrainz is back. Up to 20~songs an hour. 3~waiting."), held.line(ZoneOffset.UTC))
        assertEquals("Songs an hour is 0 on the server, so nothing starts.", TrickleStatus(state = "off").line(ZoneOffset.UTC))
        assertEquals("Nothing to fetch", TrickleStatus(state = "idle").title())
        assertEquals(nb("Someone's own downloads come first. Up to 20~songs an hour. 1~waiting."), TrickleStatus(state = "yielding", perHour = 20, queued = 1).line(ZoneOffset.UTC))
        assertEquals(nb("It goes on once Soulseek is back. Up to 20~songs an hour. 1~waiting."), TrickleStatus(state = "waitingForSoulseek", perHour = 20, queued = 1).line(ZoneOffset.UTC))
    }

    @Test
    fun theTrickleKnowsTheMusicFolderAndSavesOff() {
        val folder = TrickleStatus(state = "waitingForMusicFolder", perHour = 20, queued = 2)
        assertEquals("Waiting for the music folder", folder.title())
        assertEquals(nb("It goes on once the music folder can be written to again. Up to 20~songs an hour. 2~waiting."), folder.line(ZoneOffset.UTC))
        assertEquals("Waiting: this server doesn't save songs found online.", TrickleStatus(state = "savesOff", queued = 1).title())
    }

    @Test
    fun theTrickleSaysItWaitsForMornye() {
        val check = TrickleStatus(state = "waitingForMornyeCheck", perHour = 20, queued = 3)
        assertEquals("Waiting for Mornye's check", check.title())
        assertEquals(nb("It goes on when Mornye may try its check again, or once it is passed on the dashboard. Up to 20~songs an hour. 3~waiting."), check.line(ZoneOffset.UTC))
        val down = TrickleStatus(state = "waitingForMornye", perHour = 20, queued = 3)
        assertEquals("Waiting for Mornye", down.title())
        assertEquals(nb("It goes on once Mornye can download. Up to 20~songs an hour. 3~waiting."), down.line(ZoneOffset.UTC))
    }

    @Test
    fun aStateThisAppDoesNotKnowNeverSaysNothingToFetch() {
        assertEquals("Working on it", TrickleStatus(state = "somethingNew", queued = 2).title())
        assertEquals("Working on it", TrickleStatus(state = "somethingNew", downloading = 1).title())
        assertEquals("Tidying up", TrickleStatus(state = "somethingNew", label = ServerWords("Tidying up"), queued = 2).title())
        assertEquals("Tidying up", TrickleStatus(state = "somethingNew", label = ServerWords("Tidying up")).title())
        assertEquals("Working on it", TrickleStatus(state = "somethingNew", label = ServerWords(" "), queued = 2).title())
        assertEquals("Working on it", TrickleStatus(state = "somethingNew", label = ServerWords("Наводим порядок", "ru"), queued = 2).title())
        assertEquals("Nothing to fetch", TrickleStatus(state = "somethingNew").title())
        assertEquals(nb("Up to 1~song an hour. 1~not~found."), TrickleStatus(state = "running", perHour = 1, notFound = 1).line(ZoneOffset.UTC))
        assertEquals(nb("Up to 20~songs an hour. 2~waiting."), TrickleStatus(state = "somethingNew", perHour = 20, queued = 2).line(ZoneOffset.UTC))
    }

    @Test
    fun songsOnTheirWayMeanAskingAgainSoon() {
        assertFalse(ImportOverview().moving())
        assertTrue(ImportOverview(trickle = TrickleStatus(queued = 1)).moving())
        assertTrue(ImportOverview(trickle = TrickleStatus(downloading = 1)).moving())
    }

    @Test
    fun heldRowsLeaveTheHeadingsWordsOut() {
        val roads = ImportTrack(key = "s:3", title = "Roads", artist = "Portishead", state = "queued", detail = ServerWords("Waiting for MusicBrainz to answer"))
        assertEquals(listOf(null), TrickleStatus(state = "waitingForMusicDatabase", next = listOf(roads)).shownNext().map { it.detail })
        assertEquals(
            "some held while others fetch: the row says which",
            listOf(ServerWords("Waiting for MusicBrainz to answer")),
            TrickleStatus(state = "running", next = listOf(roads)).shownNext().map { it.detail },
        )
    }
}

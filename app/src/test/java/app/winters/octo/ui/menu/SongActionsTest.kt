package app.winters.octo.ui.menu

import app.winters.octo.discovery.toFind
import app.winters.octo.playback.PlayingArtists
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import app.winters.octo.ui.nav.OnlineAlbumRoute
import app.winters.octo.ui.nav.LearnedArtists
import app.winters.octo.ui.nav.onlineSongLinks
import app.winters.octo.ui.nav.ArtistRoute
import app.winters.octo.ui.nav.OnlineArtistRoute
import app.winters.octo.discovery.DownloadState
import app.winters.octo.offline.DownloadStatus
import app.winters.octo.output.DeviceShape
import app.winters.octo.output.OutputChoice
import app.winters.octo.output.OutputDevice
import app.winters.octo.output.OutputFamily
import app.winters.octo.ui.menu.SongAction.AddToLastPlaylist
import app.winters.octo.ui.menu.SongAction.AddToPlaylist
import app.winters.octo.ui.menu.SongAction.AddToQueue
import app.winters.octo.ui.menu.SongAction.Cast
import app.winters.octo.ui.menu.SongAction.DeleteFromDisk
import app.winters.octo.ui.menu.SongAction.DeleteFromPhone
import app.winters.octo.ui.menu.SongAction.Download
import app.winters.octo.ui.menu.SongAction.FindFlac
import app.winters.octo.ui.menu.SongAction.FindSongs
import app.winters.octo.ui.menu.SongAction.GoToAlbum
import app.winters.octo.ui.menu.SongAction.GoToArtist
import app.winters.octo.ui.menu.SongAction.Info
import app.winters.octo.ui.menu.SongAction.KeepOffline
import app.winters.octo.ui.menu.SongAction.Like
import app.winters.octo.ui.menu.SongAction.PlayNext
import app.winters.octo.ui.menu.SongAction.Rate
import app.winters.octo.ui.menu.SongAction.SetAsSound
import app.winters.octo.ui.menu.SongAction.Share
import app.winters.octo.ui.menu.SongAction.ShareFile
import app.winters.octo.ui.menu.SongAction.Sound
import app.winters.octo.ui.menu.SongAction.StartRadio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongActionsTest {
    @Test
    fun linksUseOnlyExactIdsOnTheCurrentServer() {
        val credits = listOf(ArtistRef("a", "Same"), ArtistRef("b", "Same"), ArtistRef(name = "Guest"))
        val choices = artistChoices(credits, "server:h", setOf("server:h:a", "server:other:b"))
        assertEquals(listOf(ArtistRoute("server:h:a"), OnlineArtistRoute("b"), null), choices.map { it.route })
        assertEquals("Guest", choices.last().name)
    }

    @Test
    fun aPendingFindKeepsBothArtistLinksAndTheAlbumOnItsOwnServer() {
        val song = Song("song", artist = "A, B", artistId = "band", albumId = "album")
        val saved = song.toFind("one", 1)
        val credits = listOf(ArtistRef("a", "A"), ArtistRef("b", "B"))
        val pending = song.copy(artists = credits).toFind("two", 2)
        val links = onlineSongLinks("two", pending, saved)!!
        assertEquals(credits, links.artists)
        assertEquals(OnlineAlbumRoute("album"), links.album)
        assertEquals(links, onlineSongLinks("two", null, pending))
        assertEquals(credits, onlineSongLinks("two", pending, saved.copy(sourceId = "two"))!!.artists)
        assertEquals(listOf(ArtistRef("band", "A, B")), onlineSongLinks("one", pending, saved)!!.artists)
        assertNull(onlineSongLinks("other", pending, saved))
        assertNull(onlineSongLinks(null, pending, saved))
    }

    @Test
    fun artistLinesChangeOnlyForTheMatchingFindOnItsOwnServer() {
        val credits = listOf(ArtistRef("a", "A"), ArtistRef("b", "B"))
        val learned = LearnedArtists("one", mapOf("song" to PlayingArtists.Credits(credits)))
        assertEquals("A, B", learned.line("find:song", "A", "one"))
        assertEquals("A, B", learned.line("find:song", "A"))
        assertEquals("A", learned.line("find:song", "A", "two"))
        assertEquals("A", learned.line("find:other", "A"))
        assertEquals("A", learned.line("song", "A"))
    }

    @Test
    fun theQueueAndPlayerKeepListedNamesUntilTheVersionChanges() {
        val listed = "A, B & C, Guest"
        val original = LearnedArtists("one", emptyMap())
        assertEquals(listed, original.line("find:song", "A", listed = listed))
        val credits = PlayingArtists.Credits(listOf(ArtistRef("a", "A"), ArtistRef("d", "D")))
        val learned = LearnedArtists("one", mapOf("song" to credits))
        assertEquals(listed, learned.line("find:song", "A", listed = listed))
        val changed = LearnedArtists("one", mapOf("song" to credits.copy(afterChange = true)))
        assertEquals("A, D", changed.line("find:song", "A", listed = listed))
        assertEquals("A", changed.line("find:song", "A", "two", listed))
    }

    @Test
    fun playbackFillsMissingLinksOnItsServerAndKeepsTheListedCreditsIntact() {
        val song = Song("song", artist = "A", artistId = "a", albumId = "album")
        val single = song.toFind("one", 1)
        val learned = PlayingArtists.Credits(listOf(ArtistRef("a", "A"), ArtistRef("b", "B")))
        val links = onlineSongLinks("one", single, null, learned)!!
        assertEquals(learned.artists, links.artists)
        assertEquals(OnlineAlbumRoute("album"), links.album)
        assertEquals(links, onlineSongLinks("one", null, single, learned))
        assertNull(onlineSongLinks("two", single, single, learned))
        assertEquals(learned.artists.take(1), onlineSongLinks("one", null, single)!!.artists)

        val listed = learned.artists + ArtistRef("c", "C")
        val full = song.copy(artists = listed).toFind("one", 2)
        assertEquals(listed, onlineSongLinks("one", full, single, learned)!!.artists)
        assertEquals(listed, onlineSongLinks("one", null, full, learned)!!.artists)
        val changed = learned.copy(afterChange = true)
        assertEquals(changed.artists, onlineSongLinks("one", full, single, changed)!!.artists)
        assertEquals(changed.artists, onlineSongLinks("one", null, full, changed)!!.artists)
    }

    @Test
    fun aGuestCanBeOpenedFromTheFirstArtistsPage() {
        val page = MenuPlace(onArtistPage = true)
        assertTrue(GoToArtist in songActions(find = false, radio = false, place = page, canOpenArtist = true))
    }

    @Test
    fun aLibrarySongOffersFindInFlacWhenTheServerCan() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, FindFlac, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = true, upgrade = true),
        )
        // Among the ways to keep it, after downloading it to the phone.
        assertEquals(listOf(AddToPlaylist, Like, Rate, KeepOffline, FindFlac), songMenuGroups(songActions(find = false, radio = true, offline = true, upgrade = true))[1])
    }

    @Test
    fun findSongsComesAfterTheInfo_ForFoundAndLibrarySongsAlike() {
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info, FindSongs), songActions(find = true, radio = false, findSongs = true))
        assertEquals(listOf(Info, FindSongs), songMenuGroups(songActions(find = false, radio = false, findSongs = true))[3])
        assertEquals(false, FindSongs in songActions(find = false, radio = true))
    }

    @Test
    fun anOnlineSongOffersOnlyThePagesItCanOpen() {
        assertEquals(listOf(PlayNext, AddToQueue, Download, GoToAlbum, Info), songActions(find = true, radio = false, onlineAlbum = true))
        assertEquals(listOf(PlayNext, AddToQueue, Download, GoToArtist, Info), songActions(find = true, radio = false, canOpenArtist = true))
        assertEquals(
            listOf(PlayNext, AddToQueue, Download, GoToAlbum, GoToArtist, Info),
            songActions(find = true, radio = false, onlineAlbum = true, canOpenArtist = true),
        )
    }

    @Test
    fun theMenuFromThePlayerEndsWithCastAndSound() {
        val player = MenuPlace(inPlayer = true)
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, Like, Rate, GoToAlbum, GoToArtist, Info, Cast, Sound),
            songActions(find = false, radio = true, place = player),
        )
        // A song found online plays somewhere and through the equalizer too.
        assertEquals(
            listOf(PlayNext, AddToQueue, Download, Info, FindSongs, Cast, Sound),
            songActions(find = true, radio = false, findSongs = true, place = player),
        )
        // Anywhere else, neither: a row held on a page is about the song only.
        val elsewhere = songActions(find = false, radio = true, share = true, offline = true, phone = true, findSongs = true, disk = true)
        assertFalse(Cast in elsewhere)
        assertFalse(Sound in elsewhere)
    }

    @Test
    fun theCastRowNamesTheDeviceOnlyWhileTheMusicIsElsewhere() {
        val tv = OutputDevice("cast:tv", "Living room TV", OutputFamily.Cast, DeviceShape.Tv)
        assertEquals("Living room TV", castDetail(OutputChoice.Casting(tv)))
        assertEquals("Connecting to Living room TV", castDetail(OutputChoice.Connecting(tv)))
        assertNull(castDetail(OutputChoice.Phone))
    }

    @Test
    fun theSoundRowSaysWhetherTheEqualizerIsOn() {
        assertEquals("Equalizer on", soundDetail(equalizerOn = true))
        assertEquals("Equalizer off", soundDetail(equalizerOn = false))
    }

    @Test
    fun aSongFoundOnlineNeverOffersFindInFlac() {
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info), songActions(find = true, radio = false, upgrade = true))
    }

    @Test
    fun aSongTheServerOwnsOffersNoDownloadOrRequest_ButItsHeart() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, Like, Info),
            songActions(find = true, radio = true, requestCopy = true, owned = true),
        )
    }

    @Test
    fun aLibrarySongOffersEverything() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = true),
        )
    }

    @Test
    fun theLastPlaylistComesFirstAmongTheWaysToKeepASong() {
        val actions = songActions(find = false, radio = true, lastPlaylist = true)
        assertEquals(listOf(PlayNext, AddToQueue, StartRadio, AddToLastPlaylist, AddToPlaylist, Like, Rate, GoToAlbum, GoToArtist, Info), actions)
        assertEquals(listOf(AddToLastPlaylist, AddToPlaylist, Like, Rate), songMenuGroups(actions)[1])
        // A song found online cannot go in a playlist yet.
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info), songActions(find = true, radio = false, lastPlaylist = true))
    }

    @Test
    fun radioNeedsAServer() {
        assertEquals(
            listOf(PlayNext, AddToQueue, AddToPlaylist, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = false),
        )
    }

    @Test
    fun shareFollowsAPlaylistWhenTheSongIsOnAServerThatShares() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, Share, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = true, share = true),
        )
        // A find is never shared: it is not in the server's library.
        assertEquals(listOf(PlayNext, AddToQueue, StartRadio, Download, Info), songActions(find = true, radio = true, share = true))
    }

    @Test
    fun aSongWithAPhoneFileCanShareRingOrDeleteIt() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, ShareFile, Like, Rate, GoToAlbum, GoToArtist, SetAsSound, DeleteFromPhone, Info),
            songActions(find = false, radio = true, phone = true),
        )
        // With a server copy that shares too, both shares are offered: the file and the link.
        assertEquals(
            listOf(PlayNext, AddToQueue, AddToPlaylist, ShareFile, Share, Like, Rate, GoToAlbum, GoToArtist, SetAsSound, DeleteFromPhone, Info),
            songActions(find = false, radio = false, share = true, phone = true),
        )
    }

    @Test
    fun aSongOnlyOnAServerHasNoFileToShareRingOrDelete() {
        assertEquals(
            listOf(PlayNext, AddToQueue, AddToPlaylist, KeepOffline, Share, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = false, share = true, offline = true, phone = false),
        )
    }

    @Test
    fun aFindHasNoPhoneFile() {
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info), songActions(find = true, radio = false, phone = true))
    }

    @Test
    fun aFindOffersADownloadInsteadOfLibraryChoices() {
        assertEquals(listOf(PlayNext, AddToQueue, StartRadio, Download, Info), songActions(find = true, radio = true))
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info), songActions(find = true, radio = false))
    }

    @Test
    fun tappingAStarSetsTheRatingAndTappingItAgainClearsIt() {
        assertEquals(4, nextRating(current = 0, tapped = 4))
        assertEquals(2, nextRating(current = 4, tapped = 2))
        assertEquals(0, nextRating(current = 4, tapped = 4))
    }

    @Test
    fun aSongOnlyOnTheServerCanBeDownloadedToThePhone() {
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, AddToPlaylist, KeepOffline, Like, Rate, GoToAlbum, GoToArtist, Info),
            songActions(find = false, radio = true, offline = true),
        )
        // A find downloads to the server first, never straight to the phone.
        assertEquals(listOf(PlayNext, AddToQueue, Download, Info), songActions(find = true, radio = false, offline = true))
    }

    @Test
    fun theKeepRowSaysWhereTheSongIs() {
        assertEquals("Download", keepOfflineLabel(null, byHand = false))
        assertEquals("Waiting to download", keepOfflineLabel(DownloadStatus.Queued, byHand = true))
        assertEquals("Downloading", keepOfflineLabel(DownloadStatus.Downloading, byHand = true))
        assertEquals("Remove download", keepOfflineLabel(DownloadStatus.Done, byHand = true))
        assertEquals("Kept downloaded", keepOfflineLabel(DownloadStatus.Done, byHand = false))
        assertEquals("Download failed, try again", keepOfflineLabel(DownloadStatus.Failed, byHand = false))
        // Only what a tap can do is offered: a rule's download goes with its rule.
        assertEquals(true, keepOfflineEnabled(null, byHand = false))
        assertEquals(false, keepOfflineEnabled(DownloadStatus.Done, byHand = false))
        assertEquals(true, keepOfflineEnabled(DownloadStatus.Done, byHand = true))
        assertEquals(false, keepOfflineEnabled(DownloadStatus.Downloading, byHand = true))
        assertEquals(true, keepOfflineEnabled(DownloadStatus.Failed, byHand = false))
    }

    @Test
    fun theAddRowSaysWhereTheSongIs() {
        assertEquals("Add to your library", downloadLabel(DownloadState.None))
        assertEquals("Adding to your library", downloadLabel(DownloadState.Requested))
        assertEquals("In your library", downloadLabel(DownloadState.Done))
    }

    @Test
    fun deleteFromDiskIsLastAndOnlyForALibrarySongTheServerLetsGo() {
        val actions = songActions(find = false, radio = false, phone = true, disk = true)
        assertEquals(listOf(SetAsSound, DeleteFromPhone, DeleteFromDisk, Info), actions.takeLast(4))
        assertEquals(listOf(DeleteFromPhone, DeleteFromDisk), songMenuGroups(actions).last())
        // A find has no file on any disk yet.
        assertEquals(false, DeleteFromDisk in songActions(find = true, radio = false, disk = true))
        assertEquals(false, DeleteFromDisk in songActions(find = false, radio = false))
    }

    @Test
    fun aFamilyMemberWhoAsksGetsRequestACopyBesideTheAdd() {
        assertEquals(
            listOf(PlayNext, AddToQueue, SongAction.Download, SongAction.RequestCopy, Info),
            songActions(find = true, radio = false, requestCopy = true),
        )
        assertEquals(listOf(SongAction.Download, SongAction.RequestCopy), songMenuGroups(songActions(find = true, radio = false, requestCopy = true))[1])
        // Never on a library song.
        assertEquals(false, SongAction.RequestCopy in songActions(find = false, radio = false, requestCopy = true))
    }

    @Test
    fun aManagedMemberCanTakeALibrarySongOutOfTheirOwnLibrary() {
        val groups = songMenuGroups(songActions(find = false, radio = false, removeFromMine = true, disk = true))
        assertEquals(listOf(SongAction.RemoveFromMyLibrary, DeleteFromDisk), groups.last())
        assertEquals(false, SongAction.RemoveFromMyLibrary in songActions(find = true, radio = false, removeFromMine = true))
    }

    // Try another version: for a song found online, in the player, on a
    // server that lets this listener choose, never for a find that is the
    // server's own song; after Find songs, among the ways to look into it.
    @Test
    fun tryAnotherVersionIsOnlyForAFindPlayingFromAServerThatLetsTheListenerChoose() {
        val player = MenuPlace(inPlayer = true)
        val all = songActions(find = true, radio = true, place = player, findSongs = true, streamVersions = true)
        assertEquals(listOf(PlayNext, AddToQueue, StartRadio, Download, Info, FindSongs, SongAction.TryAnotherVersion, Cast, Sound), all)
        assertEquals(listOf(Info, FindSongs, SongAction.TryAnotherVersion), songMenuGroups(all)[2])
        // Each condition alone keeps it away.
        assertFalse(SongAction.TryAnotherVersion in songMenuGroups(songActions(find = false, radio = true, place = player, streamVersions = true)).flatten())
        assertFalse(SongAction.TryAnotherVersion in songMenuGroups(songActions(find = true, radio = true, streamVersions = true)).flatten())
        assertFalse(SongAction.TryAnotherVersion in songMenuGroups(songActions(find = true, radio = true, place = player)).flatten())
        assertFalse(
            SongAction.TryAnotherVersion in songMenuGroups(songActions(find = true, radio = true, place = player, streamVersions = true, owned = true)).flatten(),
        )
        // Without Find songs it comes right after the info.
        assertEquals(
            listOf(Info, SongAction.TryAnotherVersion),
            songMenuGroups(songActions(find = true, radio = false, place = player, streamVersions = true))[2],
        )
    }

    @Test
    fun discoveryRadioFollowsStartRadioWhenAvailable() {
        val actions = songActions(find = false, radio = true, discoveryRadio = true)
        assertEquals(
            listOf(PlayNext, AddToQueue, StartRadio, SongAction.DiscoveryRadio, AddToPlaylist, Like, Rate, GoToAlbum, GoToArtist, Info),
            actions,
        )
        assertEquals(listOf(PlayNext, AddToQueue, StartRadio, SongAction.DiscoveryRadio), songMenuGroups(actions)[0])
        assertFalse(SongAction.DiscoveryRadio in songActions(find = false, radio = false, discoveryRadio = true))
    }

    @Test
    fun theGateNeedsAnOctoServerListingStreamVersions() {
        assertTrue(offersStreamVersions(isOcto = true, extensions = setOf("octoStreamVersions:1", "octoStreamVersionChanges:1")))
        assertFalse(offersStreamVersions(isOcto = true, extensions = setOf("octoStreamVersionChanges:1")))
        assertTrue(offersStreamVersions(isOcto = false, extensions = setOf("octoStreamVersions:1")))
        assertTrue(offersStreamVersions(extensions = setOf("octoStreamVersions:1")))
        assertFalse(offersStreamVersions(extensions = setOf("octoStreamVersionChanges:1")))
    }
}

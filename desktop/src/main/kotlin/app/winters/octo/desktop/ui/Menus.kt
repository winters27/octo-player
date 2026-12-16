package app.winters.octo.desktop.ui

import app.winters.octo.catalog.linkedArtists
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.ui.family.offersRemoveOn
import app.winters.octo.desktop.removeFromMyLibrary
import app.winters.octo.design.LocalPopups
import app.winters.octo.desktop.pages.askForCopy
import app.winters.octo.ui.family.offersRemoveFromMyLibrary
import app.winters.octo.desktop.addOutside
import app.winters.octo.server.refusalNote
import androidx.compose.foundation.layout.size
import app.winters.octo.design.Corner
import app.winters.octo.design.FrameSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.artistSongs
import app.winters.octo.desktop.library.isOutsideSong
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.playlistSongs
import app.winters.octo.desktop.ratingOf
import app.winters.octo.desktop.removeFromPlaylist
import app.winters.octo.desktop.removeFromQueue
import app.winters.octo.desktop.setRating
import app.winters.octo.desktop.startAlbumRadio
import app.winters.octo.desktop.startArtistRadio
import app.winters.octo.desktop.startRadio
import app.winters.octo.radio.discoveryQuickStartPercent
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeCapsule
import app.winters.octo.design.Glyph
import app.winters.octo.design.IconSize
import app.winters.octo.design.MenuBack
import app.winters.octo.design.MenuRow
import app.winters.octo.design.MenuSeparator
import app.winters.octo.design.MenuTitle
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.Space
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.Artist
import app.winters.octo.subsonic.Playlist
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.ui.family.offlineCopiesAllowed
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import app.winters.octo.desktop.AddQuestion
import app.winters.octo.desktop.addSongsToPlaylist
import app.winters.octo.desktop.addToPlaylistChecked
import app.winters.octo.desktop.checkAdd
import app.winters.octo.desktop.deletePlaylist
import app.winters.octo.desktop.duplicatePlaylist
import app.winters.octo.desktop.exportPlaylist
import app.winters.octo.desktop.lastPlaylists
import app.winters.octo.desktop.moveInPlaylist
import app.winters.octo.desktop.newPlaylistWith
import app.winters.octo.desktop.playlistView
import app.winters.octo.desktop.playlists.PlaylistMove
import app.winters.octo.desktop.playlists.choosePlaylistFile
import app.winters.octo.desktop.playlists.movesAnything
import app.winters.octo.desktop.renamePlaylist
import app.winters.octo.desktop.setPlaylistPublic
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.system.JumpKind
import app.winters.octo.desktop.system.JumpTarget
import app.winters.octo.design.OctoType
import app.winters.octo.design.Txt
import app.winters.octo.playlists.playlistFileName
import app.winters.octo.ui.playlist.ADD_NEW_ONES
import app.winters.octo.ui.playlist.addAgainChoice
import app.winters.octo.desktop.playlists.refusesFinds
import app.winters.octo.playlists.PlaylistFolderTree
import app.winters.octo.playlists.PlaylistFolderWords
import app.winters.octo.ui.playlist.PickerGroups
import app.winters.octo.design.DesktopType
import app.winters.octo.design.PopupPadding
import app.winters.octo.desktop.system.isOpenedFile
import app.winters.octo.desktop.songfix.fixSongCover
import app.winters.octo.desktop.songfix.listsSongFix
import app.winters.octo.desktop.songfix.offersOctoAdminLibraryActions
import app.winters.octo.desktop.songfix.offersSongFixFor
import app.winters.octo.desktop.upgrade.UpgradeModel
import app.winters.octo.query.isUpgradable
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.ui.upgrade.findHigherQualityLabel
import app.winters.octo.ui.upgrade.findHigherQualityQuestion
import app.winters.octo.versions.StreamVersionWords
import kotlinx.coroutines.launch

private enum class MenuPage { Main, Playlists, Rate, Move, Artists }

internal fun List<ArtistRef>.canOpenArtist(): Boolean = size > 1 || singleOrNull()?.id?.isNotBlank() == true

internal fun AppState.openSongArtist(artists: List<ArtistRef>) {
    val connection = this.connection
    fun open(artist: ArtistRef) {
        if (artist.id.isBlank() || connection !== this.connection) return
        fullPlayer = false
        navigator.go(Page.Artist(artist.id, artist.name))
    }
    if (artists.size == 1) {
        open(artists.single())
    } else if (artists.isNotEmpty()) {
        popups.showCentred(width = FrameSize.Menu) { close ->
            MenuTitle("Go to artist")
            ArtistRows(artists) { open(it); close() }
        }
    }
}

@Composable
private fun ColumnScope.ArtistRows(artists: List<ArtistRef>, open: (ArtistRef) -> Unit) {
    artists.forEach { artist ->
        MenuRow(artist.name, { open(artist) }, OctoIcons.Artist, enabled = artist.id.isNotBlank())
    }
}

// The menu for songs: one, or everything picked in a table. Its rows and
// groups come from songMenuActions; `place` says where it was opened, for
// taking the songs out of a playlist or the queue. Songs found online
// (`outside`) are not in the library, so they have no favourite heart (on
// Octo a star would fetch them), no rating and no library album to open.
// `extra` is a first group of the place's own rows (the queue's moves).
@Composable
fun ColumnScope.SongMenu(
    app: AppState,
    songs: List<Song>,
    close: () -> Unit,
    outside: Boolean = false,
    place: SongPlace = SongPlace.Library,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var page by remember { mutableStateOf(MenuPage.Main) }
    // The playlist the chooser adds to at once: the last one used.
    var start by remember { mutableStateOf<Playlist?>(null) }
    if (songs.isEmpty()) return
    val one = songs.singleOrNull()
    val artists = remember(one) { one?.linkedArtists().orEmpty() }
    val connection = remember { app.connection }
    val openArtist: (ArtistRef) -> Unit = {
        if (connection === app.connection) app.navigator.go(Page.Artist(it.id, it.name))
        close()
    }
    val inPlaylist = place as? SongPlace.Playlist
    when (page) {
        MenuPage.Main -> {
            MenuTitle(one?.title ?: "${songs.size} songs")
            val access = inPlaylist?.let { p -> app.playlists.firstOrNull { it.id == p.id }?.let(app::access) }
            val starred = songs.all(app::isStarred)
            val rating = sharedRating(songs.map(app::ratingOf))
            if (extra != null) {
                extra()
                MenuSeparator()
            }
            val last = app.lastPlaylists().firstOrNull()
            val fetches = app.fetches
            val upgrades = app.upgrades
            // The picked songs a FLAC could replace, less any already looked for.
            val upgradable = if (upgrades?.canUpgrade == true && !outside) upgradableOf(songs, upgrades) else emptyList()
            val me = app.family.me
            val family = app.outside
            val saves = app.outsideMusic.savesOutside
            val popups = LocalPopups.current
            val index = app.library?.index
            val outsideSongs = songs.filter { isOutsideSong(it, index, canFetch = true) }
            val saved = outsideSongs.isNotEmpty() && outsideSongs.all(app::isStarred)
            val canDiscoveryRadio = !app.libraryOnlyNow && app.connection != null
            val canFix = one != null && app.offersSongFixFor(one, outsideHint = outside)
            val adminManage = app.offersOctoAdminLibraryActions(songs)
            val fixLabel = if (app.listsSongFix) SongFixWords.MENU_ROW else StreamVersionWords.MENU_ROW
            val fixIcon = if (app.listsSongFix) OctoIcons.Wrench else OctoIcons.LeftRight
            songMenuActions(
                songs.size,
                place,
                outside,
                ownsPlaylist = access?.remove == true,
                movesInPlaylist = access?.reorder == true,
                lastPlaylist = last != null,
                inFolder = !one?.parent.isNullOrEmpty(),
                canAdd = fetches != null,
                canUpgrade = upgradable.isNotEmpty(),
                canFind = app.downloads?.supported == true,
                canDelete = canDeleteFromDisk(app, songs),
                canRequest = family.offersRequest,
                canKeep = true,
                outsideToPlaylists = app.playlistSongs || songs.any { !it.isExternal },
                canRemoveFromMine = offersRemoveFromMyLibrary(me) &&
                    songs.all { offersRemoveOn(it.octoPersonal, index?.marksPersonal == true) },
                discoveryRadio = canDiscoveryRadio && one != null && !isOpenedFile(one.id),
                canFix = canFix,
                canEditTags = adminManage,
                canFixCover = adminManage,
                canMoveToTrash = adminManage,
                outsideAdd = family.add,
                savesOutside = saves,
                canOpenOutsideAlbum = !one?.album.isNullOrBlank() && !one?.albumId.isNullOrEmpty(),
                canOpenOutsideArtist = artists.canOpenArtist(),
            ).forEachIndexed { index, group ->
                if (index > 0) MenuSeparator()
                group.forEach { action ->
                    val kept = songs.all { app.offline.isKeptByHand(it.id) }
                    val label = songActionLabel(
                        action,
                        if (action == SongAction.AddToLibrary) saved else starred,
                        last?.name,
                        family.addLabel,
                        kept,
                        fixLabel = fixLabel,
                    )
                    when (action) {
                        SongAction.Play -> MenuRow(label, { app.play(songs); close() }, OctoIcons.Play)
                        SongAction.PlayNext -> MenuRow(label, { app.playNext(songs); close() }, OctoIcons.PlayNext)
                        SongAction.AddToQueue -> MenuRow(label, { app.addToQueue(songs); close() }, OctoIcons.AddToQueue)
                        SongAction.StartRadio -> MenuRow(label, { one?.let(app::startRadio); close() }, OctoIcons.Radio)
                        SongAction.DiscoveryRadio -> MenuRow(
                            label,
                            {
                                one?.let {
                                    app.startRadio(
                                        it,
                                        overridePercent = discoveryQuickStartPercent(app.settings.current.playback.radioDiscoveryPercent),
                                    )
                                }
                                close()
                            },
                            OctoIcons.Radio,
                        )
                        // Asks for the picked songs the library does not have,
                        // or for an account that saves, saves them (or takes
                        // them off Saved once every one is).
                        SongAction.AddToLibrary -> MenuRow(label, {
                            app.addOutside(outsideSongs)
                            close()
                        }, if (family.addLabel == null) OctoIcons.AddToLibrary else if (saved) OctoIcons.Liked else OctoIcons.Like)
                        SongAction.OutsideNote -> MenuRow(refusalNote(app.outsideMusic, family.add), {}, OctoIcons.Info, enabled = false)
                        // Keeps the songs on this computer, or lets them go.
                        SongAction.KeepOffline -> MenuRow(label, {
                            app.offline.keep(songs, !kept)
                            close()
                        }, if (kept) OctoIcons.Downloaded else OctoIcons.Download)
                        SongAction.RequestCopy -> MenuRow(label, {
                            close()
                            one?.let { askForCopy(popups, app, it.id, it.title) }
                        }, OctoIcons.Download, more = true)
                        SongAction.AddToLastPlaylist -> MenuRow(label, {
                            start = last
                            page = MenuPage.Playlists
                        }, OctoIcons.AddToPlaylist)
                        SongAction.AddToPlaylist -> MenuRow(label, { page = MenuPage.Playlists }, OctoIcons.AddToPlaylist, more = true)
                        SongAction.Favourite -> MenuRow(label, { app.setStarred(songs, !starred); close() }, if (starred) OctoIcons.Liked else OctoIcons.Like)
                        SongAction.Rate -> MenuRow(
                            label,
                            { page = MenuPage.Rate },
                            if ((rating ?: 0) > 0) OctoIcons.StarFilled else OctoIcons.Star,
                            more = true,
                            detail = rating?.let(::starsLabel),
                        )
                        // With several picked, how many of them it asks for.
                        SongAction.FindFlac -> MenuRow(
                            label,
                            { upgrades?.request(upgradable); close() },
                            OctoIcons.Lossless,
                            detail = if (songs.size > 1) "${upgradable.size}" else null,
                        )
                        SongAction.GoToAlbum -> MenuRow(label, { one?.albumId?.let { app.navigator.go(Page.Album(it)) }; close() }, OctoIcons.Album, enabled = !one?.albumId.isNullOrEmpty())
                        SongAction.GoToArtist -> MenuRow(label, {
                            if (artists.size > 1) page = MenuPage.Artists else artists.singleOrNull()?.let(openArtist)
                        }, OctoIcons.Artist, enabled = artists.canOpenArtist(), more = artists.size > 1)
                        SongAction.ShowInFolder -> MenuRow(label, { one?.parent?.let { app.navigator.go(Page.Folder(it, "", focus = one.id)) }; close() }, OctoIcons.Folder)
                        SongAction.Details -> MenuRow(label, { app.showInfo(one); close() }, OctoIcons.Info)
                        SongAction.FixSong -> MenuRow(label, {
                            close()
                            if (one != null) {
                                val queueKey = (place as? SongPlace.Queue)?.keys?.singleOrNull()
                                val entryId = if (queueKey != null && app.player.state.value.current?.key == queueKey) queueKey.toString() else null
                                showSongFix(app, one, entryId = entryId, outsideHint = outside)
                            }
                        }, fixIcon)
                        SongAction.FindSongs -> MenuRow(label, { one?.let(app::findSongs); close() }, OctoIcons.Search)
                        SongAction.EditTags -> MenuRow(label, {
                            close()
                            one?.let { showEditTagsDialog(app, it) }
                        }, OctoIcons.Rename)
                        SongAction.FixCoverArt -> MenuRow(label, {
                            close()
                            one?.let(app::fixSongCover)
                        }, OctoIcons.Album)
                        SongAction.Move -> MenuRow(label, { page = MenuPage.Move }, OctoIcons.Sort, more = true)
                        SongAction.RemoveFromPlaylist -> MenuRow(label, {
                            (place as? SongPlace.Playlist)?.let { app.removeFromPlaylist(it.id, it.positions) }
                            close()
                        }, OctoIcons.RemoveFromPlaylist, destructive = true)
                        SongAction.RemoveFromQueue -> MenuRow(label, {
                            (place as? SongPlace.Queue)?.let { app.removeFromQueue(it.keys) }
                            close()
                        }, OctoIcons.Close, destructive = true)
                        SongAction.RemoveFromMyLibrary -> MenuRow(label, {
                            close()
                            app.removeFromMyLibrary(songs)
                        }, OctoIcons.RemoveFromPlaylist, destructive = true, detail = if (songs.size > 1) "${songs.size}" else null)
                        SongAction.MoveToTrash -> MenuRow(label, {
                            close()
                            askToMoveToTrash(app, songs)
                        }, OctoIcons.Delete, destructive = true, detail = if (songs.size > 1) "${songs.size}" else null)
                        SongAction.DeleteFromDisk -> MenuRow(label, {
                            close()
                            askToDelete(app, songs)
                        }, OctoIcons.Delete, destructive = true, detail = if (songs.size > 1) "${songs.size}" else null)
                    }
                }
            }
        }
        MenuPage.Artists -> {
            MenuBack("Go to artist") { page = MenuPage.Main }
            ArtistRows(artists, openArtist)
        }
        MenuPage.Playlists -> PlaylistChooser(app, { songs }, close, start = start, forFind = app.playlistSongs && songs.any { it.isExternal }) {
            start = null
            page = MenuPage.Main
        }
        MenuPage.Rate -> RateMenu(sharedRating(songs.map(app::ratingOf)), { app.setRating(songs, it); close() }) { page = MenuPage.Main }
        MenuPage.Move -> if (inPlaylist != null) MoveMenu(app, inPlaylist, close) { page = MenuPage.Main }
    }
}

// Moving picked songs within the listener's own playlist: to the top, up
// one, down one, or to the bottom. A move that would change nothing is dim.
@Composable
private fun ColumnScope.MoveMenu(app: AppState, place: SongPlace.Playlist, close: () -> Unit, back: () -> Unit) {
    val count = app.playlistView(place.id)?.entry?.size ?: app.playlists.firstOrNull { it.id == place.id }?.songCount ?: 0
    MenuBack("Move", back)
    PlaylistMove.entries.forEach { move ->
        val icon = when (move) {
            PlaylistMove.Top, PlaylistMove.Up -> OctoIcons.Ascending
            PlaylistMove.Down, PlaylistMove.Bottom -> OctoIcons.Descending
        }
        MenuRow(move.label, { app.moveInPlaylist(place.id, place.positions, move); close() }, icon, enabled = movesAnything(move, count, place.positions))
    }
}

// Five rows of stars, most first, then none; the rating the songs share is
// ticked. The Octo server can act on a rating when its admin has set that
// up, just as it does for the phone's.
@Composable
private fun ColumnScope.RateMenu(current: Int?, rate: (Int) -> Unit, back: () -> Unit) {
    MenuBack("Rating", back)
    for (stars in 5 downTo 1) {
        MenuRow(starsLabel(stars)!!, { rate(stars) }, leading = { Stars(stars) }, selected = current == stars)
    }
    MenuSeparator()
    MenuRow("No rating", { rate(0) }, leading = { Stars(0) }, selected = current == 0)
}

// A rating as five stars, `lit` of them filled.
@Composable
private fun Stars(lit: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.Xxs), verticalAlignment = Alignment.CenterVertically) {
        for (star in 1..5) {
            val on = star <= lit
            Glyph(if (on) OctoIcons.StarFilled else OctoIcons.Star, size = IconSize.Inline, tint = if (on) OctoColors.Highlight else OctoColors.TextMuted)
        }
    }
}

// The rows a collection's menu shares: play, shuffle, queue it, add it to
// a playlist. The songs are read only once a row is picked.
@Composable
private fun CollectionRow(
    app: AppState,
    action: CollectionAction,
    songs: suspend () -> List<Song>,
    close: () -> Unit,
    choose: () -> Unit,
) {
    fun withSongs(use: (List<Song>) -> Unit) {
        close()
        app.scope.launch {
            val read = try {
                songs()
            } catch (e: SubsonicException) {
                emptyList()
            }
            if (read.isNotEmpty()) use(read)
        }
    }
    when (action) {
        CollectionAction.Play -> MenuRow("Play", { withSongs { app.play(it) } }, OctoIcons.Play)
        CollectionAction.Shuffle -> MenuRow("Shuffle", { withSongs { app.play(it, shuffle = true) } }, OctoIcons.Shuffle)
        CollectionAction.PlayNext -> MenuRow("Play next", { withSongs { app.playNext(it) } }, OctoIcons.PlayNext)
        CollectionAction.AddToQueue -> MenuRow("Add to queue", { withSongs { app.addToQueue(it) } }, OctoIcons.AddToQueue)
        CollectionAction.AddToPlaylist -> MenuRow("Add to playlist", choose, OctoIcons.AddToPlaylist, more = true)
        else -> Unit
    }
}

// The songs among `songs` a FLAC could replace: library files of a kind
// that loses detail, not files opened from this computer, and not already
// being looked for.
private fun upgradableOf(songs: List<Song>, upgrades: UpgradeModel): List<Song> {
    val pending = upgrades.pending
    return songs.filter { isUpgradable(it) && !isOpenedFile(it.id) && it.id !in pending }
}

// The menu for an album card: play it, start a radio from it, keep it, and
// on an Octo server that can, look for FLACs of the songs that lose detail.
@Composable
fun ColumnScope.AlbumMenu(app: AppState, album: Album, close: () -> Unit, outside: Boolean = false) {
    var choosing by remember { mutableStateOf(false) }
    val songs: suspend () -> List<Song> = { app.albumSongs(album.id) }
    if (choosing) {
        PlaylistChooser(app, songs, close, forFind = outside && app.playlistSongs) { choosing = false }
        return
    }
    MenuTitle(album.name)
    val jumpList = app.jumpList
    val upgrades = app.upgrades
    val library = app.library?.index
    val offlineAllowed = app.connection?.family != true || offlineCopiesAllowed(app.family.me)
    val albumSongs = remember(album.id, library, outside) {
        if (!outside && library != null) library.songs.filter { it.albumId == album.id } else emptyList()
    }
    // Counted from the library as read, so the row knows its number before
    // anything is asked of the server.
    val lossy = remember(album.id, library, upgrades?.canUpgrade, outside) {
        if (upgrades?.canUpgrade == true && !outside && library != null) upgradableOf(albumSongs, upgrades) else emptyList()
    }
    val canDiscoveryRadio = !app.libraryOnlyNow && app.connection != null
    albumMenuActions(
        outside,
        jumpList = jumpList != null,
        lossy = lossy.size,
        offline = offlineAllowed,
        discoveryRadio = canDiscoveryRadio,
    ).forEachIndexed { index, group ->
        if (index > 0) MenuSeparator()
        group.forEach { action ->
            when (action) {
                CollectionAction.StartRadio -> MenuRow("Start radio", { app.startAlbumRadio(album.id); close() }, OctoIcons.Radio)
                CollectionAction.DiscoveryRadio -> MenuRow(
                    "Discovery radio",
                    {
                        app.startAlbumRadio(
                            album.id,
                            overridePercent = discoveryQuickStartPercent(app.settings.current.playback.radioDiscoveryPercent),
                        )
                        close()
                    },
                    OctoIcons.Radio,
                )
                CollectionAction.KeepOffline -> {
                    val kept = albumSongs.isNotEmpty() && albumSongs.all { app.offline.isKeptByHand(it.id) }
                    MenuRow(
                        if (kept) "Remove offline copy" else "Keep offline",
                        {
                            close()
                            app.scope.launch {
                                val list = albumSongs.ifEmpty { songs() }.filter { !it.isExternal }
                                if (list.isNotEmpty()) app.offline.keep(list, !kept)
                            }
                        },
                        if (kept) OctoIcons.Downloaded else OctoIcons.Download,
                    )
                }
                CollectionAction.Favourite -> {
                    val starred = app.isAlbumStarred(album.id, album.starred)
                    MenuRow(if (starred) "Remove from favorites" else "Add to favorites", { app.setAlbumStarred(album.id, !starred); close() }, if (starred) OctoIcons.Liked else OctoIcons.Like)
                }
                CollectionAction.GoToArtist -> MenuRow("Go to artist", { album.artistId?.let { app.navigator.go(Page.Artist(it, album.artist)) }; close() }, OctoIcons.Artist, enabled = !album.artistId.isNullOrEmpty())
                CollectionAction.FindFlac -> MenuRow(findHigherQualityLabel(lossy.size), {
                    close()
                    if (upgrades != null) askToFindFlac(app, upgrades, album.name, lossy)
                }, OctoIcons.Lossless)
                CollectionAction.JumpList -> if (jumpList != null) {
                    val target = JumpTarget(JumpKind.Album, album.id, album.name, album.displayArtist ?: album.artist.ifBlank { null })
                    val pinned = jumpList.isPinned(target)
                    MenuRow(if (pinned) "Unpin from jump list" else "Pin to jump list", { jumpList.setPinned(target, !pinned); close() }, OctoIcons.Pin)
                }
                else -> CollectionRow(app, action, songs, close) { choosing = true }
            }
        }
    }
}

// Asks before an album's songs go to the server to be looked for, since it
// may be many downloads; each original stays until its FLAC passes.
private fun askToFindFlac(app: AppState, upgrades: UpgradeModel, name: String, songs: List<Song>) {
    app.popups.showCentred { close ->
        MenuTitle(name)
        PopupPadding {
            Txt(findHigherQualityQuestion(songs.size, upgrades.source), DesktopType.body, OctoColors.TextPrimary, maxLines = 6)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.M, Alignment.End)) {
                GlazeCapsule(null, "Cancel", close)
                GlazeCapsule(OctoIcons.Lossless, "Find higher quality", {
                    close()
                    upgrades.request(songs)
                }, lit = true)
            }
        }
    }
}

// The menu for an artist, on a card or their page: play everything they
// have, album by album, start a radio of songs like theirs, or keep them.
// `starred` is the heart the server sent with the artist.
@Composable
fun ColumnScope.ArtistMenu(app: AppState, id: String, name: String, starred: String?, close: () -> Unit, outside: Boolean = false) {
    MenuTitle(name)
    val canDiscoveryRadio = !app.libraryOnlyNow && app.connection != null
    artistMenuActions(outside, discoveryRadio = canDiscoveryRadio).forEachIndexed { index, group ->
        if (index > 0) MenuSeparator()
        group.forEach { action ->
            when (action) {
                CollectionAction.StartRadio -> MenuRow("Start radio", { app.startArtistRadio(id, name); close() }, OctoIcons.Radio)
                CollectionAction.DiscoveryRadio -> MenuRow(
                    "Discovery radio",
                    {
                        app.startArtistRadio(
                            id,
                            name,
                            overridePercent = discoveryQuickStartPercent(app.settings.current.playback.radioDiscoveryPercent),
                        )
                        close()
                    },
                    OctoIcons.Radio,
                )
                CollectionAction.Favourite -> {
                    val on = app.isArtistStarred(id, starred)
                    MenuRow(if (on) "Remove from favorites" else "Add to favorites", { app.setArtistStarred(id, !on); close() }, if (on) OctoIcons.Liked else OctoIcons.Like)
                }
                else -> CollectionRow(app, action, { app.artistSongs(id) }, close) {}
            }
        }
    }
}

// The menu for a playlist, in the sidebar, on its page or in a list: play
// it, pin it, file it in a folder, rename it in place, copy it, write it to
// a file, and for the listener's own, make it public or private or delete it
// (asked first, in the menu itself). A family playlist is renamed by anyone
// who can add to it (Octo answers for its maker) and deleted only by a family
// manager. An imported playlist's copy is never renamed or deleted here.
// `picked` are the playlists picked with it in the sidebar, which Move to
// folder moves together.
@Composable
fun ColumnScope.PlaylistMenu(app: AppState, playlist: Playlist, close: () -> Unit, picked: List<Playlist> = listOf(playlist)) {
    var deleting by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var name by remember(playlist.name) { mutableStateOf(playlist.name) }
    if (deleting) {
        ConfirmDelete(app, playlist, close) { deleting = false }
        return
    }
    if (moving) {
        MoveToFolderMenu(app, picked, close) { moving = false }
        return
    }
    MenuTitle(playlist.name)
    val access = app.access(playlist)
    val offlineAllowed = app.connection?.family != true || offlineCopiesAllowed(app.family.me)
    playlistMenuActions(
        empty = playlist.songCount == 0,
        owns = access.reorder,
        renames = access.rename || access.mayRename,
        visibility = access.visibility,
        deletes = access.delete,
        imported = playlist.octoImport,
        files = app.playlistFoldersOffered && PlaylistFolderTree.fileable(playlist.id) && !playlist.octoUpkeep,
        offline = offlineAllowed,
    ).forEachIndexed { index, group ->
        if (index > 0) MenuSeparator()
        group.forEach { action ->
            when (action) {
                CollectionAction.Pin -> {
                    val pinned = app.isPinned(playlist.id)
                    MenuRow(if (pinned) "Unpin" else "Pin to the top", { app.setPinned(playlist.id, !pinned); close() }, OctoIcons.Pin)
                }
                CollectionAction.KeepOffline -> {
                    val kept = app.offline.isPlaylistKept(playlist.id)
                    MenuRow(
                        if (kept) "Remove offline copy" else "Keep offline",
                        { app.offline.keepPlaylist(playlist.id, !kept); close() },
                        if (kept) OctoIcons.Downloaded else OctoIcons.Download,
                    )
                }
                CollectionAction.MoveToFolder -> MenuRow(
                    PlaylistFolderWords.MOVE_TO_FOLDER,
                    { moving = true },
                    OctoIcons.PlaylistFolder,
                    more = true,
                    detail = if (picked.size > 1) "${picked.size}" else null,
                )
                CollectionAction.Rename -> if (renaming) {
                    val save = {
                        if (name.isNotBlank()) {
                            if (name.trim() != playlist.name) app.renamePlaylist(playlist.id, name)
                            close()
                        }
                    }
                    NameField(name, { name = it }, "Playlist name", "Save", save) { renaming = false }
                } else {
                    MenuRow("Rename", { renaming = true }, OctoIcons.Rename)
                }
                CollectionAction.Duplicate -> MenuRow("Duplicate", { app.duplicatePlaylist(playlist); close() }, OctoIcons.AddToPlaylist)
                CollectionAction.Export -> MenuRow("Export as M3U", {
                    close()
                    // After the menu has gone, since the file window holds the window's thread.
                    app.scope.launch { choosePlaylistFile(save = true, windows = app.os == DesktopOs.Windows, suggested = playlistFileName(playlist.name))?.let { app.exportPlaylist(playlist, it) } }
                }, OctoIcons.Download)
                CollectionAction.Public -> MenuRow(
                    if (playlist.public) "Make private" else "Make public",
                    { app.setPlaylistPublic(playlist.id, !playlist.public); close() },
                    OctoIcons.Share,
                )
                CollectionAction.Delete -> MenuRow("Delete", { deleting = true }, OctoIcons.Delete, destructive = true, more = true)
                else -> CollectionRow(app, action, { app.playlistSongs(playlist.id) }, close) {}
            }
        }
    }
}

// Asks before a playlist is deleted, in the menu that offered it. Its songs
// stay in the library.
@Composable
private fun ColumnScope.ConfirmDelete(app: AppState, playlist: Playlist, close: () -> Unit, cancel: () -> Unit) {
    Question("Delete \"${playlist.name}\"?", if (app.access(playlist).family) "It's deleted for everyone in the family. The songs stay in your library." else "It can't be undone. The songs stay in your library.")
    MenuRow("Delete", { app.deletePlaylist(playlist); close() }, OctoIcons.Delete, destructive = true)
    MenuRow("Cancel", cancel, OctoIcons.Close)
}

// A question a menu asks in place of its rows, with a quieter line under it.
@Composable
internal fun Question(words: String, detail: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Xl, vertical = Space.M), verticalArrangement = Arrangement.spacedBy(Space.Xs)) {
        Txt(words, OctoType.bodySmall, OctoColors.TextPrimary, maxLines = 3)
        if (detail != null) Txt(detail, OctoType.caption, OctoColors.TextMuted, maxLines = 3)
    }
}

// A name typed in place of a menu row, like a new playlist's or a new
// name for one: Enter or the button saves, Escape goes back to the row.
@Composable
internal fun NameField(value: String, onChange: (String) -> Unit, placeholder: String, action: String, save: () -> Unit, cancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.L, vertical = Space.S), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.M)) {
        GlassField(value, onChange, Modifier.weight(1f), placeholder = placeholder, focusRequester = focus, onSubmit = save, onEscape = cancel)
        GlazeCapsule(null, action, save, lit = true, enabled = value.isNotBlank())
    }
}

// Opens an artist's menu where the pointer is, for a card's right click:
// `MediaCard(..., onMenu = artistMenu(app, artist))`.
@Composable
fun artistMenu(app: AppState, artist: Artist, outside: Boolean = false): () -> Unit {
    val pointer = LocalPointer.current
    return { app.popups.showAt(pointer.point) { close -> ArtistMenu(app, artist.id, artist.name, artist.starred, close, outside) } }
}

// Opens a playlist's menu where the pointer is, for a row's right click:
// `Modifier.onRightClick(playlistMenu(app, playlist))`.
@Composable
fun playlistMenu(app: AppState, playlist: Playlist): () -> Unit {
    val pointer = LocalPointer.current
    return { app.popups.showAt(pointer.point) { close -> PlaylistMenu(app, playlist, close) } }
}

// Picks a playlist to add songs to, or makes a new one with them: the
// playlists added to lately first, then the rest the listener can add to.
// The songs are gathered only once a playlist is chosen. When some are on
// it already, the chooser turns into the question of what to add. With
// `start`, it adds to that playlist at once, as "Add to last playlist" does.
//
// The playlists come in their groups (PickerGroups): up to three added to
// lately, then those in no folder A to Z, then each folder's under its
// path, then Octo's library upkeep lists. For songs found online
// (`forFind`) the upkeep lists that refuse them are left out.
@Composable
fun ColumnScope.PlaylistChooser(app: AppState, songs: suspend () -> List<Song>, close: () -> Unit, start: Playlist? = null, forFind: Boolean = false, back: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf<AddQuestion?>(null) }
    // The playlist being checked, while the server is asked what it holds.
    var adding by remember { mutableStateOf(start) }
    suspend fun gathered(): List<Song> = try {
        songs()
    } catch (e: SubsonicException) {
        emptyList()
    }
    fun pick(playlist: Playlist) {
        adding = playlist
        app.scope.launch {
            val question = app.checkAdd(playlist, gathered())
            if (question == null) close() else asking = question
            adding = null
        }
    }
    LaunchedEffect(start) { start?.let(::pick) }
    asking?.let { question ->
        AddAgainMenu(app, question, close) { asking = null }
        return
    }
    MenuBack("Add to playlist", back)
    adding?.let {
        MenuRow("Adding to ${it.name}", {}, OctoIcons.AddToPlaylist, enabled = false)
        return
    }
    if (naming) {
        val create = {
            if (name.isNotBlank()) {
                close()
                app.scope.launch { app.newPlaylistWith(name, gathered()) }
            }
        }
        NameField(name, { name = it }, "Playlist name", "Create", create) { naming = false }
    } else {
        MenuRow("New playlist", { naming = true }, OctoIcons.AddToLibrary)
    }
    val recent = app.lastPlaylists().filterNot { it.octoImport }
    val addable = app.playlists.filter { app.access(it).add && !it.octoImport }
    val groups = PickerGroups.build(
        addable,
        id = { it.id },
        placeKey = { it.id },
        name = { it.name },
        upkeep = { it.octoUpkeep },
        refusesFind = ::refusesFinds,
        recentIds = recent.map { it.id },
        tree = app.folderTree.takeIf { app.playlistFoldersOffered },
        forFind = forFind,
    )
    groups.forEach { group ->
        MenuSeparator()
        // A group's heading sits close to its own playlists, further from
        // the group above.
        group.title?.let {
            Txt(it, OctoType.label, OctoColors.TextSecondary, Modifier.padding(start = Space.Xl, end = Space.Xl, top = Space.L - Space.Xxs, bottom = Space.Xxs).semantics { heading() })
        }
        group.items.forEach { playlist ->
            MenuRow(playlist.name, { pick(playlist) }, detail = "${playlist.songCount}", leading = {
                PlaylistPicture(app, playlist, Modifier.size(FrameSize.MenuArt), Corner.ArtSShape)
            })
        }
    }
}

// Asks what to add when some of the songs are on the playlist already: only
// the new ones (when there are some), all of them anyway, or nothing. It is
// the chooser's own page, and the menu a drop on a playlist opens.
@Composable
fun ColumnScope.AddAgainMenu(app: AppState, question: AddQuestion, close: () -> Unit, back: (() -> Unit)? = null) {
    if (back != null) MenuBack(question.playlist.name, back)
    Question(question.words)
    if (question.plan.offersNewOnly) MenuRow(ADD_NEW_ONES, { app.addSongsToPlaylist(question.playlist, question.fresh); close() }, OctoIcons.AddToPlaylist)
    MenuRow(addAgainChoice(question.plan), { app.addSongsToPlaylist(question.playlist, question.all); close() }, OctoIcons.AddToPlaylist)
    MenuRow("Cancel", close, OctoIcons.Close)
}

// Adds songs dropped on a playlist: straight in when none are there yet,
// else the question opens where they were dropped. Only playlists the
// listener can add to take songs; a drop on another's says so in the notice line.
fun addDroppedSongs(app: AppState, playlist: Playlist, songs: List<Song>, at: IntOffset) =
    app.addToPlaylistChecked(playlist, songs) { question -> app.popups.showAt(at) { close -> AddAgainMenu(app, question, close) } }

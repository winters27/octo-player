package app.winters.octo.desktop.ui

import app.winters.octo.ui.family.REMOVE_FROM_MY_LIBRARY
import app.winters.octo.ui.family.REQUEST_A_COPY
import app.winters.octo.ui.family.SAVED
import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.STREAM_ONLY_NOTE
import app.winters.octo.ui.downloads.FIND_SONGS
import app.winters.octo.health.DELETE_FROM_DISK
import app.winters.octo.desktop.songfix.ADMIN_ACTION_EDIT_TAGS
import app.winters.octo.desktop.songfix.ADMIN_ACTION_FIX_COVER
import app.winters.octo.desktop.songfix.ADMIN_ACTION_MOVE_TO_TRASH
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.ui.upgrade.FIND_HIGHER_QUALITY

// What each menu offers, and in which groups, worked out apart from how the
// rows are drawn so the choices can be checked without a window. Every menu
// runs in the same order: playing, keeping, going somewhere, looking into
// it, and last, what takes something away.

// Where a song menu was opened, for the removal it offers at the bottom.
sealed interface SongPlace {
    // Any list that is not a playlist or the queue: the library, search,
    // an album or an artist.
    data object Library : SongPlace

    // A playlist's page. `positions` are the picked rows' places in the
    // playlist's own order, counted from 0, as the server removes them.
    data class Playlist(val id: String, val positions: List<Int>) : SongPlace

    // The queue. `keys` are the picked entries' queue keys.
    data class Queue(val keys: List<Long>) : SongPlace
}

enum class SongAction {
    Play, PlayNext, AddToQueue, StartRadio, DiscoveryRadio,
    AddToLibrary, OutsideNote, RequestCopy, AddToLastPlaylist, AddToPlaylist, Favourite, Rate, KeepOffline, FindFlac,
    GoToAlbum, GoToArtist, ShowInFolder,
    Details, FixSong, FindSongs,
    EditTags, FixCoverArt,
    Move,
    RemoveFromPlaylist, RemoveFromQueue,
    RemoveFromMyLibrary, MoveToTrash, DeleteFromDisk,
}

// The song menu's rows in their groups. A radio and the details are for
// one song; so are Go to album and Go to artist. In the queue, playing
// and queueing give way to the queue's own rows (play now, move), since
// they would play or queue the songs a second time. Songs found online
// (`outside`) are not in the library, so they cannot be favourites or be
// rated. They can open albums and artists by ID. Where the server can fetch them
// (`canAdd`) they can be added to it. A playlist's songs can come out of
// it when the listener may change it (`ownsPlaylist`), and be moved only
// when it keeps the order the listener sets (`movesInPlaylist`; a family
// playlist does not).
// `lastPlaylist` is whether there is a playlist added to lately, offered
// first among the ways to keep the songs. Show in folder needs the server
// to have said which folder the song is in (`inFolder`). Find higher
// quality needs an Octo server that can look for a better copy and a
// picked library song of a kind that loses detail (`canUpgrade`); a song
// found online has no file to replace. Find songs, which runs one song's
// search again on the server's download sources to pick the copy, needs an
// Octo server that keeps a log of its downloads (`canFind`). Delete from
// disk needs an Octo server that lets this user (an admin) take files off
// its disk (`canDelete`), and is last of all, asked first. In a family, a
// member who asks for copies gets Request a copy beside the add, for one
// song found online (`canRequest`), and a managed member can take library
// songs out of their own library (`canRemoveFromMine`).
fun songMenuActions(
    count: Int,
    place: SongPlace,
    outside: Boolean = false,
    ownsPlaylist: Boolean = false,
    movesInPlaylist: Boolean = ownsPlaylist,
    lastPlaylist: Boolean = false,
    inFolder: Boolean = false,
    canAdd: Boolean = false,
    canUpgrade: Boolean = false,
    canFind: Boolean = false,
    canDelete: Boolean = false,
    canRequest: Boolean = false,
    canRemoveFromMine: Boolean = false,
    // Library songs can be kept on this computer to play offline.
    canKeep: Boolean = false,
    // Whether any of the songs can go in a playlist: all but songs found
    // online on a server without octoPlaylistSongs, which would drop them.
    outsideToPlaylists: Boolean = true,
    discoveryRadio: Boolean = false,
    canFix: Boolean = false,
    canEditTags: Boolean = false,
    canFixCover: Boolean = false,
    canMoveToTrash: Boolean = false,
    // What an add on a song found online does for this account; None puts
    // the note saying why in the add's place.
    outsideAdd: OutsideAdd = OutsideAdd.Download,
    // Whether the server saves songs found online: Find higher quality and
    // Find songs fetch copies, so they are left out while it does not.
    savesOutside: Boolean = true,
    canOpenOutsideAlbum: Boolean = false,
    canOpenOutsideArtist: Boolean = false,
): List<List<SongAction>> {
    val one = count == 1
    val toPlaylists = !outside || outsideToPlaylists
    val removable = place is SongPlace.Playlist && ownsPlaylist && place.positions.isNotEmpty()
    val movable = removable && movesInPlaylist
    val groups = listOf(
        if (place is SongPlace.Queue) {
            listOfNotNull(
                SongAction.StartRadio.takeIf { one },
                SongAction.DiscoveryRadio.takeIf { one && discoveryRadio },
            )
        } else {
            listOfNotNull(
                SongAction.Play,
                SongAction.PlayNext,
                SongAction.AddToQueue,
                SongAction.StartRadio.takeIf { one },
                SongAction.DiscoveryRadio.takeIf { one && discoveryRadio },
            )
        },
        listOfNotNull(
            SongAction.AddToLibrary.takeIf { outside && canAdd && outsideAdd != OutsideAdd.None },
            SongAction.OutsideNote.takeIf { outside && canAdd && outsideAdd == OutsideAdd.None },
            SongAction.RequestCopy.takeIf { one && outside && canRequest && outsideAdd != OutsideAdd.None },
            SongAction.AddToLastPlaylist.takeIf { lastPlaylist && toPlaylists },
            SongAction.AddToPlaylist.takeIf { toPlaylists },
            SongAction.Favourite.takeIf { !outside },
            SongAction.Rate.takeIf { !outside },
            SongAction.KeepOffline.takeIf { canKeep && !outside },
            SongAction.FindFlac.takeIf { canUpgrade && !outside && savesOutside },
        ),
        if (one) listOfNotNull(
            SongAction.GoToAlbum.takeIf { !outside || canOpenOutsideAlbum },
            SongAction.GoToArtist.takeIf { !outside || canOpenOutsideArtist },
            SongAction.ShowInFolder.takeIf { !outside && inFolder },
        ) else emptyList(),
        listOfNotNull(
            SongAction.Details.takeIf { one },
            SongAction.FixSong.takeIf { one && canFix },
            SongAction.FindSongs.takeIf { one && canFind && savesOutside },
        ),
        listOfNotNull(
            SongAction.EditTags.takeIf { one && canEditTags && !outside },
            SongAction.FixCoverArt.takeIf { one && canFixCover && !outside },
        ),
        listOfNotNull(SongAction.Move.takeIf { movable }),
        listOfNotNull(
            SongAction.RemoveFromPlaylist.takeIf { removable },
            SongAction.RemoveFromQueue.takeIf { place is SongPlace.Queue && place.keys.isNotEmpty() },
            SongAction.RemoveFromMyLibrary.takeIf { canRemoveFromMine && !outside },
            SongAction.MoveToTrash.takeIf { canMoveToTrash && !outside },
            SongAction.DeleteFromDisk.takeIf { canDelete && !canMoveToTrash && !outside },
        ),
    )
    return groups.filter { it.isNotEmpty() }
}

// A song row's words. `starred` is whether every picked song is a
// favourite; `last` is the name of the playlist added to last. `addLabel`
// is a family plan's word for adding a song found online ("Save"), which
// then reads "Remove from Saved" once every picked song is saved.
fun songActionLabel(
    action: SongAction,
    starred: Boolean,
    last: String? = null,
    addLabel: String? = null,
    kept: Boolean = false,
    fixLabel: String = SongFixWords.MENU_ROW,
): String = when (action) {
    SongAction.Play -> "Play"
    SongAction.PlayNext -> "Play next"
    SongAction.AddToQueue -> "Add to queue"
    SongAction.StartRadio -> "Start radio"
    SongAction.DiscoveryRadio -> "Discovery radio"
    SongAction.AddToLibrary -> when {
        addLabel == null -> "Add to your library"
        starred -> "Remove from $SAVED"
        else -> addLabel
    }
    SongAction.OutsideNote -> STREAM_ONLY_NOTE
    SongAction.RequestCopy -> REQUEST_A_COPY
    SongAction.AddToLastPlaylist -> "Add to last playlist: ${last.orEmpty()}"
    SongAction.AddToPlaylist -> "Add to playlist"
    SongAction.Favourite -> if (starred) "Remove from favorites" else "Add to favorites"
    SongAction.Rate -> "Rate"
    SongAction.KeepOffline -> if (kept) "Remove download" else "Download"
    SongAction.FindFlac -> FIND_HIGHER_QUALITY
    SongAction.GoToAlbum -> "Go to album"
    SongAction.GoToArtist -> "Go to artist"
    SongAction.ShowInFolder -> "Show in folder"
    SongAction.Details -> "Song details"
    SongAction.FixSong -> fixLabel
    SongAction.FindSongs -> FIND_SONGS
    SongAction.EditTags -> ADMIN_ACTION_EDIT_TAGS
    SongAction.FixCoverArt -> ADMIN_ACTION_FIX_COVER
    SongAction.Move -> "Move"
    SongAction.RemoveFromPlaylist -> "Remove from this playlist"
    SongAction.RemoveFromQueue -> "Remove from the queue"
    SongAction.RemoveFromMyLibrary -> REMOVE_FROM_MY_LIBRARY
    SongAction.MoveToTrash -> ADMIN_ACTION_MOVE_TO_TRASH
    SongAction.DeleteFromDisk -> DELETE_FROM_DISK
}

// "3 stars", or nothing for a song not rated yet, as the phone says it.
fun starsLabel(rating: Int): String? = when {
    rating <= 0 -> null
    rating == 1 -> "1 star"
    else -> "$rating stars"
}

// The rating every picked song shares, or null when they differ.
fun sharedRating(ratings: List<Int>): Int? = ratings.distinct().singleOrNull()

enum class CollectionAction {
    Play, Shuffle, PlayNext, AddToQueue, StartRadio, DiscoveryRadio,
    AddToPlaylist, KeepOffline, FindFlac, Favourite,
    Pin, JumpList, MoveToFolder,
    GoToArtist,
    Rename, Duplicate, Export, Public,
    Delete,
}

private val Playing = listOf(CollectionAction.Play, CollectionAction.Shuffle, CollectionAction.PlayNext, CollectionAction.AddToQueue)

// An album's menu. One found online has no favourite heart (on Octo a star
// would download it), no artist page to open and no place in the jump list.
// `jumpList` is whether there is a jump list to pin it to (Windows).
// `lossy` is how many of its songs a FLAC could replace, counted only when
// the server can look for one; 0 leaves the row out.
fun albumMenuActions(
    outside: Boolean = false,
    jumpList: Boolean = false,
    lossy: Int = 0,
    offline: Boolean = false,
    discoveryRadio: Boolean = false,
): List<List<CollectionAction>> = listOf(
    Playing + listOfNotNull(CollectionAction.StartRadio, CollectionAction.DiscoveryRadio.takeIf { discoveryRadio }),
    listOfNotNull(
        CollectionAction.AddToPlaylist,
        CollectionAction.KeepOffline.takeIf { offline && !outside },
        CollectionAction.FindFlac.takeIf { lossy > 0 && !outside },
        CollectionAction.Favourite.takeIf { !outside },
        CollectionAction.JumpList.takeIf { jumpList && !outside },
    ),
    listOfNotNull(CollectionAction.GoToArtist.takeIf { !outside }),
).filter { it.isNotEmpty() }

// An artist's menu: playing them, a radio, and their heart.
fun artistMenuActions(outside: Boolean = false, discoveryRadio: Boolean = false): List<List<CollectionAction>> = listOf(
    Playing + listOfNotNull(CollectionAction.StartRadio, CollectionAction.DiscoveryRadio.takeIf { discoveryRadio }),
    listOfNotNull(CollectionAction.Favourite.takeIf { !outside }),
).filter { it.isNotEmpty() }

// A playlist's menu. An empty one has nothing to play or write to a file.
// Rename, public or private and Delete follow what the listener may do
// (`renames`, `visibility`, `deletes`; a family playlist: rename for a
// manager or its maker, delete for a manager, never public or private).
// Anyone's can be copied into a new one of their own.
// An imported playlist's copy (`imported`) is never renamed, made public or
// private, or deleted here: the server keeps it as the import made it. Move
// to folder (`files`) is for a server that keeps folders and a playlist that
// can be filed (not one of Octo's own lists or its library upkeep lists).
fun playlistMenuActions(
    empty: Boolean = false,
    owns: Boolean = false,
    renames: Boolean = owns,
    visibility: Boolean = owns,
    deletes: Boolean = owns,
    imported: Boolean = false,
    files: Boolean = false,
    offline: Boolean = false,
): List<List<CollectionAction>> = listOf(
    if (empty) emptyList() else Playing,
    listOfNotNull(
        CollectionAction.Pin,
        CollectionAction.MoveToFolder.takeIf { files },
        CollectionAction.KeepOffline.takeIf { offline && !empty },
    ),
    listOfNotNull(
        CollectionAction.Rename.takeIf { renames && !imported },
        CollectionAction.Duplicate,
        CollectionAction.Export.takeIf { !empty },
        CollectionAction.Public.takeIf { visibility && !imported },
    ),
    listOfNotNull(CollectionAction.Delete.takeIf { deletes && !imported }),
).filter { it.isNotEmpty() }

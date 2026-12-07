package app.winters.octo.desktop.search

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.Artist
import app.winters.octo.subsonic.Playlist
import app.winters.octo.subsonic.Song

// One line in the search box's list.
sealed interface OmniItem {
    // A past search, to search again.
    data class Recent(val text: String) : OmniItem

    // Something to do.
    class Run(val command: Command) : OmniItem

    // A song, with the list it came in, so playing it plays on from there.
    data class SongHit(val song: Song, val list: List<Song>, val index: Int, val outside: Boolean) : OmniItem

    data class AlbumHit(val album: Album, val outside: Boolean) : OmniItem

    data class ArtistHit(val artist: Artist, val outside: Boolean) : OmniItem

    data class PlaylistHit(val playlist: Playlist) : OmniItem

    // Every result, on the Search page.
    data class SeeAll(val text: String) : OmniItem
}

// A heading and its lines.
data class OmniSection(val title: String, val items: List<OmniItem>)

// How many of each kind the box shows; See all shows the rest.
private const val SONGS = 6
private const val ARTISTS = 3
private const val ALBUMS = 4
private const val PLAYLISTS = 3
private const val OUTSIDE = 3
private const val COMMANDS_WITH_RESULTS = 3

// Typed first, this asks for commands only.
const val COMMAND_MARK = ">"

// What the box lists for what is typed: with ">" first, the commands that
// match; with nothing typed, the recent searches; otherwise a few commands
// that match, then the library's songs, artists, albums and playlists, what
// the server found online, and a way to see everything. `found` is the
// last answer to the search, kept while a newer one is on its way.
fun omniSections(text: String, found: SearchFound?, commands: List<Command>, recent: List<String>): List<OmniSection> {
    val typed = text.trim()
    if (typed.startsWith(COMMAND_MARK)) {
        val matched = matchCommands(commands, typed.removePrefix(COMMAND_MARK))
        return matched.groupBy { it.group }.map { (group, list) -> OmniSection(group, list.map(OmniItem::Run)) }
    }
    if (typed.isEmpty()) {
        return if (recent.isEmpty()) emptyList() else listOf(OmniSection("Recent searches", recent.map(OmniItem::Recent)))
    }
    return buildList {
        if (typed.length >= 2) {
            val matched = matchCommands(commands, typed).take(COMMANDS_WITH_RESULTS)
            if (matched.isNotEmpty()) add(OmniSection("Commands", matched.map(OmniItem::Run)))
        }
        val library = found?.library
        if (library != null) {
            val songs = library.songs
            if (songs.isNotEmpty()) add(OmniSection("Songs", songs.take(SONGS).mapIndexed { i, song -> OmniItem.SongHit(song, songs, i, outside = false) }))
            if (library.artists.isNotEmpty()) add(OmniSection("Artists", library.artists.take(ARTISTS).map { OmniItem.ArtistHit(it, outside = false) }))
            if (library.albums.isNotEmpty()) add(OmniSection("Albums", library.albums.take(ALBUMS).map { OmniItem.AlbumHit(it, outside = false) }))
            if (library.playlists.isNotEmpty()) add(OmniSection("Playlists", library.playlists.take(PLAYLISTS).map(OmniItem::PlaylistHit)))
        }
        val outside = found?.outside
        if (outside != null && !outside.isEmpty) {
            val songs = outside.songs
            val seenAlbums = HashSet<String>()
            val albums = (outside.albums.take(1) + outside.partAlbums.take(1)).filter { seenAlbums.add(it.id) }
            val outsideItems = buildList<OmniItem> {
                songs.take(OUTSIDE).forEachIndexed { i, song -> add(OmniItem.SongHit(song, songs, i, outside = true)) }
                outside.artists.take(1).forEach { add(OmniItem.ArtistHit(it, outside = true)) }
                albums.forEach { add(OmniItem.AlbumHit(it, outside = true)) }
            }
            if (outsideItems.isNotEmpty()) {
                add(OmniSection("Not in your library", outsideItems))
            }
        }
        if (found != null) add(OmniSection("", listOf(OmniItem.SeeAll(typed))))
    }
}

// Whether the box is open, and which line the keyboard is on (counted
// down the whole list, headings left out).
@Stable
class OmniboxState {
    var open by mutableStateOf(false)
    var highlight by mutableIntStateOf(0)

    // The last full answer, shown while a newer search is on its way.
    var lastFound by mutableStateOf<SearchFound?>(null)

    // Where the field, the list and the rail's search button are in the
    // window, so a click anywhere else closes the list. The button toggles
    // the list itself.
    var field by mutableStateOf(IntRect.Zero)
    var panel by mutableStateOf(IntRect.Zero)
    var trigger by mutableStateOf(IntRect.Zero)

    fun holds(x: Int, y: Int) = listOf(field, panel, trigger).any { it.contains(IntOffset(x, y)) }

    fun move(step: Int, count: Int) {
        if (count == 0) return
        highlight = (highlight + step).mod(count)
    }
}

// Where the list goes for a field at `field`: under it after `gap`, lined
// up with its start, `width` wide but never past the window's right edge
// less `margin`.
fun omniPanelPlace(field: IntRect, width: Int, window: Int, gap: Int, margin: Int): IntRect {
    val fits = (window - field.left - margin).coerceAtLeast(field.width)
    val wide = minOf(width, fits)
    return IntRect(field.left, field.bottom + gap, field.left + wide, field.bottom + gap)
}

// Where the rail's floating field goes: beside the search button, `gap`
// to its right, its top level with the button's.
fun railFieldPlace(trigger: IntRect, gap: Int): IntOffset = IntOffset(trigger.right + gap, trigger.top)

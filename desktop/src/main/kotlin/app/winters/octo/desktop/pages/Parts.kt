package app.winters.octo.desktop.pages

import app.winters.octo.design.WholeTxt
import app.winters.octo.design.LocalReduceMotion
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.desktop.AppState
import app.winters.octo.discovery.albumShareLine
import app.winters.octo.desktop.library.Cover
import app.winters.octo.desktop.library.LibraryIndex
import app.winters.octo.desktop.library.LibraryState
import app.winters.octo.desktop.library.totalLengthText
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.ui.AlbumAddButton
import app.winters.octo.desktop.ui.AlbumMenu
import app.winters.octo.desktop.ui.EmptyLine
import app.winters.octo.desktop.ui.LibraryReadFailed
import app.winters.octo.desktop.ui.LibraryReadHero
import app.winters.octo.desktop.ui.LocalPointer
import app.winters.octo.desktop.ui.MediaCard
import app.winters.octo.desktop.ui.PageSide
import app.winters.octo.desktop.ui.ShelfCardWidth
import app.winters.octo.design.Corner
import app.winters.octo.design.CutTxt
import app.winters.octo.design.DesktopType
import app.winters.octo.design.PageSize
import app.winters.octo.design.Space
import app.winters.octo.design.IconAction
import app.winters.octo.design.IconSize
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.Txt
import app.winters.octo.subsonic.Album
import kotlinx.coroutines.launch

// Shows the library once it has been read, or where reading it has got to.
@Composable
fun WithLibrary(app: AppState, content: @Composable (LibraryIndex) -> Unit) {
    val store = app.library ?: return
    val state by store.state.collectAsState()
    val progress by store.progress.collectAsState()
    when (val s = state) {
        // In from the page's side, where the page's own words start.
        LibraryState.Idle, LibraryState.Loading -> LibraryReadHero(progress, Modifier.padding(horizontal = PageSide))
        is LibraryState.Failed -> LibraryReadFailed(s.message, s.step, s.done, store::load, Modifier.padding(horizontal = PageSide))
        is LibraryState.Ready -> content(s.index)
    }
}

// A shelf of cards that scrolls sideways, with arrows for a mouse wheel
// that only scrolls down.
@Composable
fun <T> Shelf(title: String, items: List<T>, key: (T) -> Any, card: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { (ShelfCardWidth * 3).toPx() }
    val still = LocalReduceMotion.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(title, OctoType.headline, modifier = Modifier.weight(1f))
            IconAction(OctoIcons.Back, "Scroll back", { scope.launch { if (still) state.scrollBy(-step) else state.animateScrollBy(-step) } }, size = 30.dp, iconSize = IconSize.Toolbar, enabled = state.canScrollBackward)
            IconAction(OctoIcons.Forward, "Scroll on", { scope.launch { if (still) state.scrollBy(step) else state.animateScrollBy(step) } }, size = 30.dp, iconSize = IconSize.Toolbar, enabled = state.canScrollForward)
        }
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 0.dp)) {
            items(items, key = key) { item -> Box(Modifier.width(ShelfCardWidth)) { card(item) } }
        }
    }
}

// An album as a card, opening its page, with the album menu on a right click.
@Composable
fun AlbumCard(app: AppState, album: Album, modifier: Modifier = Modifier, outside: Boolean = false, badge: @Composable (() -> Unit)? = null, pictureSide: Dp? = null) {
    val pointer = LocalPointer.current
    MediaCard(
        album.name,
        listOfNotNull(album.displayArtist ?: album.artist.takeIf(String::isNotEmpty), album.year?.takeIf { it > 0 }?.toString()).joinToString(" · ").ifEmpty { null },
        album.coverArt,
        onOpen = { app.navigator.go(Page.Album(album.id)) },
        modifier = modifier,
        online = outside,
        onMenu = { app.popups.showAt(pointer.point) { close -> AlbumMenu(app, album, close, outside) } },
        // An album found online carries the add button where a badge goes.
        badge = badge ?: if (outside) ({ AlbumAddButton(app, album) }) else null,
        note = albumShareLine(album),
        pictureSide = pictureSide,
    )
}

// The top of a page that plays a list: the picture, its name, one quiet
// line of details and then `subtitle` (a playlist's description), and
// Play and Shuffle round at the end of its control line with `extras`
// after them, `control` at its start. Laid out as an album's heading is (EntityHeader), so the
// two pages match.
@Composable
fun ListHeader(
    title: String,
    coverId: String?,
    details: String?,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    subtitle: @Composable (() -> Unit)? = null,
    round: Boolean = false,
    playable: Boolean = true,
    online: Boolean = false,
    extras: @Composable () -> Unit = {},
    // Leads the control line, like the list's filters.
    control: (@Composable () -> Unit)? = null,
    // Draws the name instead of the plain title, like one renamed by clicking it.
    titleContent: (@Composable () -> Unit)? = null,
    // Draws the picture instead of the cover, like a playlist's designed one.
    picture: (@Composable (Modifier) -> Unit)? = null,
) {
    EntityHeader(
        title,
        picture = { modifier ->
            if (picture != null) {
                picture(modifier)
            } else {
                Cover(
                    coverId,
                    modifier,
                    shape = if (round) CircleShape else Corner.ArtLShape,
                    online = online,
                    placeholder = if (round) OctoIcons.Artist else OctoIcons.Album,
                )
            }
        },
        facts = listOfNotNull(details?.let(::Fact)),
        note = subtitle,
        control = control,
        titleContent = titleContent,
    ) {
        // Play and Shuffle stay, greyed, on an empty list, so the line keeps its place.
        PlayAndShuffle(onPlay, onShuffle, enabled = playable)
        extras()
    }
}

// "1 album", "2,500 songs": a count and what it counts, with thousands marked.
fun countText(count: Int, one: String, many: String = one + "s"): String = "%,d %s".format(count, if (count == 1) one else many)

fun songsLine(count: Int, seconds: Int): String =
    listOf(countText(count, "song"), totalLengthText(seconds)).joinToString(" · ")

@Composable
fun NothingHere(title: String, detail: String? = null) = EmptyLine(title, detail)

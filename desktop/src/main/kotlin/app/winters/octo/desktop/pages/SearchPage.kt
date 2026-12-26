package app.winters.octo.desktop.pages

import app.winters.octo.design.RowHeight
import app.winters.octo.design.ControlHeight
import app.winters.octo.desktop.ui.LocalKeyColour
import app.winters.octo.desktop.ui.TableNote
import androidx.compose.foundation.layout.RowScope
import app.winters.octo.design.Spinner
import app.winters.octo.design.GlazeCapsule
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import app.winters.octo.design.SeparatorColor
import app.winters.octo.ui.search.FOUND_OUTSIDE
import app.winters.octo.desktop.search.OnlinePhase
import app.winters.octo.desktop.ui.rowHeightFor
import app.winters.octo.ui.family.TRY_AGAIN
import app.winters.octo.ui.search.LIBRARY_SONGS_SHOWN
import app.winters.octo.ui.search.ONLINE_PLAYLISTS_SHOWN
import app.winters.octo.ui.search.ONLINE_SONGS_SHOWN
import app.winters.octo.ui.search.OutsideLook
import app.winters.octo.ui.search.WAITING_ROWS
import app.winters.octo.ui.search.moreSongsThanShown
import app.winters.octo.ui.search.outsideLine
import app.winters.octo.ui.search.outsideLook
import app.winters.octo.ui.search.songsShown
import app.winters.octo.design.Corner
import app.winters.octo.design.FrameSize
import app.winters.octo.design.PageSize
import app.winters.octo.desktop.ui.PlaylistPicture
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.FitOrElse
import app.winters.octo.design.GlassField
import app.winters.octo.design.GlazeSegments
import app.winters.octo.design.Glyph
import app.winters.octo.design.IconSize
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.design.Space
import app.winters.octo.design.Txt
import app.winters.octo.design.hoverLift
import app.winters.octo.desktop.AppState
import app.winters.octo.desktop.library.Cover
import app.winters.octo.desktop.library.SongColumn
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.desktop.search.SearchFilter
import app.winters.octo.desktop.search.cardShow
import app.winters.octo.desktop.ui.PageSide
import app.winters.octo.desktop.search.SearchFound
import app.winters.octo.desktop.search.SearchState
import app.winters.octo.desktop.ui.ChoiceButton
import app.winters.octo.desktop.ui.FailedLine
import app.winters.octo.desktop.ui.LoadingLine
import app.winters.octo.desktop.ui.LocalBottomRoom
import app.winters.octo.desktop.ui.PageHeader
import app.winters.octo.desktop.ui.SectionTitle
import app.winters.octo.desktop.ui.ShelfCardWidth
import app.winters.octo.desktop.ui.SongTable
import app.winters.octo.desktop.ui.onRightClick
import app.winters.octo.desktop.ui.pagePadding
import app.winters.octo.desktop.ui.playlistMenu
import app.winters.octo.desktop.ui.rememberListState
import app.winters.octo.subsonic.Song

// Search: the same filters as the phone, then the artists, songs, albums
// and playlists, each kind one list with the library's first and, from an
// Octo server that can fetch music, what it found online right after, with
// a "+" to add each song.
@Composable
fun SearchPage(app: AppState, visit: Visit) {
    // How many cards go across is read from the page's own width.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val albumCols = cardColumns(maxWidth)
        val gridSide = gridCardSide(maxWidth, PageSize.Card)
        val fits = CardFits(
            line = cardLineFit(maxWidth),
            albums = albumCols,
            // The Artists filter's circles are the library Artists page's size.
            artists = albumCols,
            lineSide = cardCoverSide(ShelfCardWidth),
            gridSide = gridSide,
        )
        SearchBody(app, visit, fits)
    }
}

@Composable
private fun SearchBody(app: AppState, visit: Visit, fits: CardFits) {
    val model = app.search ?: return
    val list = rememberListState(app.navigator, visit)
    val state = model.state
    val done = state as? SearchState.Done
    val found = done?.found
    val online = done?.online ?: OnlinePhase.Done
    // The songs are a song table like every other list: the library's, then
    // those found online, each row saying which. The rest of the page goes
    // above and below it.
    SongTable(
        app,
        found?.let { tableSongs(it, model.filter) }.orEmpty(),
        listOf(SongColumn.Number, SongColumn.Title, SongColumn.Artist, SongColumn.Album, SongColumn.Favourite, SongColumn.Length),
        list,
        id = "search",
        marksAlways = app.wantsOnline(),
        note = found?.let { songsNote(app, it, model.filter, online) },
        footer = { if (found != null) after(app, found, online, fits) },
    ) {
        // The field itself is at the top of the sidebar, on every page.
        item(key = "filters") {
            PageHeader(
                "Search",
                control = {
                    FitOrElse(
                        { GlazeSegments(SearchFilter.entries, model.filter, { it.label }, model::pick) },
                        { ChoiceButton(SearchFilter.entries, model.filter, { it.label }, model::pick, title = "Show") },
                    )
                },
            )
        }
        when (state) {
            SearchState.Idle -> {
                item(key = "idle") { Txt("Type at least two letters in the search field.", OctoType.bodySmall, OctoColors.TextMuted, Modifier.padding(top = Space.Page)) }
                item(key = "live-radio") { LiveRadioSearchRow(app) }
                topChart(app, model.tops)
            }
            SearchState.Looking -> item(key = "looking") { LoadingLine("Searching") }
            is SearchState.Failed -> item(key = "failed") { FailedLine(state.message, model::again) }
            is SearchState.Done -> {
                if (asksForRadio(model.text)) item(key = "live-radio") { LiveRadioSearchRow(app) }
                before(app, state.found, state.online, fits)
            }
        }
    }
}

// How many cards go across: on the "All" line, at the shelf's card width,
// and in a filter's grid of albums or of artists.
private class CardFits(val line: Int, val albums: Int, val artists: Int, val lineSide: Dp, val gridSide: Dp)

// The space a card keeps around its cover on each side (MediaCard's padding).
private val CardInset = 8.dp

// How many cards All's line holds on a page `width` wide. A card's own inset
// after its cover may sit in the page's margin, so the line counts the covers
// that fit, not their padded boxes.
internal fun cardLineFit(width: Dp): Int = ((width - PageSide * 2 + CardInset) / ShelfCardWidth).toInt().coerceAtLeast(1)

// Whether a search looks for radio, which the Live radio page finds.
fun asksForRadio(text: String): Boolean {
    val words = text.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
    return words.any { it == "radio" || it == "station" || it == "stations" || it == "fm" }
}

private fun seeAll(app: AppState, more: Boolean): String? = if (more && app.search?.filter == SearchFilter.All) "See all" else null

// The songs in the table: "All" shows a few of the library's and a few
// found online, a filter all of both.
private fun tableSongs(found: SearchFound, filter: SearchFilter): List<Song> =
    if (filter == SearchFilter.All) found.library.songs.take(LIBRARY_SONGS_SHOWN) + found.outside.songs.take(ONLINE_SONGS_SHOWN)
    else found.library.songs + found.outside.songs

// Where looking online stands for one kind, by how many of it came back.
private fun look(online: OnlinePhase, wanted: Boolean, count: Int): OutsideLook = outsideLook(
    wanted = wanted,
    looking = online == OnlinePhase.Looking,
    failed = online is OnlinePhase.Failed,
    songs = count,
)

// Whether the server is asked for what it found online at all.
private fun AppState.wantsOnline(): Boolean = connection?.acquires == true && !libraryOnlyNow

// Above the songs: nothing found, or the artists (the library's, then
// those found online, when the library has some) and the songs' heading.
private fun LazyListScope.before(app: AppState, found: SearchFound, online: OnlinePhase, fits: CardFits) {
    val model = app.search ?: return
    val library = found.library
    val outside = found.outside
    if (library.isEmpty && outside.isEmpty && online == OnlinePhase.Done) {
        item(key = "nothing") { NothingHere("Nothing found", "Try other words, or fewer of them.") }
        return
    }
    if (library.artists.isNotEmpty()) {
        val all = model.filter == SearchFilter.All
        val waiting = look(online, app.wantsOnline(), outside.artists.size) == OutsideLook.Looking
        val show = cardShow(library.artists.size, outside.artists.size, fits.line, all, library.moreArtists, waiting)
        item(key = "artists") { SectionTitle("Artists", action = seeAll(app, show.cut)) { model.pick(SearchFilter.Artists) } }
        if (all) {
            val cards = library.artists.take(show.library).map { it to false } + outside.artists.take(show.outside).map { it to true }
            cardLine("artist-cards", cards, show.holes) { (artist, out) -> ArtistCard(app, artist, outside = out, pictureSide = fits.lineSide) }
        } else {
            val look = look(online, app.wantsOnline(), outside.artists.size)
            splitGrid(app, "artist-cards", library.artists, outside.artists, fits.artists, look, "artists", online) { artist, out -> ArtistCard(app, artist, outside = out, pictureSide = fits.gridSide) }
        }
    }
    val songsLook = look(online, app.wantsOnline(), outside.songs.size)
    val shownSongs = model.filter == SearchFilter.All || model.filter == SearchFilter.Songs
    if (shownSongs && songsShown(library.songs.size, songsLook)) {
        val more = moreSongsThanShown(library.songs.size + if (library.moreSongs) 1 else 0, outside.songs.size)
        item(key = "songs-title") { SectionTitle("Songs", action = seeAll(app, more)) { model.pick(SearchFilter.Songs) } }
    }
}

// Below the songs: while the server looks, a line saying so over rows that
// hold the finds' place, or a plain line when it found none or could not be
// asked; then the artist's top songs, the albums (the library's, then those
// found online), the playlists, and artists found online when the library
// has none.
private fun LazyListScope.after(app: AppState, found: SearchFound, online: OnlinePhase, fits: CardFits) {
    val model = app.search ?: return
    val library = found.library
    val outside = found.outside
    val wanted = app.wantsOnline()
    // A page that found nothing anywhere says so once, above.
    if (library.isEmpty && outside.isEmpty && online == OnlinePhase.Done) return
    // A filter that found nothing of its kind still says where the server stands.
    when (model.filter) {
        SearchFilter.Albums -> if (library.albums.isEmpty() && outside.albums.isEmpty() && outside.partAlbums.isEmpty()) {
            outsideLine(app, look(online, wanted, 0), "albums", online, "albums-line")
        }
        SearchFilter.Artists -> if (library.artists.isEmpty() && outside.artists.isEmpty()) {
            outsideLine(app, look(online, wanted, 0), "artists", online, "artists-line")
        }
        SearchFilter.Playlists -> if (library.playlists.isEmpty() && outside.playlists.isEmpty()) {
            outsideLine(app, look(online, wanted, 0), "playlists", online, "playlists-line")
        }
        SearchFilter.All, SearchFilter.Songs -> Unit
    }
    artistTopSongs(app, model.tops)
    val all = model.filter == SearchFilter.All
    val outsideAlbums = outside.partAlbums + outside.albums
    if (library.albums.size + outsideAlbums.size > 0) {
        val albumsLook = look(online, wanted, outsideAlbums.size)
        val show = cardShow(library.albums.size, outsideAlbums.size, fits.line, all, library.moreAlbums, albumsLook == OutsideLook.Looking)
        item(key = "albums") { SectionTitle("Albums", action = seeAll(app, show.cut)) { model.pick(SearchFilter.Albums) } }
        if (all) {
            val cards = library.albums.take(show.library).map { it to false } + outsideAlbums.take(show.outside).map { it to true }
            cardLine("album-cards", cards, show.holes) { (album, out) -> AlbumCard(app, album, outside = out, pictureSide = fits.lineSide) }
        } else {
            splitGrid(app, "album-cards", library.albums, outsideAlbums, fits.albums, albumsLook, "albums", online) { album, out -> AlbumCard(app, album, outside = out, pictureSide = fits.gridSide) }
        }
    }
    val shownOutsidePlaylists = if (all) outside.playlists.take(ONLINE_PLAYLISTS_SHOWN) else outside.playlists
    if (library.playlists.isNotEmpty() || shownOutsidePlaylists.isNotEmpty()) {
        val morePlaylists = library.morePlaylists || (all && outside.playlists.size > ONLINE_PLAYLISTS_SHOWN)
        item(key = "playlists-title") { SectionTitle("Playlists", action = seeAll(app, morePlaylists)) { model.pick(SearchFilter.Playlists) } }
        items(library.playlists, key = { "pl:${it.id}" }) { playlist ->
            Row(
                Modifier.fillMaxWidth().height(44.dp).hoverLift(RoundedCornerShape(8.dp)).onRightClick(playlistMenu(app, playlist)).clickable(role = Role.Button) { app.navigator.go(Page.Playlist(playlist.id)) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlaylistPicture(app, playlist, Modifier.size(FrameSize.PlaylistCover), Corner.ArtSShape)
                Txt(playlist.name, OctoType.bodySmall, modifier = Modifier.weight(1f))
                Txt("${playlist.songCount} songs", OctoType.caption, OctoColors.TextMuted)
            }
        }
        if (shownOutsidePlaylists.isNotEmpty()) {
            if (!all || library.playlists.isNotEmpty()) {
                item(key = "playlists-outside-divider") { OutsideDivider(Modifier.padding(horizontal = 10.dp)) }
            }
            items(shownOutsidePlaylists, key = { "out-pl:${it.id}" }) { playlist ->
                val detail = listOfNotNull(
                    playlist.artist.takeIf(String::isNotBlank),
                    OctoStrings.pGrouped("count.songs", playlist.songCount).takeIf { playlist.songCount > 0 },
                ).joinToString(" · ")
                Row(
                    Modifier.fillMaxWidth().height(44.dp).hoverLift(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { app.navigator.go(Page.Album(playlist.id)) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Cover(playlist.coverArt ?: playlist.id, Modifier.size(FrameSize.PlaylistCover), shape = Corner.ArtSShape, placeholder = OctoIcons.Playlists)
                    Txt(playlist.name, OctoType.bodySmall, modifier = Modifier.weight(1f))
                    if (detail.isNotEmpty()) Txt(detail, OctoType.caption, OctoColors.TextMuted)
                }
            }
        }
    }
    if (library.artists.isEmpty() && outside.artists.isNotEmpty()) {
        val show = cardShow(0, outside.artists.size, fits.line, all, more = false)
        item(key = "out-artists") { SectionTitle("Artists", action = seeAll(app, show.cut)) { model.pick(SearchFilter.Artists) } }
        val cards = outside.artists.take(show.outside)
        if (all) {
            cardLine("out-artist-cards", cards, holes = 0) { ArtistCard(app, it, outside = true, pictureSide = fits.lineSide) }
        } else {
            splitGrid(app, "out-artist-cards", emptyList(), cards, fits.artists, OutsideLook.Found, "artists", online) { artist, _ -> ArtistCard(app, artist, outside = true, pictureSide = fits.gridSide) }
        }
    }
}

// The line in the song table between the library's songs and those found
// online, on the table's columns: its mark in the column of checks and
// pluses, its words where the titles start. While the server looks it has
// a spinner and rows that hold the finds' places; once they are in it
// stays, quietly, over them, so nothing moves.
private fun songsNote(app: AppState, found: SearchFound, filter: SearchFilter, online: OnlinePhase): TableNote? {
    if (filter != SearchFilter.All && filter != SearchFilter.Songs) return null
    if (found.library.isEmpty && found.outside.isEmpty && online == OnlinePhase.Done) return null
    val look = look(online, app.wantsOnline(), found.outside.songs.size)
    val text = outsideLine(look, app.search?.text.orEmpty(), "songs") ?: return null
    val library = if (filter == SearchFilter.All) found.library.songs.take(LIBRARY_SONGS_SHOWN).size else found.library.songs.size
    // Once the finds are in, the note is the divider where they begin.
    return TableNote(
        at = library,
        icon = { if (look != OutsideLook.Found) OutsideMark(look) },
        waiting = if (look == OutsideLook.Looking) WAITING_ROWS else 0,
    ) { if (look == OutsideLook.Found) OutsideDividerWords() else OutsideWords(app, look, text, online) }
}

// A filter's cards in two parts: the library's, then where the finds begin,
// a divider naming them once they are in (no plus: it marks where they
// start, it adds nothing), or the server's state while it looks, could not
// be asked or found none; then the finds.
private fun <T> LazyListScope.splitGrid(
    app: AppState,
    key: String,
    library: List<T>,
    outside: List<T>,
    columns: Int,
    look: OutsideLook,
    kind: String,
    online: OnlinePhase,
    card: @Composable (T, Boolean) -> Unit,
) {
    cardGrid("$key-library", library, columns) { card(it, false) }
    if (look == OutsideLook.Found) {
        if (outside.isNotEmpty()) item(key = "$key-divider") { OutsideDivider(Modifier.padding(start = CardInset, end = CardInset)) }
    } else {
        outsideLine(app, look, kind, online, "$key-line")
    }
    cardGrid("$key-outside", outside, columns) { card(it, true) }
}

// Where the results not in the library begin: their name in quiet small
// words, then a hairline to the end of the row.
@Composable
private fun OutsideDivider(modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(top = Space.L, bottom = Space.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.M),
    ) { OutsideDividerWords() }
}

@Composable
private fun RowScope.OutsideDividerWords() {
    Txt(FOUND_OUTSIDE, OctoType.caption, OctoColors.TextMuted, Modifier.semantics { heading() })
    Box(Modifier.weight(1f).height(FrameSize.Hairline).background(SeparatorColor))
}

// Where a filter's finds would begin, while the server looks, could not be
// asked or found none: the state's line, on its own.
private fun LazyListScope.outsideLine(app: AppState, look: OutsideLook, kind: String, online: OnlinePhase, key: String) {
    val model = app.search ?: return
    val text = outsideLine(look, model.text, kind) ?: return
    item(key = key) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = RowHeight.Regular).padding(horizontal = Space.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.L),
        ) {
            Box(Modifier.size(ControlHeight.S), contentAlignment = Alignment.Center) { OutsideMark(look) }
            OutsideWords(app, look, text, online)
        }
    }
}

// The line's mark: a spinner in the key colour while the server looks, an
// orange sign when it could not be asked, and the search glass when it found
// none. Found finds have the divider instead.
@Composable
private fun OutsideMark(look: OutsideLook) {
    when (look) {
        OutsideLook.Looking -> Spinner(size = 18.dp, color = LocalKeyColour.current)
        OutsideLook.Failed -> Glyph(OctoIcons.Info, size = IconSize.Toolbar, tint = OctoColors.SignalOrange)
        OutsideLook.Found -> Unit
        else -> Glyph(OctoIcons.Search, size = IconSize.Toolbar, tint = OctoColors.TextMuted)
    }
}

// The line's words, said as it changes; Try again right after them when
// the server could not be asked.
@Composable
private fun RowScope.OutsideWords(app: AppState, look: OutsideLook, text: String, online: OnlinePhase) {
    Txt(
        text + ((online as? OnlinePhase.Failed)?.message?.let { ". $it" } ?: ""),
        OctoType.bodySmall,
        when (look) {
            OutsideLook.Failed -> OctoColors.TextPrimary
            OutsideLook.Found -> OctoColors.TextMuted
            else -> OctoColors.TextSecondary
        },
        Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
        maxLines = 2,
    )
    if (look == OutsideLook.Failed) app.search?.let { model -> GlazeCapsule(null, TRY_AGAIN, model::again, height = ControlHeight.M) }
    Spacer(Modifier.weight(1f))
}

// The "All" line: cards at the shelf's width, then empty places of the
// same width held for finds still on their way, so nothing moves when they
// come.
private fun <T> LazyListScope.cardLine(key: String, cards: List<T>, holes: Int, card: @Composable (T) -> Unit) {
    item(key = key) {
        Row(Modifier.fillMaxWidth()) {
            cards.forEach { Box(Modifier.width(ShelfCardWidth)) { card(it) } }
            repeat(holes) { Spacer(Modifier.width(ShelfCardWidth)) }
        }
    }
}

// A filter's cards: every one, `columns` to a row filling the width as the
// Albums page lays them, each row an item of its own.
private fun <T> LazyListScope.cardGrid(key: String, cards: List<T>, columns: Int, card: @Composable (T) -> Unit) {
    val across = columns.coerceAtLeast(1)
    cards.chunked(across).forEachIndexed { index, row ->
        item(key = "$key:$index") {
            Row(Modifier.fillMaxWidth()) {
                row.forEach { Box(Modifier.weight(1f)) { card(it) } }
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

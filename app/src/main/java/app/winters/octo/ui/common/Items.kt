package app.winters.octo.ui.common

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.catalog.AlbumEntity
import app.winters.octo.catalog.ArtistEntity
import app.winters.octo.catalog.TrackEntity
import app.winters.octo.catalog.isFind
import app.winters.octo.design.NowPlayingBars
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoShapes
import app.winters.octo.design.OctoType
import app.winters.octo.health.stackedSubtitle
import app.winters.octo.design.OverArt
import app.winters.octo.design.SelectedFill
import app.winters.octo.design.SelectedRow
import app.winters.octo.design.rememberPressSqueeze
import app.winters.octo.discovery.OnlineAlbum
import app.winters.octo.discovery.OnlineArtist
import app.winters.octo.discovery.albumShareLine
import app.winters.octo.discovery.shownLengthMs
import app.winters.octo.player.SwipeAction
import app.winters.octo.ui.menu.CollectionTarget
import app.winters.octo.ui.menu.LocalSongMenu
import app.winters.octo.ui.menu.SongMenuContext
import kotlinx.coroutines.launch

// What TalkBack says a long press does on any card or row with a menu.
private const val MoreOptions = "More options"

private val RowShape = RoundedCornerShape(12.dp)

// How far song, artist and playlist rows sit from the screen's sides, and a
// picked row's pill closer still, so lists run near the edges.
val ListRowSide = 12.dp
val ListRowPickInset = 4.dp

// A song row's geometry: at least this tall, its cover this big with these
// corners, and this far between its parts.
val SongRowMinHeight = 56.dp
val SongRowCover = 44.dp
val SongRowCoverCorner = 6.dp
val SongRowGap = 12.dp

// Opens the menu on a long press, with a little buzz, floating beside
// what was held. Held down, it gives a little and springs back.
@Composable
private fun Modifier.pressOrHold(haptics: HapticFeedback, spot: PressSpot, onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val squeeze = rememberPressSqueeze(interaction)
    val indication = LocalIndication.current
    val squeezed = graphicsLayer {
        val scale = squeeze.value
        scaleX = scale
        scaleY = scale
    }
    if (onLongClick == null) return squeezed.clickable(interactionSource = interaction, indication = indication, onClick = onClick)
    return squeezed.pressSpot(spot).combinedClickable(
        interactionSource = interaction,
        indication = indication,
        onClick = onClick,
        onLongClickLabel = MoreOptions,
        onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onLongClick()
        },
    )
}

// An album as a picture with its name and artist under it. No card
// outline: the picture carries the edge. A long press opens its menu.
@Composable
fun AlbumCard(album: AlbumEntity, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = 150.dp) {
    val menus = LocalSongMenu.current.collections
    AlbumCard(album.artwork, album.title, album.artist, onClick, { menus.open(CollectionTarget.Album(album.id)) }, modifier, width, outside = false, note = null)
}

// An album on the server, not in the library, drawn the same way with an
// add button on its cover (AlbumAddButton), and, when the library holds
// some of its songs, how many.
@Composable
fun AlbumCard(album: OnlineAlbum, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = 150.dp) =
    AlbumCard(album.artwork, album.title, album.artist, onClick, null, modifier, width, outside = true, note = albumShareLine(album.ownedCount, album.songCount)) {
        AlbumAddButton(album)
    }

@Composable
private fun AlbumCard(
    artwork: String?,
    title: String,
    artist: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier,
    width: Dp?,
    outside: Boolean,
    note: String?,
    add: (@Composable BoxScope.() -> Unit)? = null,
) {
    Column(
        (if (width != null) modifier.width(width) else modifier.fillMaxWidth())
            .pressOrHold(LocalHapticFeedback.current, LocalPressSpot.current, onClick, onLongClick),
    ) {
        Box {
            if (width != null) {
                Artwork(artwork, width, shape = OctoShapes.ArtM, outside = outside)
            } else {
                ArtworkFill(artwork, outside = outside)
            }
            add?.invoke(this)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = OctoColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            artist,
            style = OctoType.caption,
            color = OctoColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (note != null) {
            Text(
                note,
                style = OctoType.caption,
                color = OctoColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// A song as a picture with its title and artist under it, for rows of
// songs. A tap plays; a long press opens the song's menu. A song found
// online says so to TalkBack on its picture, and nothing more by its
// artist.
@Composable
fun SongCard(track: TrackEntity, onClick: () -> Unit) {
    val menu = LocalSongMenu.current
    val faint = isOutOfReach(track)
    Column(
        Modifier
            .width(150.dp)
            .alpha(if (faint) OutOfReachAlpha else 1f)
            .pressOrHold(LocalHapticFeedback.current, LocalPressSpot.current, onClick) { menu.open(track.id) },
    ) {
        Artwork(track.artwork, 150.dp, shape = OctoShapes.ArtM, outside = isOutsideLibrary(track.id))
        Spacer(Modifier.height(8.dp))
        SongTitle(
            track.title,
            explicit = track.explicit == true,
            style = OctoType.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = OctoColors.TextPrimary,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                track.artist,
                style = OctoType.caption,
                color = OctoColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            SourceMark(track)
        }
    }
}

// Marks a song that is not on the phone, so it streams from the server,
// or anything else that lives on the server.
@Composable
internal fun CloudMark(description: String = "Streams from your server", size: Dp = 14.dp) {
    Icon(
        painterResource(OctoIcons.Cloud),
        contentDescription = description,
        tint = OctoColors.TextMuted,
        modifier = Modifier.size(size),
    )
}

// What sits at the start of a song row.
sealed interface SongLead {
    data object Artwork : SongLead
    data class Number(val track: Int?) : SongLead

    // A place in a ranking, then the artwork.
    data class Ranked(val rank: Int) : SongLead
}

// The album a row names. A song found online often has its own title for
// an album, which says nothing new, so that is left off.
fun rowAlbum(track: TrackEntity): String =
    track.album.takeUnless { isFind(track.id) && it.trim().equals(track.title.trim(), ignoreCase = true) }.orEmpty()

// "Artist • Album" under a song's title.
fun songSubtitle(track: TrackEntity): String =
    listOf(track.artist, rowAlbum(track)).filter { it.isNotEmpty() }.joinToString(" • ")

// A song row's status place, at its very end, as wide as the add button, and
// what sits in it: the plus, the arrow or the cloud.
val SongRowStatusWidth = 40.dp
private val AddIconSize = 22.dp
private val StatusIconSize = 18.dp

// The filled arrow and error discs are drawn smaller than the outline cloud,
// so all three carry the same weight in the status place.
private val StatusDiscSize = 15.dp

// The length sits close to the status place, as the number sits close to the title.
private val SongRowStatusGap = 4.dp

// A song row's edges: the status place nearly reaches the page's edge, like
// the page's own More button above it, and a numbered row's star place sits
// in the margin so its number starts where the page's buttons start.
val SongRowEnd = 4.dp
val SongRowNumberedStart = 6.dp

// Before a numbered row's number, the place for the star of the album's most
// popular song; the number takes the rest of the lead.
private val StarSlotWidth = 14.dp
private val StarSize = 12.dp
val SongRowNumberLeadWidth = StarSlotWidth + 20.dp

// The one place a song row says what the song is to the library (RowStatus).
// In a list mixing library songs with finds (`ownership`), an added find's
// check has its moment, then turns into the cloud.
@Composable
private fun StatusPlace(track: TrackEntity, sign: AddSign, ownership: Boolean) {
    val find = isFind(track.id)
    val status = rowStatus(sign, find, track.id in LocalOwnedFinds.current, ownership, isDownloaded(track), track.onPhone)
    Box(Modifier.width(SongRowStatusWidth), contentAlignment = Alignment.Center) {
        when (status) {
            RowStatus.Add -> if (ownership) {
                FindSlotFace(
                    track.id,
                    LocalReduceMotion.current,
                    SongRowStatusWidth,
                    add = { AddToLibraryButton(track, size = SongRowStatusWidth, iconSize = AddIconSize) },
                ) {
                    CloudMark(size = StatusIconSize)
                }
            } else {
                AddToLibraryButton(track, size = SongRowStatusWidth, iconSize = AddIconSize)
            }
            RowStatus.Downloaded -> DownloadedMark(StatusDiscSize)
            RowStatus.Cloud -> CloudMark(size = StatusIconSize)
            RowStatus.Empty -> Unit
        }
    }
}

// A song line; tapping it plays it. `subtitle` is the line under the title,
// for the song the row shows. `trailing` goes after the length, such as a
// drag handle. `menuContext` says what page the row is on, for its menu. In
// a list that picks songs, `selectKey` is the row's key; a tap then picks it
// instead. A swipe right plays it next or adds it to the queue, as Settings
// say, on lists where a swipe does nothing else (`queueSwipe`).
// Every song row has the same places, left to right: the lead (artwork,
// rank, or the star place and number), the title and the line under it,
// the length, then the status place at the very end (the plus, the arrow or
// the cloud, or nothing, always the same width), then the list's own end
// such as a drag handle. In a list that offers adding (`offerAdd`) or mixes
// library songs with finds (`ownership`, an album with songs found online),
// a find gets the plus; elsewhere its artwork says it is not in the library.
// Once a find is in the library, its row becomes the library song's row in
// place: after the check has its moment when that happens in view, or
// straight away when it already had. The swipe and the menu are then the
// library song's, and so is what plays.
@Composable
fun SongRow(
    track: TrackEntity,
    lead: SongLead = SongLead.Artwork,
    subtitle: (TrackEntity) -> String? = ::songSubtitle,
    trailing: (@Composable () -> Unit)? = null,
    menuContext: SongMenuContext = SongMenuContext(),
    selectKey: String = track.id,
    queueSwipe: Boolean = true,
    offerAdd: Boolean = false,
    ownership: Boolean = false,
    highlight: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val swap = if (isFind(track.id)) rememberFindSwap(track.id, offerAdd || ownership, LocalReduceMotion.current) else null
    // The song the row is for now: the library song once a find has become it.
    val song = swap?.library ?: track
    val nowId = LocalNowPlayingId.current.trackId
    val isNow = nowId == track.id || nowId == song.id
    val face: @Composable (TrackEntity) -> Unit = { shown ->
        SongFace(shown, lead, subtitle(shown), trailing, offerAdd, selectKey, isNow, ownership, highlight)
    }
    val menu = LocalSongMenu.current
    val action = menu.swipeAction
    if (queueSwipe && action != SwipeAction.Off) {
        // No swiping while the list is picking songs.
        val selecting = LocalSongSelection.current?.active == true
        QueueSwipe(enabled = !selecting, action = action, onSwiped = {
            when (action) {
                SwipeAction.PlayNext -> menu.quick?.playNext(song.id)
                SwipeAction.AddToQueue -> menu.quick?.addToQueue(song.id)
                SwipeAction.Off -> Unit
            }
        }) {
            SongLine(song, swap, menuContext, selectKey, onClick, songRowStart(lead), face)
        }
    } else {
        SongLine(song, swap, menuContext, selectKey, onClick, songRowStart(lead), face)
    }
}

private fun songRowStart(lead: SongLead): Dp = if (lead is SongLead.Number) SongRowNumberedStart else ListRowSide

// The row around a song: a tap plays it, a long press opens its menu. For a
// find, what it shows fades into the library song it became, in the same
// place and at the same height, so nothing around it moves.
@Composable
private fun SongLine(
    song: TrackEntity,
    swap: FindSwap?,
    menuContext: SongMenuContext,
    selectKey: String,
    onClick: (() -> Unit)?,
    start: Dp,
    face: @Composable (TrackEntity) -> Unit,
) {
    val menu = LocalSongMenu.current
    val haptics = LocalHapticFeedback.current
    val selection = LocalSongSelection.current
    val selecting = selection?.active == true
    val picked = selection?.isPicked(selectKey) == true
    val interaction = remember { MutableInteractionSource() }
    val squeeze = rememberPressSqueeze(interaction)
    val faint = isOutOfReach(song)
    Box(
        Modifier.graphicsLayer {
            // Held down, the row gives a little and springs back.
            val scale = squeeze.value
            scaleX = scale
            scaleY = scale
        },
    ) {
        // A picked song sits in the selected row's pill: the darker pill,
        // lightly tinted with the accent.
        if (picked) SelectedRow(Modifier.matchParentSize().padding(horizontal = ListRowPickInset, vertical = 2.dp), RowShape)
        Box(
            Modifier
                .fillMaxWidth()
                // A tap plays, or picks while the list is picking; a long
                // press opens the song's menu.
                .pressSpot(LocalPressSpot.current)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    onClick = { if (selecting) selection.toggle(selectKey) else onClick?.invoke() },
                    onLongClickLabel = MoreOptions,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu.open(song.id, menuContext.copy(selection = selection, selectKey = selectKey))
                    },
                )
                .semantics {
                    if (selecting) selected = picked
                    customActions = listOf(
                        // Like the swipe, each says so, with an Undo.
                        CustomAccessibilityAction("Play next") {
                            menu.quick?.playNext(song.id)
                            true
                        },
                        CustomAccessibilityAction("Add to queue") {
                            menu.quick?.addToQueue(song.id)
                            true
                        },
                    )
                }
                // At least a row tall; taller when large text needs it.
                .heightIn(min = SongRowMinHeight)
                .padding(start = start, end = SongRowEnd, top = 4.dp, bottom = 4.dp)
                // With no connection, a song that cannot play is drawn faint.
                .alpha(if (faint) OutOfReachAlpha else 1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (swap == null) {
                SelectedFill(picked) { face(song) }
            } else {
                // The find and its check hold still; only the turn into the
                // library song fades.
                AnimatedContent(
                    targetState = song,
                    transitionSpec = { fadeIn(tween(swap.fadeMs)) togetherWith fadeOut(tween(swap.fadeMs)) using null },
                    label = "find to library song",
                    contentKey = { it.id },
                ) { shown -> SelectedFill(picked) { face(shown) } }
            }
        }
    }
}

// What a song row shows, in SongRow's places.
@Composable
private fun SongFace(
    track: TrackEntity,
    lead: SongLead,
    subtitle: String?,
    trailing: (@Composable () -> Unit)?,
    offerAdd: Boolean,
    selectKey: String,
    isNow: Boolean,
    ownership: Boolean = false,
    highlight: Boolean = false,
) {
    val sign = rowAddSign(track.id, LocalAdoptedFinds.current, offerAdd, LocalOwnedFinds.current)
    val picked = LocalSongSelection.current?.isPicked(selectKey) == true
    val playing = LocalNowPlayingId.current.playing
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SongRowGap),
    ) {
        val artwork: @Composable () -> Unit = {
            Box(contentAlignment = Alignment.Center) {
                Artwork(track.artwork, SongRowCover, shape = RoundedCornerShape(SongRowCoverCorner), outside = sign == AddSign.Spoken)
                when {
                    picked -> LeadMark { PickedMark() }
                    isNow -> LeadMark { NowPlayingBars(playing, Modifier.size(16.dp)) }
                }
            }
        }
        when (lead) {
            SongLead.Artwork -> artwork()
            is SongLead.Ranked -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    lead.rank.toString(),
                    style = OctoType.caption,
                    color = OctoColors.TextMuted,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(20.dp),
                )
                artwork()
            }
            is SongLead.Number -> Row(Modifier.width(SongRowNumberLeadWidth), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(StarSlotWidth), contentAlignment = Alignment.CenterEnd) {
                    if (highlight) {
                        Icon(painterResource(OctoIcons.StarFilled), contentDescription = "Most popular", tint = OctoColors.Star, modifier = Modifier.size(StarSize))
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    when {
                        picked -> PickedMark()
                        isNow -> NowPlayingBars(playing, Modifier.size(14.dp))
                        else -> Text(
                            lead.track?.toString() ?: "",
                            style = OctoType.caption,
                            color = OctoColors.TextMuted,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
        SongRowWords(track.title, track.explicit == true, subtitle)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SongRowStatusGap)) {
            LengthSlot(shownLengthMs(track.durationMs, LocalLearnedLengths.current[track.id]))
            StatusPlace(track, sign, ownership)
        }
        trailing?.invoke()
    }
}

// SongRow's places for a list whose songs are not library rows, such as the
// queue or downloads: the cover, the words, the length (none for a list
// that does not know it), the status place (`status`; a list whose songs
// have no library status, such as the queue, passes none and has no place)
// and the list's own end.
@Composable
fun SongRowPlaces(
    artwork: String?,
    title: String,
    explicit: Boolean,
    subtitle: String?,
    lengthMs: Long?,
    modifier: Modifier = Modifier,
    outside: Boolean = false,
    subtitleColor: Color = OctoColors.TextMuted,
    status: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = SongRowMinHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SongRowGap),
    ) {
        Artwork(artwork, SongRowCover, shape = RoundedCornerShape(SongRowCoverCorner), outside = outside)
        SongRowWords(title, explicit, subtitle, subtitleColor)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SongRowStatusGap)) {
            if (lengthMs != null) LengthSlot(lengthMs)
            if (status != null) Box(Modifier.width(SongRowStatusWidth), contentAlignment = Alignment.Center) { status() }
        }
        end?.invoke()
    }
}

// A song row's title and the line under it, taking the room the other places leave.
@Composable
private fun RowScope.SongRowWords(title: String, explicit: Boolean, subtitle: String?, subtitleColor: Color = OctoColors.TextMuted) {
    Column(Modifier.weight(1f)) {
        SongTitle(title, explicit = explicit, style = OctoType.bodySmall, color = OctoColors.TextPrimary)
        if (!subtitle.isNullOrEmpty()) {
            val stacked = answersStack(LocalDensity.current.fontScale)
            Text(if (stacked) stackedSubtitle(subtitle) else subtitle, style = OctoType.caption, color = subtitleColor, maxLines = if (stacked) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun SongRowDownloadedMark() = DownloadedMark(StatusDiscSize)

// A download that could not finish, in the status place: the row is not
// left blank where the others show their arrow.
@Composable
fun SongRowFailedMark() {
    Icon(
        painterResource(OctoIcons.Error),
        contentDescription = null,
        tint = OctoColors.Error,
        modifier = Modifier.size(StatusDiscSize),
    )
}

// Shaded over a row's artwork, so a mark on it reads.
private val LeadShade = Color.Black.copy(alpha = 0.5f)

@Composable
private fun LeadMark(mark: @Composable () -> Unit) {
    Box(Modifier.size(SongRowCover).background(LeadShade, RoundedCornerShape(SongRowCoverCorner)), contentAlignment = Alignment.Center) { OverArt { mark() } }
}

@Composable
private fun PickedMark() {
    Icon(painterResource(OctoIcons.Select), contentDescription = null, tint = OctoColors.TextPrimary, modifier = Modifier.size(22.dp))
}

// A swipe right plays the song next or adds it to the queue: the row
// springs back once it has, with what it did showing behind it on the way.
@Composable
private fun QueueSwipe(enabled: Boolean, action: SwipeAction, onSwiped: () -> Unit, content: @Composable () -> Unit) {
    val swipe = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    SwipeToDismissBox(
        state = swipe,
        enableDismissFromEndToStart = false,
        gesturesEnabled = enabled,
        onDismiss = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onSwiped()
            scope.launch { swipe.reset() }
        },
        backgroundContent = {
            QueueSwipeBackground(swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd, action, RowShape) {
                runCatching { swipe.requireOffset() }.getOrDefault(0f)
            }
        },
    ) {
        // Clear while it moves too: the wash sits only beside the row, so
        // nothing shows through it and the page's glow stays.
        content()
    }
}

// An artist line: round picture, name, album count. A long press opens the
// artist's menu.
@Composable
fun ArtistRow(artist: ArtistEntity, onClick: () -> Unit) {
    val menus = LocalSongMenu.current.collections
    ArtistRow(artist.artwork, artist.name, artist.albumCount, onClick, { menus.open(CollectionTarget.Artist(artist.id)) }, outside = false)
}

// An artist on the server the library lacks, drawn the same way, with the
// not-in-library mark; the album count only when the server knows it.
@Composable
fun ArtistRow(artist: OnlineArtist, onClick: () -> Unit) =
    ArtistRow(artist.artwork, artist.name, artist.albumCount.takeIf { it > 0 }, onClick, null, outside = true)

@Composable
private fun ArtistRow(artwork: String?, name: String, albumCount: Int?, onClick: () -> Unit, onLongClick: (() -> Unit)?, outside: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressOrHold(LocalHapticFeedback.current, LocalPressSpot.current, onClick, onLongClick)
            // At least a row tall; taller when large text needs it.
            .heightIn(min = 64.dp)
            .padding(horizontal = ListRowSide, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Artwork(artwork, 48.dp, shape = CircleShape, outside = outside)
        Column(Modifier.weight(1f)) {
            Text(name, style = OctoType.bodySmall, color = OctoColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (albumCount != null) Text(albums(albumCount), style = OctoType.caption, color = OctoColors.TextMuted)
        }
    }
}

// An artist as a round picture with the name under it, for rows. A long
// press opens the artist's menu.
@Composable
fun ArtistCircle(artist: ArtistEntity, onClick: () -> Unit) {
    val menus = LocalSongMenu.current.collections
    ArtistCircle(artist.artwork, artist.name, onClick, { menus.open(CollectionTarget.Artist(artist.id)) }, outside = false)
}

// An artist on the server, drawn the same way. Not in the library unless
// said otherwise (`outside`), which TalkBack hears; no plus is drawn, since
// an artist is never added, only their music.
@Composable
fun ArtistCircle(artist: OnlineArtist, outside: Boolean = true, onClick: () -> Unit) =
    ArtistCircle(artist.artwork, artist.name, onClick, null, outside = outside)

@Composable
private fun ArtistCircle(artwork: String?, name: String, onClick: () -> Unit, onLongClick: (() -> Unit)?, outside: Boolean) {
    Column(
        Modifier.width(96.dp).pressOrHold(LocalHapticFeedback.current, LocalPressSpot.current, onClick, onLongClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Artwork(artwork, 96.dp, shape = CircleShape, outside = outside)
        Spacer(Modifier.height(8.dp))
        Text(
            name,
            style = OctoType.caption,
            color = OctoColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

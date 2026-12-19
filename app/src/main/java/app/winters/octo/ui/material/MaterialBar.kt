// The bottom of the app in the Material look: the small player docked over
// Material's own navigation bar. It takes the same state and actions as the
// floating glass bar, so the shell never learns which of the two is drawn.
package app.winters.octo.ui.material

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.OctoIcons
import app.winters.octo.playback.NowPlaying
import app.winters.octo.player.LiveStopIcon
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.LocalReduceMotion
import app.winters.octo.ui.common.SongTitle
import app.winters.octo.ui.common.isOutsideLibrary
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.nav.BarActions
import app.winters.octo.ui.nav.nowPlayingState
import app.winters.octo.ui.nav.nowPlayingWords
import app.winters.octo.ui.output.CastingMark

private val WideDockMaxWidth = 560.dp
private val WideBottomGap = 12.dp
private val PortraitDockShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
private val WideDockShape = RoundedCornerShape(24.dp)
private val ArtShape = RoundedCornerShape(10.dp)

@Composable
private fun isWideDock(): Boolean {
    val config = LocalConfiguration.current
    return config.screenWidthDp >= 600 || (config.screenWidthDp > config.screenHeightDp && config.screenHeightDp < 500)
}

@Composable
private fun isCompactHeight(): Boolean = LocalConfiguration.current.screenHeightDp < 500

@Composable
private fun navBarHeight(): Dp = with(LocalDensity.current) {
    if (isCompactHeight()) {
        56.dp
    } else {
        maxOf(80.dp, 64.dp + MaterialTheme.typography.labelMedium.lineHeight.toDp())
    }
}

@Composable
private fun miniPlayerHeight(): Dp = with(LocalDensity.current) {
    val words = MaterialTheme.typography
    maxOf(64.dp, words.titleSmall.lineHeight.toDp() + words.bodySmall.lineHeight.toDp() + 24.dp)
}

@Composable
fun materialDockHeight(): Dp = navBarHeight() + miniPlayerHeight() + if (isWideDock()) WideBottomGap else 0.dp

class MaterialTab(@DrawableRes val icon: Int, @DrawableRes val selectedIcon: Int, val label: String, val mark: String?)

@Composable
fun MaterialBar(
    tabs: List<MaterialTab>,
    selected: Int,
    now: NowPlaying,
    progress: () -> Float,
    actions: BarActions,
    artModifier: Modifier,
    gestures: Modifier,
    follow: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val wide = isWideDock()
    val compactHeight = isCompactHeight()
    val dockShape = if (wide) WideDockShape else PortraitDockShape
    val calm = LocalReduceMotion.current
    val dockModifier = if (wide) {
        modifier
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = WideBottomGap)
            .widthIn(max = WideDockMaxWidth)
            .fillMaxWidth()
            .shadow(4.dp, dockShape)
            .clip(dockShape)
            .background(colors.surfaceContainer)
    } else {
        modifier
            .fillMaxWidth()
            .clip(dockShape)
            .background(colors.surfaceContainer)
            .navigationBarsPadding()
    }
    val navModifier = if (compactHeight) {
        Modifier.fillMaxWidth().height(56.dp)
    } else {
        Modifier.fillMaxWidth().heightIn(min = navBarHeight())
    }
    Column(dockModifier.semantics { isTraversalGroup = true }) {
        if (now.trackId != null) {
            MiniPlayer(
                now = now,
                progress = progress,
                actions = actions,
                artModifier = artModifier,
                modifier = Modifier.then(gestures),
                follow = if (calm) Modifier else follow,
            )
        } else {
            EmptyMiniPlayer(actions)
        }
        NavigationBar(
            containerColor = colors.surfaceContainer,
            windowInsets = WindowInsets(0),
            modifier = navModifier.semantics {
                isTraversalGroup = true
                traversalIndex = 1f
            },
        ) {
            tabs.forEachIndexed { index, tab ->
                val chosen = index == selected
                NavigationBarItem(
                    selected = chosen,
                    onClick = { actions.onSelect(index) },
                    icon = {
                        BadgedBox(badge = { if (tab.mark != null && !chosen) Badge(Modifier.semantics { contentDescription = tab.mark }) }) {
                            Icon(
                                octoIcon(if (chosen) tab.selectedIcon else tab.icon),
                                contentDescription = if (compactHeight) tab.label else null,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    },
                    label = if (compactHeight) null else {
                        {
                            val style = MaterialTheme.typography.labelMedium
                            Text(
                                tab.label,
                                style = style,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyMiniPlayer(actions: BarActions) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .height(miniPlayerHeight())
            .background(colors.surfaceContainerHigh)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 0f
            },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .clickable(role = Role.Button, onClickLabel = "Shuffle your library", onClick = actions.onRoundButton)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Shuffle your library. Tap to play"
                }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(ArtShape)
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    octoIcon(OctoIcons.Shuffle),
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    "Shuffle your library",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Tap to play",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                octoIcon(OctoIcons.Play),
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(26.dp),
            )
        }
        SeamHairline(Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun MiniPlayer(
    now: NowPlaying,
    progress: () -> Float,
    actions: BarActions,
    artModifier: Modifier,
    modifier: Modifier,
    follow: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val live = now.live
    Box(
        modifier
            .fillMaxWidth()
            .height(miniPlayerHeight())
            .background(colors.surfaceContainerHigh)
            .clipToBounds()
            .semantics {
                isTraversalGroup = true
                traversalIndex = 0f
            },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .then(follow)
                .padding(end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(role = Role.Button, onClickLabel = "Open player", onClick = actions.onOpenPlayer)
                    .semantics(mergeDescendants = true) {
                        contentDescription = nowPlayingWords(now)
                        nowPlayingState(now).takeIf(String::isNotEmpty)?.let { stateDescription = it }
                        if (live == null) {
                            customActions = listOf(CustomAccessibilityAction("Previous") { actions.onPrevious(); true })
                        }
                    }
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Artwork(now.artwork, 44.dp, artModifier, shape = ArtShape, outside = isOutsideLibrary(now.trackId))
                    if (now.casting) CastingMark(Modifier.align(Alignment.BottomEnd).padding(2.dp))
                }
                Column(
                    Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    SongTitle(
                        now.title.orEmpty(),
                        explicit = now.explicit,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    val subtitle = now.starting ?: now.artist.orEmpty()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (live != null) {
                            val liveTint = if (now.playWhenReady) colors.primary else colors.onSurfaceVariant
                            Box(Modifier.size(6.dp).clip(CircleShape).background(liveTint))
                            Text(
                                "LIVE",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = liveTint,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        if (subtitle.isNotEmpty()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (live == null) {
                PlayerKey(
                    if (now.isPlaying) OctoIcons.Pause else OctoIcons.Play,
                    if (now.isPlaying) "Pause" else "Play",
                    actions.onPlayPause,
                )
                PlayerKey(OctoIcons.Next, "Next", actions.onNext)
            } else {
                val lineup = live.lineup
                if (lineup.shows) {
                    PlayerKey(OctoIcons.Previous, "Previous station", actions.onPrevious, enabled = lineup.hasPrevious)
                }
                PlayerKey(
                    if (now.playWhenReady) LiveStopIcon else OctoIcons.Play,
                    if (now.playWhenReady) "Stop" else "Play",
                    actions.onPlayPause,
                )
                if (lineup.shows) {
                    PlayerKey(OctoIcons.Next, "Next station", actions.onNext, enabled = lineup.hasNext)
                }
            }
        }
        if (live != null) {
            SeamHairline(Modifier.align(Alignment.BottomCenter))
        } else {
            LinearProgressIndicator(
                progress = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(3.dp),
                color = colors.primary,
                trackColor = colors.outlineVariant.copy(alpha = 0.55f),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
    }
}

@Composable
private fun SeamHairline(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    )
}

@Composable
private fun PlayerKey(@DrawableRes icon: Int, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    IconButton(onClick, Modifier.size(48.dp), enabled = enabled) {
        Icon(octoIcon(icon), contentDescription = label, tint = tint, modifier = Modifier.size(26.dp))
    }
}

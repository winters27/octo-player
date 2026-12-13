// The bottom of the app in the Material look: the small player docked over
// Material's own navigation bar. It takes the same state and actions as the
// floating glass bar, so the shell never learns which of the two is drawn.
package app.winters.octo.ui.material

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.winters.octo.design.OctoIcons
import app.winters.octo.playback.NowPlaying
import app.winters.octo.ui.common.Artwork
import app.winters.octo.ui.common.SongTitle
import app.winters.octo.ui.nav.BarActions

private val BarHeight = 80.dp

@Composable
private fun miniPlayerHeight(): Dp = with(LocalDensity.current) {
    val words = MaterialTheme.typography
    maxOf(64.dp, words.bodyLarge.lineHeight.toDp() + words.bodyMedium.lineHeight.toDp() + 16.dp)
}

@Composable
fun materialDockHeight(): Dp = BarHeight + miniPlayerHeight()

private val DockShape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
private val ArtShape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)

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
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().clip(DockShape).background(colors.surfaceContainer)) {
        AnimatedVisibility(now.trackId != null, enter = expandVertically(), exit = shrinkVertically()) {
            MiniPlayer(now, progress, actions, artModifier, Modifier.then(gestures))
        }
        NavigationBar(containerColor = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { index, tab ->
                val chosen = index == selected
                NavigationBarItem(
                    selected = chosen,
                    onClick = { actions.onSelect(index) },
                    icon = {
                        BadgedBox(badge = { if (tab.mark != null && !chosen) Badge(Modifier.semantics { contentDescription = tab.mark }) }) {
                            Icon(painterResource(if (chosen) tab.selectedIcon else tab.icon), contentDescription = tab.label, modifier = Modifier.size(24.dp))
                        }
                    },
                    label = { Text(tab.label) },
                )
            }
        }
    }
}

@Composable
private fun MiniPlayer(now: NowPlaying, progress: () -> Float, actions: BarActions, artModifier: Modifier, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .fillMaxWidth()
            .height(miniPlayerHeight())
            .clickable(role = Role.Button, onClickLabel = "Open player", onClick = actions.onOpenPlayer),
    ) {
        Row(Modifier.align(Alignment.Center).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(now.artwork, 44.dp, artModifier, shape = ArtShape)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                SongTitle(now.title.orEmpty(), explicit = now.explicit, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                Text(
                    now.starting ?: now.artist.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PlayerKey(if (now.isPlaying) OctoIcons.Pause else OctoIcons.Play, if (now.isPlaying) "Pause" else "Play", actions.onPlayPause)
            PlayerKey(OctoIcons.Next, "Next", actions.onNext)
        }
        LinearProgressIndicator(
            progress = progress,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp).height(2.dp),
            color = colors.primary,
            trackColor = colors.outlineVariant,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

@Composable
private fun PlayerKey(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp)) {
        Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(28.dp))
    }
}

package app.winters.octo.diagnostics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.design.raisedPanel
import app.winters.octo.ui.common.FormError
import app.winters.octo.ui.common.FormNote
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.common.softScrollEdges

private val GroupShape = RoundedCornerShape(20.dp)

// The sheet's room in dp, at the size its words are drawn, below which the
// words scroll with the rest. Above it they stay in view.
private const val RoomForWords = 480f

// How tall the soft ends of the settings and the text are.
private val ListFade = 28.dp

// The most of the scrolled room the whole text takes where the words scroll
// with the rest: there is always somewhere else to drag them by.
private const val ShortTextShare = 0.6f

// The details before they go: what they hold and never hold, the settings
// that go with them, and the whole text behind Show everything, in place of
// the settings. The buttons stay in view, and the words with them: only the
// settings or the text scroll. On a short screen, or with large words,
// everything above the buttons scrolls. Share hands the file on and closes
// the sheet; Cancel only closes it. When the file could not be written there
// is no Share, and the text is open to copy.
@Composable
fun BugDetailsSheet(details: GatheredDetails?, onShare: () -> Unit, onDismiss: () -> Unit) {
    // The last details stay drawn while the sheet slides away.
    var last by remember { mutableStateOf(details) }
    LaunchedEffect(details) { if (details != null) last = details }
    GlassSheet(visible = details != null, onDismiss = onDismiss, scrolls = false) {
        val shown = details ?: last ?: return@GlassSheet
        val written = shown.file != null
        var open by remember(shown) { mutableStateOf(!written) }
        // A sheet is at most 70% of the screen tall.
        val roomy = LocalConfiguration.current.screenHeightDp * 0.7f / LocalDensity.current.fontScale >= RoomForWords
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (roomy) {
                Words(written, shown.notReady)
                Box(Modifier.weight(1f, fill = false)) {
                    if (open) WholeText(shown.text) else SettingsList(shown.settings, scrolls = true)
                }
                Disclosure(open) { open = !open }
            } else {
                val scroll = rememberScrollState()
                BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                    val textRoom = maxHeight * ShortTextShare
                    Column(Modifier.softScrollEdges(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Words(written, shown.notReady)
                        if (open) {
                            Box(Modifier.heightIn(max = textRoom)) { WholeText(shown.text) }
                        } else {
                            SettingsList(shown.settings, scrolls = false)
                        }
                        Disclosure(open) { open = !open }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(BugDetailsWords.CANCEL, onDismiss, Modifier.weight(1f), size = ButtonSize.Medium)
                if (written) {
                    AccentButton(BugDetailsWords.SHARE, {
                        onShare()
                        onDismiss()
                    }, Modifier.weight(1f), size = ButtonSize.Medium)
                }
            }
        }
    }
}

// What the details hold and never hold, and what went wrong with them.
@Composable
private fun Words(written: Boolean, notReady: Boolean) {
    Text(BugDetailsWords.HEADING, style = OctoType.headline, color = OctoColors.TextPrimary)
    Text(BugDetailsWords.paragraphOne(BugDetailsWords.DEVICE_ANDROID), style = OctoType.bodySmall, color = OctoColors.TextSecondary)
    Text(BugDetailsWords.PARAGRAPH_TWO, style = OctoType.bodySmall, color = OctoColors.TextSecondary)
    if (!written) FormError(BugDetailsWords.CANNOT_WRITE)
    if (notReady) FormNote(BugDetailsWords.NOT_READY)
}

// The settings that go, name on the left and value on the right, on a
// raised group. With `scrolls` it scrolls in the room it has, its cut ends
// soft; without, it stands as tall as its rows.
@Composable
private fun SettingsList(rows: List<Pair<String, String>>, scrolls: Boolean) {
    val scroll = rememberScrollState()
    Column(
        Modifier
            .fillMaxWidth()
            .raisedPanel(GroupShape)
            .then(if (scrolls) Modifier.softScrollEdges(scroll, fade = ListFade).verticalScroll(scroll) else Modifier)
            .padding(vertical = 4.dp),
    ) {
        rows.forEach { (name, value) ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(name, style = OctoType.bodySmall, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f))
                Text(value, style = OctoType.bodySmall, color = OctoColors.TextSecondary, textAlign = TextAlign.End)
            }
        }
    }
}

// The whole text, line by line, in a fixed-width face, to read or select.
@Composable
private fun WholeText(text: String) {
    val lines = remember(text) { text.split('\n') }
    val list = rememberLazyListState()
    SelectionContainer {
        LazyColumn(
            Modifier.fillMaxWidth().raisedPanel(GroupShape).padding(horizontal = 14.dp, vertical = 10.dp).softScrollEdges(list, fade = ListFade),
            state = list,
        ) {
            items(lines) { line ->
                Text(line, style = OctoType.caption.copy(fontFamily = FontFamily.Monospace), color = OctoColors.TextSecondary)
            }
        }
    }
}

// Show everything, with a chevron that turns down while the text is open.
@Composable
private fun Disclosure(open: Boolean, toggle: () -> Unit) {
    val turn by animateFloatAsState(if (open) 90f else 0f, label = "disclosure")
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(octoIcon(OctoIcons.Chevron), contentDescription = null, tint = OctoColors.TextMuted, modifier = Modifier.size(16.dp).rotate(turn))
        Text(BugDetailsWords.SHOW_EVERYTHING, style = OctoType.body, color = OctoColors.TextPrimary)
    }
}

// A member's Getting started checklist on the phone's Family page: each step with its mark (done,
// the one to do now, or later), the current step's words and its one button, and "Hide these
// steps" under them. Once only the device step is left it folds to one line that opens the
// sign-in code, with a close button that hides the checklist for this account on this phone.
package app.winters.octo.ui.family

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.ui.common.QuietIconAction
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.settings.rows.SettingsGroup

const val START_CARD_TAG = "family-start"
const val START_ACTION_TAG = "family-start-action"
const val START_HIDE_TAG = "family-start-hide"

@Composable
fun GettingStartedCard(start: GettingStarted, onMusic: () -> Unit, onDevices: () -> Unit, onHide: () -> Unit) {
    SettingsGroup(Modifier.padding(vertical = 8.dp).testTag(START_CARD_TAG)) {
        if (start.collapsed) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Button, onClick = onDevices)
                        .padding(vertical = 8.dp)
                        .testTag(START_ACTION_TAG),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(octoIcon(OctoIcons.QrCode), contentDescription = null, tint = OctoColors.Accent, modifier = Modifier.size(18.dp))
                    Text(start.collapsedLine, style = OctoType.bodySmall, color = OctoColors.TextPrimary, modifier = Modifier.weight(1f))
                }
                QuietIconAction(OctoIcons.Close, GETTING_STARTED_HIDE, onHide, Modifier.testTag(START_HIDE_TAG), iconSize = 18.dp, tint = OctoColors.TextMuted)
            }
        } else {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                start.items.forEach { item ->
                    StartRow(item, current = item == start.current, onAction = if (item.step == StartStep.Devices) onDevices else onMusic)
                }
                Text(
                    GETTING_STARTED_HIDE,
                    style = OctoType.caption,
                    color = OctoColors.TextMuted,
                    modifier = Modifier.clickable(role = Role.Button, onClick = onHide).padding(vertical = 6.dp).testTag(START_HIDE_TAG),
                )
            }
        }
    }
}

@Composable
private fun StartRow(item: StartItem, current: Boolean, onAction: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StartMark(item.done, current)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                item.title,
                style = OctoType.body,
                color = if (item.done || current) OctoColors.TextPrimary else OctoColors.TextSecondary,
                modifier = if (item.done) Modifier.semantics { contentDescription = listOf(GETTING_STARTED_DONE, item.title).joinToString(SPACE) } else Modifier,
            )
            if (current) {
                item.detail?.let { Text(it, style = OctoType.bodySmall, color = OctoColors.TextSecondary) }
                item.action?.let {
                    AccentButton(it, onClick = onAction, size = ButtonSize.Small, fill = OctoColors.Accent, modifier = Modifier.padding(top = 2.dp).testTag(START_ACTION_TAG), wrap = true)
                }
            }
        }
    }
}

@Composable
private fun StartMark(done: Boolean, current: Boolean) {
    val side = Modifier.padding(top = 1.dp).size(22.dp)
    when {
        done -> Box(side.background(OctoColors.Accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(octoIcon(OctoIcons.Check), contentDescription = null, tint = OctoColors.OnAccent, modifier = Modifier.size(14.dp))
        }
        current -> Box(side.border(2.dp, OctoColors.Accent, CircleShape))
        else -> Box(side.border(1.5.dp, OctoColors.TextMuted.copy(alpha = 0.5f), CircleShape))
    }
}

private const val SPACE = " "

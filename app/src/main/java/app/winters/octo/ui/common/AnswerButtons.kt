package app.winters.octo.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

// The text size from which two answers no longer fit side by side at half the width each.
internal const val AnswersStackFromScale = 1.5f

// Whether two answers stack at this font scale.
internal fun answersStack(fontScale: Float): Boolean = fontScale >= AnswersStackFromScale

// A question's two answers: side by side at half the width each, and at large text one above the
// other at the full width, in the same order, so neither label is cut to an ellipsis. Each is
// drawn with the modifier it is given.
@Composable
fun AnswerButtons(
    modifier: Modifier = Modifier,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (answersStack(LocalDensity.current.fontScale)) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier.height(IntrinsicSize.Min), verticalAlignment = verticalAlignment, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            first(Modifier.weight(1f).fillMaxHeight())
            second(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

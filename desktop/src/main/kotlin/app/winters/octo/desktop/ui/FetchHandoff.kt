package app.winters.octo.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.winters.octo.desktop.search.FetchPhase
import kotlinx.coroutines.delay

// What a slot that holds a song's "+" shows: the "+" (with its ring), the
// check while it has its moment, then what a library song shows there.
enum class SlotFace { Add, Check, Settled }

// The face a slot moves to. A song already in when the slot first draws is
// settled at once; one that lands while shown has the check first. Landed
// means done with its library copy known (`landed`). If a landed copy is
// later deleted (`!landed` or not Done), the slot returns to Add.
fun nextSlotFace(face: SlotFace?, phase: FetchPhase, landed: Boolean): SlotFace = when {
    phase != FetchPhase.Done || !landed -> SlotFace.Add
    face == null -> SlotFace.Settled
    face == SlotFace.Add -> SlotFace.Check
    else -> face
}

// The face once the check has had its moment.
fun afterCheck(face: SlotFace): SlotFace = if (face == SlotFace.Check) SlotFace.Settled else face

// Follows a slot from the "+" to the check to what a library song shows,
// the check holding for CHECK_MOMENT_MS.
@Composable
fun rememberSlotFace(songId: String, phase: FetchPhase, landed: Boolean): SlotFace {
    var face by remember(songId) { mutableStateOf<SlotFace?>(null) }
    val next = nextSlotFace(face, phase, landed)
    SideEffect { if (next != face) face = next }
    if (next == SlotFace.Check) {
        LaunchedEffect(songId) {
            delay(CHECK_MOMENT_MS)
            face = afterCheck(next)
        }
    }
    return next
}

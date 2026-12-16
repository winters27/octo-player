package app.winters.octo.ui.family

import androidx.compose.foundation.layout.padding
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoTheme
import app.winters.octo.design.OctoType
import androidx.compose.runtime.Composable
import app.winters.octo.connection.Said
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.server.PasswordChange
import app.winters.octo.subsonic.FamilyLinkChoices
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ImportTotals
import app.winters.octo.subsonic.TrickleStatus
import app.winters.octo.ui.imports.GuidePlatform
import app.winters.octo.ui.imports.HeadsUpContent
import app.winters.octo.ui.imports.IMPORT_SERVICE_IDS
import app.winters.octo.ui.imports.ImportStep
import app.winters.octo.ui.imports.KeepCard
import app.winters.octo.ui.imports.KeepCardView
import app.winters.octo.ui.imports.OffReason
import app.winters.octo.ui.imports.ServiceGrid
import app.winters.octo.ui.imports.importGuide
import kotlinx.coroutines.flow.MutableStateFlow
import app.winters.octo.subsonic.FamilyLogin
import app.winters.octo.subsonic.FamilySignInPending
import app.winters.octo.subsonic.FamilySignInStart
import java.time.Instant

// Debug builds only: one of the family and Bring your music sheets and cards with sample data,
// picked by the "state" extra, for looking at on a phone without a family server. Sheets:
// handover, asking, sent, stale, unavailable, loading, error, invite, reset, invite_home_only,
// invite_no_outside, password, remove, remove_typed, remove_working, remove_error, leave,
// leave_typed, leave_error, headsup, headsup_yandex. Cards on a page: login, start,
// start_waiting, start_collapsed, tiles, tiles_picked, keep_ready, keep_approval, keep_asked,
// keep_progress, keep_paused, keep_full, keep_done, keep_stream_only, keep_off:
//   adb shell am start -n app.winters.octo.debug/app.winters.octo.ui.family.SheetPreviewActivity --es state handover
// "w" and "h" (in dp) draw it on a smaller screen inside this one, and
// "font" at a larger text size: --ei w 360 --ei h 640 --ef font 1.5
class SheetPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val state = intent.getStringExtra("state") ?: "handover"
        val key = HandOverBox.newKey()
        val start = FamilySignInStart(
            token = "tok_7Hq2",
            expires = Instant.now().plusSeconds(102).toString(),
            links = FamilyLinkChoices("https://music.example.com/family/signin", "http://192.168.1.20:4533/family/signin"),
            servers = FamilyLinkChoices("https://music.example.com", "http://192.168.1.20:4533"),
        )
        val sheet = when (state) {
            "sent" -> HandOverSheet(id = 1, start = start, key = key, done = "Sent to Studio PC.")
            "stale" -> HandOverSheet(id = 1, start = start.copy(expires = Instant.now().minusSeconds(5).toString()), key = key, stale = true)
            "unavailable" -> HandOverSheet(id = 1, start = start.copy(links = FamilyLinkChoices(null, "http://192.168.1.20:4533/family/signin"), servers = FamilyLinkChoices(null, "http://192.168.1.20:4533"), anywhereAvailable = false), key = key)
            "loading" -> HandOverSheet(id = 1, key = key, loading = true)
            "error" -> HandOverSheet(id = 1, key = key, error = HANDOVER_FAILED)
            else -> HandOverSheet(id = 1, start = start, key = key)
        }
        val inviteLinks = FamilyLinkChoices("https://music.example.com/family/join#invite=tok_sam_7Hq2", "http://192.168.1.20:4533/family/join#invite=tok_sam_7Hq2")
        val invite = when (state) {
            "invite_home_only" -> InviteSheet("Sam", "sam", inviteLinks.anywhere, links = inviteLinks, awayAllowed = false)
            "invite_no_outside" -> InviteSheet("Sam", "sam", inviteLinks.home, links = FamilyLinkChoices(null, inviteLinks.home), anywhereAvailable = false)
            else -> InviteSheet("Sam", "sam", inviteLinks.anywhere, links = inviteLinks, reset = state == "reset")
        }
        val sam = FamilyMember(username = "sam", displayName = "Sam", devices = 2, storageUsedBytes = 3_200_000_000, storageLimitGb = 50)
        val removing = when (state) {
            "remove_typed" -> RemoveSheet(sam, typed = "sam")
            "remove_working" -> RemoveSheet(sam, typed = "sam", working = true)
            "remove_error" -> RemoveSheet(sam, typed = "sam", error = Said { OctoStrings.t("family.remove.busy") })
            else -> RemoveSheet(sam)
        }
        val leaving = when (state) {
            "leave_typed" -> LeaveSheet("sam", "Brandon", typed = "Sam")
            "leave_error" -> LeaveSheet("sam", "Brandon", typed = "sam", error = Said { OctoStrings.t("family.leave.refused") })
            else -> LeaveSheet("sam", "Brandon", deviceDownloads = true)
        }
        val joined = StartItem(StartStep.Joined, done = true, ownerName = "Brandon")
        val checklist = when (state) {
            "start_waiting" -> GettingStarted(listOf(joined, StartItem(StartStep.Music, false, waiting = 5_573, ownerName = "Brandon"), StartItem(StartStep.Devices, false)))
            "start_collapsed" -> GettingStarted(listOf(joined, StartItem(StartStep.Music, true), StartItem(StartStep.Devices, false)))
            else -> GettingStarted(listOf(joined, StartItem(StartStep.Music, false, ownerName = "Brandon"), StartItem(StartStep.Devices, false)))
        }
        val services = IMPORT_SERVICE_IDS.map { ImportServiceLink(it, it.split('-').joinToString(" ") { word -> word.replaceFirstChar(Char::uppercase) }, "https://www.tunemymusic.com/transfer", "") }
        val heads = ImportStep.HeadsUp(services.first { it.id == if (state == "headsup_yandex") "yandex-music" else "apple-music" }, ImportStep.Choose)
        val totals = ImportTotals(onServer = 88, keepable = 5_573, etaHoursIfAll = 279, spaceUsedBytes = 3_200_000_000, spaceLimitBytes = 50_000_000_000, roomFor = 4_200)
        val keep = when (state) {
            "keep_approval" -> KeepCard.Approval("Brandon")
            "keep_asked" -> KeepCard.Asked("Brandon", "2026-12-15T10:00:00Z")
            "keep_progress" -> KeepCard.Progress(200, 40, 10, false, TrickleStatus(state = "running", perHour = 20, queued = 200))
            "keep_paused" -> KeepCard.Progress(200, 40, 10, true, TrickleStatus(state = "paused", perHour = 20, queued = 200))
            "keep_full" -> KeepCard.Full(totals.copy(spaceUsedBytes = 50_000_000_000), "Brandon")
            "keep_done" -> KeepCard.Done(5_500, 73)
            "keep_stream_only" -> KeepCard.Off(OffReason.StreamOnly, "Brandon")
            "keep_off" -> KeepCard.Off(OffReason.KeepingOff, "Brandon")
            else -> KeepCard.Ready(5_573, totals, 20)
        }
        val login =FamilyLogin("alex", FamilyLinkChoices("https://music.example.com", "http://192.168.1.20:4533"))
        val w = intent.getIntExtra("w", 0)
        val h = intent.getIntExtra("h", 0)
        val font = intent.getFloatExtra("font", 0f)
        setContent {
            val density = LocalDensity.current
            val screen = if (w > 0 && h > 0) Modifier.size(w.dp, h.dp).border(1.dp, Color.White.copy(alpha = 0.4f)) else Modifier.fillMaxSize()
            CompositionLocalProvider(LocalDensity provides if (font > 0f) Density(density.density, font) else density) {
                OctoTheme {
                    Box(screen.background(Brush.verticalGradient(listOf(Color(0xFF2A2140), OctoColors.Background)))) {
                        val actions = PhoneSheetActions(done = ::finish)
                        val page: (@Composable () -> Unit)? = when {
                            state == "login" -> { { LoginCard(login, "https://music.example.com", changePassword = {}, showQr = {}, actions = actions) } }
                            state.startsWith("start") -> { { GettingStartedCard(checklist, {}, {}, {}) } }
                            state.startsWith("keep") -> { { KeepCardView(keep, {}, {}, {}, {}, {}, working = false) } }
                            state == "tiles" || state == "tiles_picked" -> { { ServiceGrid(services, if (state == "tiles_picked") "apple-music" else null, enabled = true) {} } }
                            else -> null
                        }
                        if (page != null) {
                            Column(Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                                Text(YOUR_LOGIN.takeIf { state == "login" } ?: FAMILY, style = OctoType.title, color = OctoColors.TextPrimary, modifier = Modifier.padding(vertical = 16.dp))
                                page()
                            }
                        } else {
                            GlassSheet(visible = true, onDismiss = ::finish, tall = true, scrolls = false) {
                                when (state) {
                                    "invite", "reset", "invite_home_only", "invite_no_outside" -> InviteSheetContent(invite, "https://music.example.com", owner = true, newLink = {}, actions = actions)
                                    "remove", "remove_typed", "remove_working", "remove_error" -> RemoveSheetContent(removing, {}, {}, {}, {}, ::finish)
                                    "leave", "leave_typed", "leave_error" -> LeaveSheetContent(leaving, {}, {}, ::finish)
                                    "headsup", "headsup_yandex" -> HeadsUpContent(importGuide(heads.service, GuidePlatform.Android), heads, ::finish, ::finish)
                                    "asking" -> AskingContent(FamilySignInPending("r_1", "Studio PC", "Windows"), sending = false, allow = ::finish, deny = ::finish)
                                    "password" -> PasswordSheetContent(MutableStateFlow(false), { _, _, answered -> answered(PasswordChange.Changed, "") }, close = ::finish)
                                    else -> HandOverSheetContent(sheet, awayAllowed = true, server = "https://music.example.com", avatarName = "Alex", owner = true, actions = actions)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

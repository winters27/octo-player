package app.winters.octo.ui.family

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.winters.octo.connection.Said
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.LocalThemeWrapper
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.design.material.MaterialAwareTheme
import app.winters.octo.design.material.MaterialKit
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.FamilyLinkChoices
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ImportTotals
import app.winters.octo.subsonic.TrickleStatus
import app.winters.octo.testing.DrawnIcons
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.ui.common.LocalIconVectors
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.imports.BRING_MORE
import app.winters.octo.ui.imports.GuidePlatform
import app.winters.octo.ui.imports.HeadsUpContent
import app.winters.octo.ui.imports.IMPORT_SERVICE_IDS
import app.winters.octo.ui.imports.ImportStep
import app.winters.octo.ui.imports.KeepCard
import app.winters.octo.ui.imports.KeepCardView
import app.winters.octo.ui.imports.OPEN_TUNEMYMUSIC_AGAIN
import app.winters.octo.ui.imports.OffReason
import app.winters.octo.ui.imports.PASTE_A_LIST
import app.winters.octo.ui.imports.SHOW_THE_STEPS
import app.winters.octo.ui.imports.ServiceGrid
import app.winters.octo.ui.imports.StepCard
import app.winters.octo.ui.imports.USE_DOWNLOADED_FILE
import app.winters.octo.ui.imports.importGuide
import app.winters.octo.ui.imports.waitingLine
import app.winters.octo.ui.imports.waitingTitle
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h9000dp-mdpi")
class FamilyImportShotsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val names = mapOf(
        "spotify" to "Spotify", "apple-music" to "Apple Music", "youtube-music" to "YouTube Music", "amazon-music" to "Amazon Music",
        "tidal" to "TIDAL", "deezer" to "Deezer", "qobuz" to "Qobuz", "soundcloud" to "SoundCloud", "pandora" to "Pandora",
        "youtube" to "YouTube", "yandex-music" to "Yandex Music",
    )
    private val services = IMPORT_SERVICE_IDS.map { ImportServiceLink(it, names.getValue(it), "https://www.tunemymusic.com/transfer?mode=$it", names.getValue(it)) }
    private fun service(id: String) = services.first { it.id == id }

    private val sam = FamilyMember(username = "sam", displayName = "Sam", devices = 2, storageUsedBytes = 3_200_000_000, storageLimitGb = 50)
    private val links = FamilyLinkChoices("https://music.example.com/family/join#invite=tok_sam_7Hq2", "http://192.168.1.20:4533/family/join#invite=tok_sam_7Hq2")
    private val invite = InviteSheet("Sam", "sam", links.anywhere, links = links)
    private val totals = ImportTotals(onServer = 88, keepable = 5_573, etaHoursIfAll = 279, spaceUsedBytes = 3_200_000_000, spaceLimitBytes = 50_000_000_000, roomFor = 4_200)

    private fun save(name: String) {
        val file = File("build/shots/family-import/$name.png").apply { parentFile.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(name: String, content: @Composable ColumnScope.() -> Unit) {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        ui.compose.setContent {
            CompositionLocalProvider(
                LocalIconVectors provides { DrawnIcons.of(it) },
                LocalThemeWrapper provides { inner -> MaterialAwareTheme(inner) },
            ) {
            Column(Modifier.fillMaxWidth()) {
                for (theme in ThemeChoice.entries) {
                    ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                        Column(Modifier.fillMaxWidth().background(OctoColors.Background).padding(vertical = 12.dp), content = content)
                    }
                }
                for (light in listOf(false, true)) {
                    val kit = MaterialKit(if (light) lightColorScheme() else darkColorScheme(), light)
                    ProvideOctoTheme(kit.palette, kit) {
                        Column(Modifier.fillMaxWidth().background(OctoColors.Background).padding(vertical = 12.dp), content = content)
                    }
                }
            }
            }
        }
        ui.compose.waitForIdle()
        save(name)
    }

    @Test fun importTiles() = draw("import-01-tiles") { ServiceGrid(services, chosen = null, enabled = true) {} }

    @Test fun importTilesPicked() = draw("import-02-tiles-picked") { ServiceGrid(services, chosen = "apple-music", enabled = true) {} }

    @Test fun importHeadsUpApple() = draw("import-03-headsup-apple") {
        val heads = ImportStep.HeadsUp(service("apple-music"), ImportStep.Choose)
        HeadsUpContent(importGuide(heads.service, GuidePlatform.Android), heads, {}, {})
    }

    @Test fun importHeadsUpYandex() = draw("import-04-headsup-yandex") {
        val heads = ImportStep.HeadsUp(service("yandex-music"), ImportStep.Choose)
        HeadsUpContent(importGuide(heads.service, GuidePlatform.Android), heads, {}, {})
    }

    @Test fun importWaiting() = draw("import-05-waiting") {
        val apple = service("apple-music")
        StepCard(waitingTitle(apple), waitingLine(apple)) {
            AccentButton(USE_DOWNLOADED_FILE, {}, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
            GlazeButton(PASTE_A_LIST, {}, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
            GlazeButton(SHOW_THE_STEPS, {}, Modifier.fillMaxWidth(), size = ButtonSize.Small, wrap = true)
            GlazeButton(OPEN_TUNEMYMUSIC_AGAIN, {}, Modifier.fillMaxWidth(), size = ButtonSize.Small, wrap = true)
        }
    }

    @Test fun importResult() = draw("import-06-result") {
        StepCard(
            OctoStrings.pGrouped("imports.result.title", 5_661),
            OctoStrings.t("imports.result.line", "a" to "88", "b" to "5,573"),
            OctoStrings.t("imports.keep.sent", "approver" to "Brandon"),
        ) { AccentButton(BRING_MORE, {}, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true) }
    }

    private fun keep(name: String, card: KeepCard) = draw(name) { KeepCardView(card, {}, {}, {}, {}, {}, working = false) }

    @Test fun keepReady() = keep("import-07-keep-ready", KeepCard.Ready(5_573, totals, 20))

    @Test fun keepApproval() = keep("import-08-keep-approval", KeepCard.Approval("Brandon"))

    @Test fun keepAsked() = keep("import-09-keep-asked", KeepCard.Asked("Brandon", "2026-12-15T10:00:00Z"))

    @Test fun keepProgress() = keep("import-10-keep-progress", KeepCard.Progress(200, 40, 10, false, TrickleStatus(state = "running", perHour = 20, queued = 200)))

    @Test fun keepPaused() = keep("import-11-keep-paused", KeepCard.Progress(200, 40, 10, true, TrickleStatus(state = "paused", perHour = 20, queued = 200)))

    @Test fun keepFull() = keep("import-12-keep-full", KeepCard.Full(totals.copy(spaceUsedBytes = 50_000_000_000), "Brandon"))

    @Test fun keepDone() = keep("import-13-keep-done", KeepCard.Done(5_500, 73))

    @Test fun keepStreamOnly() = keep("import-14-keep-stream-only", KeepCard.Off(OffReason.StreamOnly, "Brandon"))

    @Test fun keepOff() = keep("import-15-keep-off", KeepCard.Off(OffReason.KeepingOff, "Brandon"))

    private val joined = StartItem(StartStep.Joined, done = true, ownerName = "Brandon")

    @Test fun startMusic() = draw("family-01-start-music") {
        GettingStartedCard(GettingStarted(listOf(joined, StartItem(StartStep.Music, false, ownerName = "Brandon"), StartItem(StartStep.Devices, false))), {}, {}, {})
    }

    @Test fun startWaiting() = draw("family-02-start-waiting") {
        GettingStartedCard(GettingStarted(listOf(joined, StartItem(StartStep.Music, false, waiting = 5_573, ownerName = "Brandon"), StartItem(StartStep.Devices, false))), {}, {}, {})
    }

    @Test fun startCollapsed() = draw("family-03-start-collapsed") {
        GettingStartedCard(GettingStarted(listOf(joined, StartItem(StartStep.Music, true), StartItem(StartStep.Devices, false))), {}, {}, {})
    }

    private fun remove(name: String, sheet: RemoveSheet) = draw(name) { RemoveSheetContent(sheet, {}, {}, {}, {}, {}) }

    @Test fun removeOpen() = remove("family-04-remove", RemoveSheet(sam))

    @Test fun removeTyped() = remove("family-05-remove-typed", RemoveSheet(sam, typed = "sam"))

    @Test fun removeWorking() = remove("family-06-remove-working", RemoveSheet(sam, typed = "sam", working = true))

    @Test fun removeError() = remove("family-07-remove-error", RemoveSheet(sam, typed = "sam", error = Said { OctoStrings.t("family.remove.busy") }))

    private fun leave(name: String, sheet: LeaveSheet) = draw(name) { LeaveSheetContent(sheet, {}, {}, {}) }

    @Test fun leaveOpen() = leave("family-08-leave", LeaveSheet("sam", "Brandon", deviceDownloads = true))

    @Test fun leaveTyped() = leave("family-09-leave-typed", LeaveSheet("sam", "Brandon", typed = "Sam"))

    @Test fun leaveError() = leave("family-10-leave-error", LeaveSheet("sam", "Brandon", typed = "sam", error = Said { OctoStrings.t("family.leave.refused") }))

    private fun inviteShot(name: String, sheet: InviteSheet) = draw(name) {
        InviteSheetContent(sheet, "https://music.example.com", owner = true, newLink = {}, actions = PhoneSheetActions())
    }

    @Test fun inviteBoth() = inviteShot("family-11-invite", invite)

    @Test fun inviteHomeOnly() = inviteShot("family-12-invite-home-only", invite.copy(awayAllowed = false))

    @Test fun inviteNoOutside() = inviteShot("family-13-invite-no-outside", invite.copy(url = links.home, links = FamilyLinkChoices(null, links.home), anywhereAvailable = false))

    @Test fun inviteReset() = inviteShot("family-14-invite-reset", invite.copy(reset = true))
}

package app.winters.octo.ui.signin

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import app.winters.octo.connection.SignInWords
import app.winters.octo.data.SignInError
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.subsonic.FamilyInviteLink
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.gateway.Gateway
import app.winters.octo.testing.DrawnIcons
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.common.LocalIconVectors
import app.winters.octo.ui.family.HandOverSignIn
import app.winters.octo.ui.nav.ServerForm
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

// The sign-in page itself, drawn whole with its own icons on a phone's
// screen, for someone to look at: each state in the themes and the sizes
// that show it best. Runs only when asked for.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class SignInShotsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val harness = JoinHarness()
    private lateinit var vm: SignInViewModel

    @Before
    fun start() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        harness.start()
    }

    @After
    fun stop() {
        if (System.getenv("OCTO_SHOTS") == "1") harness.stop()
    }

    private fun open(theme: ThemeChoice = ThemeChoice.Octo, text: Float = 1f, form: ServerForm? = null) {
        vm = harness.form()
        ui.compose.setContent {
            val density = LocalDensity.current.density
            PageLocals {
                CompositionLocalProvider(LocalIconVectors provides { DrawnIcons.of(it) }, LocalDensity provides Density(density, text)) {
                    ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                        SignInScreen(onBack = {}, onDone = {}, form = form, vm = vm)
                    }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    private fun save(name: String) {
        ui.compose.waitForIdle()
        Thread.sleep(400)
        ui.compose.waitForIdle()
        val file = File("build/shots/signin/$name.png").apply { parentFile.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fill() = ui.compose.runOnIdle {
        vm.typeAddress("music.example.com")
        vm.username = "mina"
        vm.password = "bright-river-stone"
    }

    private fun plain(theme: ThemeChoice) {
        open(theme)
        save("plain-${theme.name.lowercase()}")
    }

    private fun filled(theme: ThemeChoice) {
        open(theme)
        fill()
        ui.compose.onNodeWithContentDescription(SignInWords.PASSWORD).requestFocus()
        save("filled-${theme.name.lowercase()}")
    }

    @Test fun plainOcto() = plain(ThemeChoice.Octo)

    @Test fun plainDaylight() = plain(ThemeChoice.Daylight)

    @Test fun filledOcto() = filled(ThemeChoice.Octo)

    @Test fun filledMoss() = filled(ThemeChoice.Moss)

    @Test fun filledDusk() = filled(ThemeChoice.Dusk)

    @Test fun filledDaylight() = filled(ThemeChoice.Daylight)

    @Test fun filledPaper() = filled(ThemeChoice.Paper)

    private fun checking(theme: ThemeChoice) {
        open(theme)
        fill()
        ui.compose.runOnIdle { vm.typeAddress(harness.link) }
        harness.signIns.hold("mina")
        ui.compose.mainClock.autoAdvance = false
        vm.submit()
        harness.signIns.awaitCall("mina")
        ui.compose.mainClock.advanceTimeBy(820)
        val file = File("build/shots/signin/checking-${theme.name.lowercase()}.png").apply { parentFile.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        ui.compose.mainClock.autoAdvance = true
        harness.signIns.release("mina", SignInError.Failed(SubsonicException.WrongCredentials("no")) to null)
        harness.settle(vm)
        save("failed-${theme.name.lowercase()}")
    }

    @Test fun checkingThenFailedOcto() = checking(ThemeChoice.Octo)

    @Test fun checkingThenFailedPaper() = checking(ThemeChoice.Paper)

    @Test
    fun calloutOcto() {
        open()
        fill()
        harness.signIns.hold("mina")
        vm.submit()
        harness.signIns.awaitCall("mina")
        harness.signIns.release("mina", SignInError.Failed(SubsonicException.NotSubsonic("HTTP 401 from ping", 401, Gateway.Authentik, false)) to null)
        harness.settle(vm)
        save("callout-octo")
    }

    private fun invite(theme: ThemeChoice) {
        open(theme)
        ui.compose.runOnIdle {
            vm.startJoin(FamilyInviteLink("https://music.example.com", "t1"))
            vm.inviteName = "Mina"
            vm.invitePassword = "bright-river"
        }
        save("invite-${theme.name.lowercase()}")
    }

    @Test fun inviteOcto() = invite(ThemeChoice.Octo)

    @Test fun inviteDaylight() = invite(ThemeChoice.Daylight)

    @Test
    fun handOverOcto() {
        open()
        val (link, _) = harness.handOver(HandOverSignIn(username = "mina", secret = "pw", server = harness.link))
        val answers = PathAnswers(mapOf(REDEEM to { subsonic(REDEEMED) }, POLL to { subsonic(DENIED) }), holding = POLL)
        harness.server.dispatcher = answers
        vm.startJoin(link)
        ui.compose.waitUntil(5_000) { vm.waiting }
        save("handover-octo")
        answers.release()
        harness.settle(vm)
    }

    @Test
    fun addOcto() {
        open(form = ServerForm.Add)
        save("add-octo")
    }

    @Test
    fun advancedOcto() {
        open()
        fill()
        ui.compose.runOnIdle { vm.advancedOpen = true }
        ui.compose.onNode(hasText(SignInWords.ADD_HEADER) and hasClickAction()).performScrollTo()
        save("advanced-octo")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun smallOcto() {
        open()
        fill()
        save("small-octo")
    }

    @Test
    fun largeTextOcto() {
        open(text = 1.3f)
        fill()
        save("text130-octo")
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun landscapeOcto() {
        open()
        fill()
        save("landscape-octo")
    }

    @Test
    @Config(qualifiers = "w820dp-h1180dp-xhdpi")
    fun tabletDaylight() {
        open(ThemeChoice.Daylight)
        fill()
        save("tablet-daylight")
    }
}

private const val PHONE = "w411dp-h914dp-420dpi"

package app.winters.octo.ui.signin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import app.winters.octo.connection.SignInWords
import app.winters.octo.data.SignInError
import app.winters.octo.subsonic.FamilyHandOverLink
import app.winters.octo.subsonic.FamilyInviteLink
import app.winters.octo.subsonic.FamilySignInPrefill
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.testing.DeviceFocusRule
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.ui.nav.ServerForm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// What the page's top says for every way someone comes to it, and that what
// they type, open or are told never moves it or the fields.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h900dp-mdpi")
class SignInHeadTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    @get:Rule
    val focusRule = DeviceFocusRule()

    private val harness = JoinHarness()

    @Before
    fun start() = harness.start()

    @After
    fun stop() = harness.stop()

    private fun head(title: String, vararg lines: String) = title to lines.toList()

    @Test
    fun aFreshPageWelcomesToOcto() {
        val vm = harness.form()
        assertEquals(head("Welcome to Octo", "Sign in to your music server"), headOf(vm))
        vm.typeAddress("music.example.com")
        vm.username = "mina"
        assertEquals("typing changes nothing", head("Welcome to Octo", "Sign in to your music server"), headOf(vm))
    }

    // A link that fills in a server welcomes the person back to its host,
    // and typing over the address leaves the line as it was. Red when the
    // line follows the field.
    @Test
    fun aFilledInServerIsNamedByItsHost() {
        val vm = harness.form()
        vm.startJoin(FamilySignInPrefill(server = "https://music.example.com:8443/deep", username = "mina"))
        assertEquals(head("Welcome back", "Sign in to the music at music.example.com"), headOf(vm))
        vm.typeAddress("other.example.com")
        assertEquals(head("Welcome back", "Sign in to the music at music.example.com"), headOf(vm))
    }

    @Test
    fun aFamilyLinkSaysWhatItDoes() {
        val invited = harness.form()
        invited.startJoin(FamilyInviteLink("https://music.example.com", "t1"))
        assertEquals(head("You're invited", "Sign up for your family's server"), headOf(invited))
        val scanning = harness.form()
        scanning.startJoin()
        assertEquals(head("Join a family server", "Scan the QR code from your invite or your other device"), headOf(scanning))
        val handed = harness.form()
        handed.startJoin(FamilyHandOverLink(base = harness.link, token = "t", key = "k", server = harness.link))
        assertEquals(head("Signing you in", "Signing in with your other device's login"), headOf(handed))
        handed.stopJoin()
    }

    // Leaving a finished sign-up keeps its username and welcomes back to its
    // server.
    @Test
    fun aHeldSignUpLeftIsWelcomedBack() {
        val vm = harness.form()
        harness.heldSignUp(vm)
        vm.stopJoin()
        assertEquals("Welcome back", headOf(vm).first)
        assertEquals(SignInWords.musicAt(harness.address.host), headOf(vm).second.single())
    }

    @Test
    fun theListOfServersFormsSayWhatTheyAreFor() {
        fun form(kind: ServerForm) = harness.form(harness.sessionsWith(Kept("a", "https://music.example.com"), active = "a")).also { it.start(kind, "a", null) }
        val add = headOf(form(ServerForm.Add))
        assertEquals("Add a server", add.first)
        val again = headOf(form(ServerForm.SignIn))
        assertEquals("Welcome back", again.first)
        assertEquals("the server's name, then the account", 2, again.second.size)
        assertEquals("Sign in to ", again.second[0].take(11))
        val change = harness.form(harness.sessionsWith(Kept("a", "https://music.example.com"), active = "a")).also { it.startEditing() }
        assertEquals(head("Your connection", "Change how Octo connects"), headOf(change))
    }

    private fun open(): SignInViewModel {
        val vm = harness.form()
        ui.compose.setContent { PageLocals { Box(Modifier.fillMaxSize()) { SignInScreen(onBack = {}, onDone = {}, vm = vm) } } }
        ui.compose.waitForIdle()
        return vm
    }

    private fun titleTop() = ui.compose.onNode(hasText("Welcome to Octo")).fetchSemanticsNode().positionInRoot.y

    private fun buttonTop() = ui.compose.onNode(hasText("Sign in") and hasClickAction()).fetchSemanticsNode().positionInRoot.y

    // Red when a failure, or Advanced opening, shifts the title or the
    // button above it.
    @Test
    fun whatTheFormSaysNeverMovesWhatIsAboveIt() {
        val vm = open()
        assertEquals("the title stands under a full phone's rim", 236f + 36f, titleTop(), 1f)
        vm.typeAddress("music.example.com")
        vm.username = "mina"
        vm.password = "pw"
        ui.compose.waitForIdle()
        val title = titleTop()
        val button = buttonTop()
        harness.signIns.hold("mina")
        vm.submit()
        harness.signIns.awaitCall("mina")
        harness.signIns.release("mina", SignInError.Failed(SubsonicException.WrongCredentials("no")) to null)
        harness.settle(vm)
        ui.compose.waitForIdle()
        ui.compose.onNode(hasText(vm.error!!)).assertExists()
        assertEquals(title, titleTop(), 0.5f)
        assertEquals(button, buttonTop(), 0.5f)
        ui.compose.runOnIdle { vm.advancedOpen = true }
        ui.compose.waitForIdle()
        assertEquals(title, titleTop(), 0.5f)
        assertEquals(button, buttonTop(), 0.5f)
    }

    // A tap on a row's icon, left of the words, puts the caret in its field.
    // Red when only the words take the tap.
    @Test
    fun aTapAnywhereOnARowFocusesItsField() {
        open()
        val field = ui.compose.onNodeWithContentDescription(SignInWords.USERNAME)
        field.performTouchInput { click(Offset(8f, height / 2f)) }
        ui.compose.waitForIdle()
        field.assertIsFocused()
    }

    // The eye is named for what it does, and is big enough for a finger.
    @Test
    fun theEyeIsNamedAndBigEnough() {
        open()
        fun eye(name: String) = ui.compose.onNode(SemanticsMatcher(name) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true } and hasClickAction())
        val size = eye("Show").fetchSemanticsNode().size
        assertEquals(44, size.width)
        assertEquals(44, size.height)
        eye("Show").performTouchInput { click() }
        ui.compose.waitForIdle()
        eye("Hide").assertExists()
    }
}

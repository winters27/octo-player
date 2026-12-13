package app.winters.octo.ui.settings

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.connection.SignInWords
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.installTestKeystore
import app.winters.octo.data.testSessions
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.listening.KoitoAnswers
import app.winters.octo.listening.Listen
import app.winters.octo.listening.ListenBrainzStore
import app.winters.octo.listening.ListenBrainzSync
import app.winters.octo.listening.ListenWords
import app.winters.octo.listening.SendPlays
import app.winters.octo.listening.linked
import app.winters.octo.listening.listenSync
import app.winters.octo.listening.sessionsSending
import app.winters.octo.testing.DrawnIcons
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.testing.waitOnWork
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import app.winters.octo.ui.common.ChoiceRequest
import app.winters.octo.ui.common.ChoiceSheet
import app.winters.octo.ui.common.LocalChoiceSheet
import app.winters.octo.ui.common.LocalIconVectors
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// The Scrobbling page for someone who uses ListenBrainz and for someone with
// a listen server of their own, and, with OCTO_SHOTS=1, pictures of its
// states in every theme, on a small phone and with large text
// (build/shots/scrobbling).
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-420dpi")
class ScrobblingPageTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val db = openTestCatalog()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val answers = KoitoAnswers("key-1")
    private val koito = MockWebServer()
    private val octo = MockWebServer()
    private val sheet = ChoiceSheet()
    private lateinit var store: ListenBrainzStore
    private lateinit var sync: ListenBrainzSync
    private lateinit var vm: ScrobblingViewModel

    @Before
    fun start() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        installTestKeystore()
        koito.dispatcher = answers
        koito.start()
        store = ListenBrainzStore(ApplicationProvider.getApplicationContext())
        runBlocking {
            store.disconnect()
            store.restoreChoices(enabled = true, SendPlays.All, nowPlaying = true)
        }
    }

    @After
    fun stop() {
        scope.cancel()
        koito.close()
        octo.close()
        db.close()
    }

    private val address: String get() = "localhost:${koito.port}"

    private fun open(theme: ThemeChoice = ThemeChoice.Octo, text: Float = 1f, sessions: SessionRepository = testSessions(), ready: String = "Plays go to") {
        sync = listenSync(store, db, scope, sessions)
        vm = ScrobblingViewModel(sync)
        ui.compose.setContent {
            val density = LocalDensity.current.density
            PageLocals {
                CompositionLocalProvider(
                    LocalIconVectors provides { DrawnIcons.of(it) },
                    LocalDensity provides Density(density, text),
                    LocalChoiceSheet provides sheet,
                ) {
                    ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                        Box(Modifier.fillMaxSize().background(OctoColors.Background)) { ScrobblingPage(onBack = {}, highlight = null, vm = vm) }
                    }
                }
            }
        }
        until(ready)
    }

    private fun shown(words: String) = ui.compose.onAllNodesWithText(words, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun until(words: String) = ui.compose.waitUntil("\"$words\" is shown", 30_000) { shown(words) }

    private fun pickOwnServer() {
        ui.compose.onNodeWithText("Plays go to").performScrollTo().performClick()
        val asked = sheet.open as ChoiceRequest
        assertEquals(listOf("ListenBrainz", "My own server"), asked.choices.map { it.label })
        ui.compose.runOnIdle { asked.onPick(1) }
        until("Server address")
    }

    private fun connect(server: String, key: String) {
        ui.compose.runOnIdle {
            vm.typeAddress(server)
            vm.token = key
        }
        ui.compose.onAllNodesWithText("Connect").onLast().performScrollTo().performClick()
    }

    @Test
    fun withoutAServerThePageAsksForAListenBrainzToken() {
        open()
        assertTrue(shown("Paste the user token from your ListenBrainz settings."))
        assertTrue(shown("Open ListenBrainz settings"))
        assertTrue(!shown("Server address"))
    }

    @Test
    fun ownServerConnectsAndIsNamed() {
        open()
        pickOwnServer()
        assertTrue(!shown("Open ListenBrainz settings"))
        ui.compose.runOnIdle { vm.token = "key-1" }
        ui.compose.onAllNodesWithText("Connect").onLast().assertIsNotEnabled()
        connect(address, "key-1")
        until(address)
        until("Connected as")
        assertEquals("http://$address/apis/listenbrainz/", runBlocking { store.current() }.server)
        assertEquals("", vm.token)
    }

    @Test
    fun whatWentWrongIsSaidInPlainWords() {
        open()
        pickOwnServer()
        connect("my server", "key-1")
        until(ListenWords.NOT_AN_ADDRESS)
        connect(address, "wrong")
        until(ListenWords.keyRefused(address))
        answers.down = true
        connect(address, "key-1")
        until(ListenWords.trouble(address, 502))
    }

    private fun onlyTheModel() {
        sync = listenSync(store, db, scope, testSessions())
        vm = ScrobblingViewModel(sync)
    }

    private fun settles(what: String, done: () -> Boolean) = waitOnWork(what, 30_000, null, { shadowOf(Looper.getMainLooper()).idle() }, done)

    private fun join(server: String, key: String) {
        val prefs = runBlocking { store.current() }
        vm.pickServer(ListenServerPick.Own)
        vm.typeAddress(server)
        vm.token = key
        vm.connect(prefs)
    }

    @Test
    fun plainHttpWhereHttpsWasTypedIsAskedAboutFirst() {
        onlyTheModel()
        join("https://$address", "key-1")
        settles("the question") { vm.plainAsk != null }
        assertEquals("$address answers over http, not https. That's fine on your home network.", vm.plainAsk!!.detail)
        assertTrue("the key waits for the answer", answers.keysSeen.isEmpty())
        vm.refusePlain()
        assertEquals(SignInWords.plainRefused(address), vm.problem)
        assertTrue(answers.keysSeen.isEmpty())
        join("https://$address", "key-1")
        settles("the question again") { vm.plainAsk != null }
        vm.usePlain()
        settles("connected") { runBlocking { store.current() }.connected }
        assertEquals(setOf("Token key-1"), answers.keysSeen.toSet())
    }

    @Test
    fun theServerIsChangedWithoutLosingWaitingPlays() {
        connected(waiting = 3)
        open(ready = "koito.lan:4110")
        ui.compose.onNodeWithText("Change").performScrollTo().performClick()
        until("Server address")
        if (System.getenv("OCTO_SHOTS") == "1") save("changing-octo")
        assertEquals("http://koito.lan:4110", vm.address(vm.prefs.value))
        connect(address, "key-1")
        settles("an answer") { vm.problem != null || !vm.changing }
        assertEquals(null, vm.problem)
        settles("the plays went along") { store.queued.value == 0 }
        assertEquals(3, answers.batches.flatten().toSet().size)
    }

    private fun connected(server: String = "http://koito.lan:4110/apis/listenbrainz/", user: String = "admin", waiting: Int = 0) = runBlocking {
        store.connect("key-1", user, server)
        repeat(waiting) { store.addListen(Listen(1_700_000_000L + it, "Roads", "Portishead")) }
    }

    @Test
    fun aMusicServerThatSendsThereTooIsPointedOut() {
        connected("http://$address/apis/listenbrainz/")
        open(sessions = sessionsSending(octo, linked(address, "admin")))
        until(ListenWords.serverSendsHere(address))
        sync.setSendPlays(SendPlays.PhoneOnly)
        until(ListenWords.serverSendsItsOwn(address))
    }

    private fun save(name: String) {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        ui.compose.waitForIdle()
        val file = File("build/shots/scrobbling/$name.png").apply { parentFile.mkdirs() }
        val page = ui.compose.onAllNodes(isRoot()).onLast()
        file.outputStream().use { page.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shots() = assumeTrue(System.getenv("OCTO_SHOTS") == "1")

    private fun first(theme: ThemeChoice, text: Float = 1f, name: String = theme.name.lowercase()) {
        shots()
        open(theme, text)
        save("first-$name")
    }

    private fun own(theme: ThemeChoice, text: Float = 1f, name: String = theme.name.lowercase()) {
        shots()
        open(theme, text)
        pickOwnServer()
        connect(address, "wrong")
        until(ListenWords.keyRefused(address))
        save("own-$name")
    }

    private fun waiting(theme: ThemeChoice, text: Float = 1f, name: String = theme.name.lowercase()) {
        shots()
        answers.down = true
        connected("http://$address/apis/listenbrainz/", waiting = 12)
        open(theme, text, sessionsSending(octo, linked(address, "admin")))
        sync.setEnabled(true)
        until(ListenWords.notAnswering(address))
        until(ListenWords.serverSendsHere(address))
        save("waiting-$name")
    }

    @Test fun firstOcto() = first(ThemeChoice.Octo)

    @Test fun firstDaylight() = first(ThemeChoice.Daylight)

    @Test
    @Config(qualifiers = "w320dp-h1600dp-320dpi")
    fun firstSmallLargeText() = first(ThemeChoice.Octo, 2f, "small-large-text")

    @Test fun ownOcto() = own(ThemeChoice.Octo)

    @Test fun ownMoss() = own(ThemeChoice.Moss)

    @Test fun ownDusk() = own(ThemeChoice.Dusk)

    @Test fun ownDaylight() = own(ThemeChoice.Daylight)

    @Test fun ownPaper() = own(ThemeChoice.Paper)

    @Test
    @Config(qualifiers = "w320dp-h1600dp-320dpi")
    fun ownSmallLargeText() = own(ThemeChoice.Octo, 2f, "small-large-text")

    @Test fun waitingOcto() = waiting(ThemeChoice.Octo)

    @Test fun waitingMoss() = waiting(ThemeChoice.Moss)

    @Test fun waitingDusk() = waiting(ThemeChoice.Dusk)

    @Test fun waitingDaylight() = waiting(ThemeChoice.Daylight)

    @Test fun waitingPaper() = waiting(ThemeChoice.Paper)

    @Test
    @Config(qualifiers = "w320dp-h1600dp-320dpi")
    fun waitingSmallLargeText() = waiting(ThemeChoice.Octo, 2f, "small-large-text")
}

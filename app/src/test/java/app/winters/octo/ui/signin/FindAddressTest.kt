package app.winters.octo.ui.signin

import app.winters.octo.connection.ServerHeader
import app.winters.octo.connection.SignInWords
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SignInError
import app.winters.octo.data.testSessions
import app.winters.octo.subsonic.Scheme
import app.winters.octo.subsonic.SubsonicException
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

// The sign-in page finds how a typed address answers before a sign-in is
// asked for, at home and, behind a name that leads to the same test server,
// away from it.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindAddressTest {
    private val harness = JoinHarness()
    private val asked = CopyOnWriteArrayList<String>()

    @Before
    fun start() {
        harness.start()
        harness.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += "${request.url} ${request.headers}"
                return subsonic("")
            }
        }
    }

    @After
    fun stop() = harness.stop()

    private val port get() = harness.address.port
    private val unreachable = SignInError.Failed(SubsonicException.Unreachable(IOException("refused"))) to null

    private fun typed(address: String, sessions: SessionRepository = testSessions()) = harness.form(sessions).apply {
        typeAddress(address)
        username = "mina"
        password = "bright-river"
    }

    private fun SignInViewModel.submitted() = apply {
        submit()
        harness.settle(this)
    }

    @Test
    fun aServerAtHomeIsSignedInToOverHttpWithoutAsking() {
        val vm = typed("127.0.0.1:$port").submitted()
        assertNull(vm.plainAsk)
        assertEquals("http://127.0.0.1:$port/", harness.signIns.callsFor("mina").single().request.address)
        assertTrue(vm.signedIn)
    }

    @Test
    fun httpAcrossTheInternetIsAskedAboutBeforeAnythingPrivateIsSent() {
        val vm = typed("music.example.com:$port").submitted()
        assertEquals("http://music.example.com:$port/", vm.plainAsk!!.url.toString())
        assertEquals(Scheme.Https, vm.scheme)
        assertTrue(harness.signIns.calls.value.isEmpty())
        assertTrue(asked.isNotEmpty())
        for (private in listOf("mina", "bright-river")) assertFalse(asked.toString(), private in asked.toString())
        harness.awaitOpen(vm)

        vm.refusePlain()
        assertNull(vm.plainAsk)
        assertEquals(SignInWords.plainRefused("music.example.com:$port"), vm.error)
        assertTrue(harness.signIns.calls.value.isEmpty())
        harness.awaitClosed(vm)
    }

    @Test
    fun agreeingToHttpSignsInThere() {
        val vm = typed("music.example.com:$port").submitted()
        vm.usePlain()
        harness.settle(vm)
        assertNull(vm.plainAsk)
        assertEquals("http://music.example.com:$port/", harness.signIns.callsFor("mina").single().request.address)
    }

    @Test
    fun aKeptServerReachedOverHttpsIsNeverLookedForWithoutIt() {
        val sessions = harness.sessionsWith(Kept("s1", "https://music.example.com:$port/", headers = listOf(ServerHeader("X-Token", "door-code"))))
        val vm = typed("music.example.com:$port", sessions)
        harness.signIns.hold("mina")
        vm.submit()
        harness.signIns.awaitCall("mina")
        harness.signIns.release("mina", unreachable)
        harness.settle(vm)
        assertNull(vm.plainAsk)
        assertTrue(asked.toString(), asked.isEmpty())
        assertEquals("https://music.example.com:$port/", harness.signIns.callsFor("mina").single().request.address)
        assertEquals(SignInWords.usedHttps("music.example.com:$port"), vm.error)
    }

    @Test
    fun anAddressWhereNothingAnswersSaysWhatWasTried() {
        val vm = typed("127.0.0.1:1")
        harness.signIns.hold("mina")
        vm.submit()
        harness.signIns.awaitCall("mina")
        harness.signIns.release("mina", unreachable)
        harness.settle(vm)
        assertEquals(SignInWords.nowhere("127.0.0.1:1"), vm.error)
    }
}

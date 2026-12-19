// The Family page's new flows on the real desktop page against a pretend Octo server: a member's
// Getting started steps come first and Hide these steps keeps them hidden for that server; a
// member leaves from the Leave section's sheet, which takes the server off this computer and
// opens the sign-in page with the server's one-shot line; a manager removes a member from the
// members list through the remove sheet, which only confirms once the username is typed.
package app.winters.octo.desktop.pages

import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.family.SHEET_CONFIRM_TAG
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.nav.Visit
import app.winters.octo.ui.family.GETTING_STARTED_HIDE
import app.winters.octo.ui.family.leftLine
import mockwebserver3.MockResponse
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FamilyFlowDesktopTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = FakeServer()

    @After
    fun stop() = server.close()

    private val memberAbilities = """"abilities":{"addToLibrary":"Request","importPlaylists":true,"manageFamily":false,"approveRequests":false}"""

    private val member = """"family":{"me":{"username":"winters","displayName":"Alex","role":"Member","managed":true,$memberAbilities,
        "ownerName":"jordan","mayLeave":true,"listsImported":0,"songsWaiting":0}}"""

    private val owner = """"family":{"me":{"username":"winters","displayName":"Jordan","role":"Owner","managed":false,
        "abilities":{"addToLibrary":"Direct","importPlaylists":true,"manageFamily":true,"approveRequests":true}},
        "manager":{"members":[{"username":"sam","displayName":"Sam","role":"Member","devices":1}],"pendingRequests":0,"liveStreams":0}}"""

    private fun page(family: String): PageScene {
        server.answer(
            "getOpenSubsonicExtensions",
            """"openSubsonicExtensions":[{"name":"octoFamily","versions":[1]}]""",
            type = "octo",
        )
        server.answer("getFamily", family, type = "octo")
        server.answer("getFamilyRequests", """"familyRequests":{"request":[]}""", type = "octo")
        server.answer("getFamilyDevices", """"familyDevices":{"device":[{"id":"d_1","username":"winters","name":"Studio PC","kind":"OctoApp","current":true}]}""", type = "octo")
        server.answer("getStarred2", """"starred2":{}""", type = "octo")
        val scene = PageScene(folder.root, server, listOf("octoFamily:1"))
        scene.show { app -> FamilyPage(app, Visit(0, Page.Family, null)) }
        scene.waitFor("the family is read") { scene.app.family.info != null }
        return scene
    }

    @Test
    fun aMemberSeesGettingStartedFirstAndHidingItSticks() = page(member).use { scene ->
        scene.waitFor("the steps show") { scene.tagged("$START_ITEM_TAG-Music") != null }
        assertNotNull(scene.tagged("$START_ITEM_TAG-Joined"))
        assertNotNull(scene.tagged("$START_ITEM_TAG-Devices"))
        scene.pressWords(GETTING_STARTED_HIDE)
        scene.waitFor("the steps are gone") { scene.tagged("$START_ITEM_TAG-Music") == null }
        val id = scene.app.connection!!.server.id
        assertTrue(scene.settings.current.servers.single { it.id == id }.startHidden)
    }

    @Test
    fun leavingTakesTheServerOffAndTheSignInPageSaysSo() = page(member).use { scene ->
        var sent: String? = null
        server.respond("leave") { call ->
            sent = call.body?.utf8()
            MockResponse.Builder().code(204).build()
        }
        val host = server.address.toHttpUrl().host
        val id = scene.app.connection!!.server.id
        scene.app.family.openLeave()
        scene.waitFor("the leave sheet opens") { scene.tagged(SHEET_CONFIRM_TAG) != null }
        assertFalse("not before the username is typed", scene.app.family.leaveSheet!!.canConfirm)
        scene.app.family.typeLeave("winters")
        scene.settle()
        scene.pressTag(SHEET_CONFIRM_TAG)
        scene.waitFor("signed out of the server left") { scene.app.connection == null }
        assertTrue(sent.orEmpty().contains("winters"))
        assertEquals(true to leftLine(host), scene.app.signInForm.result)
        scene.waitFor("the server is off this computer") { scene.settings.current.servers.none { it.id == id } }
        assertNull(scene.app.family.left)
    }

    @Test
    fun aManagerRemovesAMemberOnceTheUsernameIsTyped() = page(owner).use { scene ->
        var asked: String? = null
        server.respond("sam") { call ->
            asked = call.method + " " + call.body?.utf8()
            MockResponse.Builder().code(204).build()
        }
        showSection(app.winters.octo.ui.family.FAMILY, "members")
        scene.waitFor("the member shows") { scene.has("Sam") }
        scene.pressWords("Remove from family")
        scene.waitFor("the remove sheet opens") { scene.app.family.removeSheet != null && scene.tagged(SHEET_CONFIRM_TAG) != null }
        assertFalse(scene.app.family.removeSheet!!.canConfirm)
        scene.app.family.typeRemove("sam")
        scene.settle()
        scene.pressTag(SHEET_CONFIRM_TAG)
        scene.waitFor("the sheet closes") { scene.app.family.removeSheet == null }
        assertTrue(asked.orEmpty().startsWith("DELETE"))
        assertTrue(asked.orEmpty().contains("\"confirm\":\"sam\""))
    }
}

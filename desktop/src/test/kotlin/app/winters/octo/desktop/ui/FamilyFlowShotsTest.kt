// The Family page's 1.18.0 states as they look, against a pretend Octo server: a member's Getting
// started steps (Bring your music current, songs still waiting, folded to one line), the plan with
// what the account can do, the Leave section and its sheet (empty, typed, refused), the sign-in
// page after leaving, a manager's members with Add someone first and members being removed or
// stopped, the add form, the remove sheet (empty, typed, refused), and the invite popup with its
// two ways, its reach choice and the at-home line.
// Only when asked: OCTO_SHOTS=1 ./gradlew :desktop:test --tests '*FamilyFlowShotsTest*'.
// Saved under build/shots/polish/family-flow/.
package app.winters.octo.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.pages.LEAVE
import app.winters.octo.desktop.pages.START
import app.winters.octo.desktop.pages.showSection
import app.winters.octo.subsonic.FamilyPreset
import app.winters.octo.ui.family.ADD_SOMEONE
import app.winters.octo.ui.family.FAMILY
import app.winters.octo.ui.family.LinkReach
import app.winters.octo.ui.family.SEE_ALL
import app.winters.octo.ui.family.inviteReachLabel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.swing.SwingUtilities

class FamilyFlowShotsTest {
    @get:Rule val folder = TemporaryFolder()

    private val abilities = """"abilities":{"addToLibrary":"Request","requestQuality":"Flac","weeklyRequestLimit":10,"away":true,"devicesAtOnce":2,
        "importPlaylists":true,"cleanOnly":false,"manageFamily":false,"approveRequests":false,"storageLimitGb":10}"""

    private fun member(lists: Int, waiting: Int) = """"family":{"me":{"username":"winters","displayName":"Alex","role":"Member","managed":true,$abilities,
        "requestsThisWeek":3,"storageUsedBytes":5400000000,"ownerName":"jordan","mayLeave":true,"listsImported":$lists,"songsWaiting":$waiting}}"""

    private val owner = """"family":{"me":{"username":"winters","displayName":"Jordan","role":"Owner","managed":false,
        "abilities":{"addToLibrary":"Direct","importPlaylists":true,"manageFamily":true,"approveRequests":true}},
        "manager":{"members":[
          {"username":"alex","displayName":"Alex","role":"Member","devices":2,"playingNow":true,"storageUsedBytes":5400000000,"storageLimitGb":10},
          {"username":"sam","displayName":"Sam","role":"Kid","devices":1,"storageUsedBytes":800000000,"storageLimitGb":5},
          {"username":"riley","displayName":"Riley","role":"Member","devices":0,"removing":true},
          {"username":"casey","displayName":"Casey","role":"CoAdmin","devices":1,"removeProblem":"The disk was full, so Octo stopped moving Casey's songs."}],
        "pendingRequests":0,"liveStreams":1}}"""

    private fun devices(count: Int) = """"familyDevices":{"device":[${(1..count).joinToString(",") { """{"id":"d_$it","username":"winters","name":"Device $it","kind":"OctoApp","current":${it == 1}}""" }}]}"""

    private fun ImageComposeScene.press(words: String) {
        fun SemanticsNode.says(): String =
            (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        fun SemanticsNode.holds(): Boolean = says() == words || children.any { it.holds() }
        fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }
        SwingUtilities.invokeAndWait {
            val node = semanticsOwners.flatMap { it.unmergedRootSemanticsNode.all() }.lastOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null && it.holds() }
            node?.config?.get(SemanticsActions.OnClick)?.action?.invoke()
        }
    }

    @Test
    fun drawFamilyFlow() {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        FakeServer().use { server ->
            PolishShotsTest.Rig(folder, PolishData.library(100), server).use { rig ->
                server.answer(
                    "getOpenSubsonicExtensions",
                    """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]},{"name":"octoImports","versions":[1,2,3]},{"name":"octoFamily","versions":[1]}]""",
                    type = "octo",
                )
                server.answer("getFamily", member(0, 0), type = "octo")
                server.answer("getFamilyRequests", """"familyRequests":{"request":[]}""", type = "octo")
                server.answer("getFamilyDevices", devices(1), type = "octo")
                server.answer("getStarred2", """"starred2":{}""", type = "octo")
                server.answerBy("auth") { """{"username":"winters","role":"Owner"}""" }
                server.answerBy("members") { """{"member":{"username":"sam","displayName":"Sam","role":"Kid"},"inviteLink":"https://music.example.com/family/join#invite=tok_sam_7Hq2","links":{"anywhere":"https://music.example.com/family/join#invite=tok_sam_7Hq2","home":"http://192.168.1.20:4533/family/join#invite=tok_sam_7Hq2"},"anywhereAvailable":true}""" }
                rig.signIn()
                val app = rig.app
                fun family(answer: String, devicesNow: Int = 1) {
                    server.answer("getFamily", answer, type = "octo")
                    server.answer("getFamilyDevices", devices(devicesNow), type = "octo")
                    runBlocking { app.family.refresh() }
                }
                for (size in listOf(PolishShotsTest.Size.Hd, PolishShotsTest.Size.Min)) {
                    rig.scene(size) { scene ->
                        val at = "family-flow/${size.label}"
                        fun open(section: String, then: () -> Unit = {}) {
                            rig.reset(scene)
                            SwingUtilities.invokeAndWait {
                                showSection(FAMILY, section)
                                app.navigator.go(Page.Family)
                                then()
                            }
                        }
                        family(member(0, 0))
                        open(START)
                        rig.shot(scene, "$at/start-bring-music", 2_000)
                        family(member(2, 37))
                        open(START)
                        rig.shot(scene, "$at/start-songs-waiting", 1_500)
                        family(member(2, 0))
                        open(START)
                        rig.shot(scene, "$at/start-folded", 1_500)
                        family(member(0, 0))
                        open("plan")
                        rig.shot(scene, "$at/member-plan", 1_500)
                        open("plan")
                        rig.shot(scene, null, 600)
                        scene.press(SEE_ALL)
                        rig.shot(scene, "$at/member-plan-all", 1_000)
                        open(LEAVE)
                        rig.shot(scene, "$at/leave", 1_500)
                        open(LEAVE) { app.family.openLeave() }
                        rig.shot(scene, "$at/leave-sheet", 1_500)
                        SwingUtilities.invokeAndWait { app.family.typeLeave("winters") }
                        rig.shot(scene, "$at/leave-sheet-typed", 1_000)
                        server.respond("leave") {
                            MockResponse.Builder().code(400).body("""{"error":"Type winters to leave."}""").build()
                        }
                        SwingUtilities.invokeAndWait { app.family.confirmLeave() }
                        rig.shot(scene, "$at/leave-sheet-refused", 2_000)
                        SwingUtilities.invokeAndWait { app.popups.close() }

                        family(owner)
                        open("members")
                        rig.shot(scene, "$at/owner-members", 2_000)
                        open("members")
                        rig.shot(scene, null, 600)
                        scene.press(ADD_SOMEONE)
                        rig.shot(scene, "$at/owner-add-form", 1_200)
                        val sam = app.family.info!!.manager!!.members.first { it.username == "sam" }
                        open("members") { app.family.openRemove(sam) }
                        rig.shot(scene, "$at/remove-sheet", 1_500)
                        SwingUtilities.invokeAndWait { app.family.typeRemove("sam") }
                        rig.shot(scene, "$at/remove-sheet-typed", 1_000)
                        server.respond("sam") { req ->
                            if (req.method == "DELETE") MockResponse.Builder().code(503).body("{}").build()
                            else MockResponse.Builder().code(200).body("{}").build()
                        }
                        SwingUtilities.invokeAndWait { app.family.confirmRemove() }
                        rig.shot(scene, "$at/remove-sheet-refused", 2_000)
                        SwingUtilities.invokeAndWait { app.popups.close() }

                        open("members") {
                            app.family.clearSaid()
                            app.family.addMember("sam", "Sam", FamilyPreset.Kid)
                        }
                        rig.shot(scene, "$at/invite", 2_500)
                        scene.press(inviteReachLabel(LinkReach.Home))
                        rig.shot(scene, "$at/invite-at-home", 1_200)
                        SwingUtilities.invokeAndWait {
                            app.popups.close()
                            app.family.closeInvite()
                            app.family.clearSaid()
                        }
                    }
                }
                server.respond("leave") { MockResponse.Builder().code(204).build() }
                family(member(0, 0))
                rig.scene(PolishShotsTest.Size.Hd) { scene ->
                    rig.reset(scene)
                    SwingUtilities.invokeAndWait {
                        showSection(FAMILY, LEAVE)
                        app.navigator.go(Page.Family)
                        app.family.openLeave()
                        app.family.typeLeave("winters")
                        app.family.confirmLeave()
                    }
                    rig.shot(scene, "family-flow/1080p/left-sign-in", 3_000)
                }
            }
        }
    }
}

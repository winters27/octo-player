package app.winters.octo.ui.family

import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.MemberFiles
import app.winters.octo.ui.family.FamilyFakeServer.Companion.me
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Removing someone from the family and leaving it, against a pretend server: who may remove whom,
// the typed name that confirms, the 202 that keeps moving songs, a member already gone, the
// server's words in the sheet, and leaving even when the server already let the account go.
class FamilyRemovalTest {
    private val server = FamilyFakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val model = FamilyModel({ server.client() }, { true }, scope, pollMs = 60_000, account = { "acct-1" })

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun until(what: String, check: () -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!check()) delay(10) }
        assertTrue(what, check())
    }

    private fun owner() = server.answer("getFamily") {
        """"family":{"me":${me(role = "Owner", addToLibrary = "Direct", approveRequests = true, manageFamily = true, managed = false)},
        "manager":{"members":[{"username":"sam","displayName":"Sam","role":"Kid"},{"username":"cleo","displayName":"Cleo","role":"CoAdmin"},
        {"username":"rae","displayName":"Rae","role":"Member","removing":true}]}}"""
    }

    private fun answer(path: String, code: Int, body: String = "", language: String? = null) =
        server.page(path) { MockResponse.Builder().code(code).body(body).apply { language?.let { addHeader("Content-Language", it) } }.build() }

    private fun member(name: String) = model.info!!.manager!!.members.first { it.username == name }

    @Test
    fun onlyTheOwnerRemovesACoAdmin_AndNoOneRemovesThemselves() {
        val ownerMe = FamilyMe(username = "alex", roleName = "Owner")
        val coAdmin = FamilyMe(username = "cleo", roleName = "CoAdmin")
        val kid = FamilyMember(username = "sam", roleName = "Kid")
        val other = FamilyMember(username = "cleo", roleName = "CoAdmin")
        assertTrue(mayRemove(ownerMe, kid))
        assertTrue(mayRemove(ownerMe, other))
        assertFalse(mayRemove(coAdmin, other))
        assertTrue(mayRemove(coAdmin, kid))
        assertFalse(mayRemove(ownerMe, FamilyMember(username = "ALEX")))
        assertFalse(mayRemove(ownerMe, kid.copy(removing = true)))
        assertFalse(mayRemove(null, kid))
    }

    @Test
    fun typingTheUsernameConfirms_TrimmedAndInAnyCase() {
        assertTrue(typedMatches(" SAM ", "sam"))
        assertFalse(typedMatches("sa", "sam"))
        assertFalse(typedMatches("", ""))
    }

    @Test
    fun anOwnerRemovesAMemberOnceTheirNameIsTyped() = runBlocking {
        owner()
        model.refresh()
        model.openRemove(member("sam"))
        val sheet = model.removeSheet!!
        assertEquals("Remove Sam?", sheet.title)
        assertEquals("Type sam to confirm", sheet.typeLabel)
        assertFalse(sheet.canConfirm)
        model.confirmRemove()
        assertTrue(server.calls.none { it.method == "DELETE" })
        answer("/api/family/members/sam", 204)
        model.typeRemove(" SAM ")
        model.chooseFiles(MemberFiles.Promote)
        model.keepAccount(true)
        model.confirmRemove()
        until("removed") { model.removeSheet == null }
        assertEquals("Sam is no longer in the family.", model.said)
        val call = server.calls.single { it.method == "DELETE" }
        assertEquals("/api/family/members/sam", call.url.encodedPath)
        val body = call.body!!.utf8()
        assertTrue(body, body.contains("\"confirm\":\"SAM\""))
        assertTrue(body, body.contains("\"files\":\"promote\""))
        assertTrue(body, body.contains("\"keepAccount\":true"))
    }

    @Test
    fun aLongMoveKeepsGoingAndSaysSo() = runBlocking {
        owner()
        model.refresh()
        answer("/api/family/members/sam", 202, """{"working":true}""")
        model.openRemove(member("sam"))
        model.typeRemove("sam")
        model.confirmRemove()
        until("moving") { model.removeSheet == null }
        assertEquals("Still moving Sam’s songs. They’ll be off the list when it’s done.", model.said)
        assertEquals("Being removed from the family", memberRemovalLine(member("rae")))
    }

    @Test
    fun aMemberAlreadyGoneIsDone() = runBlocking {
        owner()
        model.refresh()
        answer("/api/family/members/sam", 404, """{"error":"No one by that name is in the family."}""")
        model.openRemove(member("sam"))
        model.typeRemove("sam")
        model.confirmRemove()
        until("gone") { model.removeSheet == null }
        assertEquals("Sam is no longer in the family.", model.said)
    }

    @Test
    fun aServerThatCouldNotFinishKeepsTheSheetOpenWithItsWords() = runBlocking {
        owner()
        model.refresh()
        answer("/api/family/members/sam", 503, """{"error":"Octo не удалось закончить."}""", language = "ru")
        model.openRemove(member("sam"))
        model.typeRemove("sam")
        model.confirmRemove()
        until("refused") { model.removeSheet?.errorText != null }
        assertEquals("Octo couldn’t finish that. Nothing is lost; try again.", model.removeSheet!!.errorText)
        assertFalse(model.removeSheet!!.working)
    }

    @Test
    fun aCoAdminIsNotOfferedToACoAdmin() = runBlocking {
        server.answer("getFamily") {
            """"family":{"me":${me(role = "CoAdmin", manageFamily = true)},
            "manager":{"members":[{"username":"cleo","displayName":"Cleo","role":"CoAdmin"}]}}"""
        }
        model.refresh()
        model.openRemove(member("cleo"))
        assertNull(model.removeSheet)
    }

    private fun leaver(extra: String = "") = server.answer("getFamily") {
        """"family":{"me":${me().replace("\"managed\":true", "\"managed\":true,\"mayLeave\":true,\"ownerName\":\"Sam\"$extra")}}"""
    }

    @Test
    fun aMemberLeavesAndTheAppIsToldWhereFrom() = runBlocking {
        leaver()
        model.refresh()
        assertEquals(FamilySection.Leave, model.sections().last())
        model.openLeave(deviceDownloads = true)
        val sheet = model.leaveSheet!!
        assertTrue(sheet.lines.contains("Songs only you added stay with Sam."))
        assertTrue(sheet.lines.contains("Songs kept on this device for this server are removed from it."))
        answer("/api/family/me/leave", 204)
        model.typeLeave("alex")
        model.confirmLeave()
        until("left") { model.left != null }
        assertEquals(Left("acct-1", server.url.host), model.left)
        assertEquals("You left the family on ${server.url.host}.", model.left!!.line)
        val call = server.calls.single { it.url.encodedPath == "/api/family/me/leave" }
        assertEquals("POST", call.method)
        assertTrue(call.body!!.utf8().contains("\"confirm\":\"alex\""))
    }

    @Test
    fun aServerThatAlreadyLetTheAccountGoCountsAsLeft() = runBlocking {
        for ((code, body) in listOf(401 to "", 403 to """{"error":"Not in the family.","code":"not_member"}""")) {
            leaver()
            model.refresh()
            model.leftHandled()
            answer("/api/family/me/leave", code, body)
            model.openLeave()
            model.typeLeave("alex")
            model.confirmLeave()
            until("left after $code") { model.left != null }
        }
    }

    @Test
    fun aRefusalStaysInTheSheet() = runBlocking {
        leaver()
        model.refresh()
        answer("/api/family/me/leave", 403, """{"error":"Kids leave the family only with the owner."}""")
        model.openLeave()
        model.typeLeave("alex")
        model.confirmLeave()
        until("refused") { model.leaveSheet?.errorText != null }
        assertEquals("Kids leave the family only with the owner.", model.leaveSheet!!.errorText)
        assertNull(model.left)
    }

    @Test
    fun leaveIsOfferedOnlyWhenTheServerSaysSo() = runBlocking {
        model.refresh()
        assertFalse(FamilySection.Leave in model.sections())
        model.openLeave()
        assertNull(model.leaveSheet)
    }
}

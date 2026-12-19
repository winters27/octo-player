package app.winters.octo.subsonic

import org.junit.Assert.assertNull
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// The family page's calls: an invite accepted, a device added with the
// page's cookie, a manager's member and link, and plain words on errors.
class FamilyWebTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun web() = FamilyWeb(server.url("/"), OkHttpClient())

    private fun answer(body: String, code: Int = 200, cookie: String? = null) = server.enqueue(
        MockResponse.Builder().code(code).body(body).apply { cookie?.let { addHeader("Set-Cookie", it) } }.build(),
    )

    @Test
    fun anInviteIsAcceptedWithTheChosenPassword() = runTest {
        answer("""{"username":"alex"}""", cookie = "octo_family=s1; Path=/; HttpOnly")
        val web = web()
        assertEquals("alex", web.join("tok_1", "a long password", " Alex "))

        val joined = server.takeRequest()
        assertEquals("POST", joined.method)
        assertEquals("/api/family/join", joined.url.encodedPath)
        assertEquals("1", joined.headers["X-Octo-Family"])
        val body = joined.body!!.utf8()
        assertTrue(body.contains("\"token\":\"tok_1\""))
        assertTrue(body.contains("\"password\":\"a long password\""))
        assertTrue(body.contains("\"displayName\":\"Alex\""))
    }

    @Test
    fun aManagerAddsAMemberAndGetsTheirLink() = runTest {
        answer("""{"member":{"username":"sam","displayName":"Sam","role":"Kid"},"inviteLink":"https://music.example.com/family/join#invite=t9",
            "links":{"anywhere":null,"home":"http://192.168.1.20:4533/family/join#invite=t9"},"anywhereAvailable":false}""")
        answer("""{"username":"sam","displayName":"Sam","role":"Kid"}""")
        val added = web().addMember("sam", "Sam", FamilyPreset.Kid, away = false)
        assertEquals("Kid", added.member.roleName)
        assertEquals("https://music.example.com/family/join#invite=t9", added.inviteLink)
        assertFalse(added.anywhereAvailable)
        assertEquals(null, added.links!!.anywhere)
        assertEquals("http://192.168.1.20:4533/family/join#invite=t9", added.links!!.home)
        assertTrue(server.takeRequest().body!!.utf8().contains("\"preset\":\"Kid\""))
        // Listening away from home, set as an edit to the new member's abilities.
        val edit = server.takeRequest()
        assertEquals("PUT", edit.method)
        assertEquals("/api/family/members/sam", edit.url.encodedPath)
        assertEquals("""{"edits":{"away":false}}""", edit.body!!.utf8())

        answer("""{"inviteLink":"https://music.example.com/family/join#invite=r1","links":{"anywhere":"https://music.example.com/family/join#invite=r1","home":null},
            "inviteDays":7,"expires":"2026-10-27T18:00:00Z","anywhereAvailable":true,"awayAllowed":false,"homeOnly":false,"publicUrl":"https://music.example.com"}""")
        val reset = web().resetMember("sam smith")
        assertEquals("https://music.example.com/family/join#invite=r1", reset.inviteLink)
        assertEquals("2026-10-27T18:00:00Z", reset.expires)
        assertEquals(7, reset.inviteDays)
        assertFalse(reset.awayAllowed)
        assertEquals("https://music.example.com", reset.publicUrl)
        val resetCall = server.takeRequest()
        assertEquals("POST", resetCall.method)
        assertEquals("/api/family/members/sam%20smith/reset", resetCall.url.encodedPath)

        answer("""{"inviteLink":"https://music.example.com/family/join#invite=t10","homeOnly":true}""")
        val fresh = web().newInvite("sam smith")
        assertEquals("https://music.example.com/family/join#invite=t10", fresh.inviteLink)
        assertTrue(fresh.homeOnly)
        val again = server.takeRequest()
        assertEquals("POST", again.method)
        assertEquals("/api/family/members/sam%20smith/invite", again.url.encodedPath)
    }

    @Test
    fun errorsSayWhatHappened() = runTest {
        answer("""{"message":"That invite has been used."}""", code = 410)
        try {
            web().join("tok", "password1", "Alex")
            fail("A used invite must not join")
        } catch (e: SubsonicException.NotFound) {
            assertEquals(ServerWords("That invite has been used."), e.words)
        }
        answer("", code = 401)
        try {
            web().resetMember("sam")
            fail("A call the server refuses must not pass")
        } catch (e: SubsonicException.WrongCredentials) {
            assertNull(e.words)
            assertEquals(401, e.status)
            assertTrue(e.alreadyLeft)
        }
    }

    @Test
    fun aManagerRemovesAMemberWithTheirChoices() = runTest {
        answer("", code = 204)
        assertEquals(Removal.Done, web().removeMember("sam rae", " sam rae ", MemberFiles.Delete, keepAccount = false))
        val call = server.takeRequest()
        assertEquals("DELETE", call.method)
        assertEquals("/api/family/members/sam%20rae", call.url.encodedPath)
        val body = call.body!!.utf8()
        assertTrue(body, body.contains("\"confirm\":\"sam rae\""))
        assertTrue(body, body.contains("\"files\":\"delete\""))
        assertTrue(body, body.contains("\"keepAccount\":false"))
        answer("""{"working":true}""", code = 202)
        assertEquals(Removal.Working, web().removeMember("sam", "sam", MemberFiles.Keep, keepAccount = true))
        answer("""{"error":"No one by that name is in the family."}""", code = 404)
        assertEquals(Removal.Gone, web().removeMember("sam", "sam", MemberFiles.Keep, keepAccount = true))
        answer("""{"error":"Type sam to confirm removing them."}""", code = 400)
        try {
            web().removeMember("sam", "sm", MemberFiles.Keep, keepAccount = true)
            fail("A wrong name must not remove")
        } catch (e: SubsonicException.Server) {
            assertEquals(400, e.code)
            assertEquals("Type sam to confirm removing them.", e.words!!.text)
        }
    }

    @Test
    fun leavingAnswersDoneOrWorking_AndAnAccountAlreadyGoneCountsAsLeft() = runTest {
        answer("", code = 204)
        assertEquals(Removal.Done, web().leave(" alex "))
        val call = server.takeRequest()
        assertEquals("POST", call.method)
        assertEquals("/api/family/me/leave", call.url.encodedPath)
        assertTrue(call.body!!.utf8().contains("\"confirm\":\"alex\""))
        answer("""{"working":true}""", code = 202)
        assertEquals(Removal.Working, web().leave("alex"))
        answer("""{"error":"Not in the family.","code":"not_member"}""", code = 403)
        try {
            web().leave("alex")
            fail("A refusal must not pass")
        } catch (e: SubsonicException) {
            assertTrue(e.alreadyLeft)
        }
        answer("""{"error":"Kids leave the family only with the owner."}""", code = 403)
        try {
            web().leave("alex")
            fail("A refusal must not pass")
        } catch (e: SubsonicException) {
            assertFalse(e.alreadyLeft)
            assertEquals("Kids leave the family only with the owner.", e.words!!.text)
        }
    }

    @Test
    fun theServersWordsKeepTheLanguageItAnsweredIn() = runTest {
        server.enqueue(MockResponse.Builder().code(400).addHeader("Content-Language", "ru").body("""{"error":"Введите имя."}""").build())
        try {
            web().join("tok", "password1", "")
            fail("A refusal must not pass")
        } catch (e: SubsonicException) {
            assertEquals(ServerWords("Введите имя.", "ru"), e.words)
        }
    }

    @Test
    fun anAppsCallsCarryItsSubsonicSignInAndNoPassword() = runTest {
        answer("""{"member":{"username":"sam"},"inviteLink":"https://music.example.com/family/join#invite=t9"}""")
        answer("""{"username":"sam"}""")
        val client = SubsonicClient(server.url("/"), Credentials("winters", "pw"), OkHttpClient())
        client.familyWeb().addMember("sam", "Sam", FamilyPreset.Kid)
        val url = server.takeRequest().url
        assertEquals("/api/family/members", url.encodedPath)
        assertEquals("winters", url.queryParameter("u"))
        assertTrue(url.queryParameter("t")!!.isNotEmpty())
        assertTrue(url.queryParameter("s")!!.isNotEmpty())
        assertEquals(API_VERSION, url.queryParameter("v"))
        assertEquals("Octo", url.queryParameter("c"))
        // The password itself never travels.
        assertEquals(null, url.queryParameter("p"))
        assertFalse(url.toString().contains("pw"))
    }

    @Test
    fun aServerBehindAPathKeepsItInEveryCall() = runTest {
        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","familySignInRedeemed":{"id":"r_1"}}}""")
        redeemFamilySignIn(server.url("/octo"), OkHttpClient(), "tok", "Phone", FamilyPlatform.Android)
        assertEquals("/octo/rest/redeemFamilySignIn", server.takeRequest().url.encodedPath)
        answer("""{"inviteLink":"x"}""")
        FamilyWeb(server.url("/octo/"), OkHttpClient()).resetMember("sam")
        assertEquals("/octo/api/family/members/sam/reset", server.takeRequest().url.encodedPath)
    }
}

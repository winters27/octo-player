package app.winters.octo.subsonic

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

class SongFixClientTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client() = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())

    private fun answer(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    private fun form(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    @Test
    fun songFixOptionsReadsEveryFieldForLibrarySong() = runTest {
        answer(OPTIONS_LIBRARY)
        val options = client().songFixOptions("tr-42")
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/rest/getSongFixOptions", request.url.encodedPath)
        assertEquals("tr-42", request.url.queryParameter("id"))
        assertEquals("json", request.url.queryParameter("f"))

        assertEquals(
            SongFixOptions(
                id = "tr-42",
                origin = FixOrigin.Library,
                canReplace = true,
                canRequestFix = false,
                canEditMetadata = true,
                canPickManually = true,
                canPickStreamVersion = false,
                canOpenManage = true,
                roleReason = null,
                serverMode = "octo",
                putBack = PutBackInfo(
                    available = true,
                    action = "upgrade",
                    swappedAt = "2026-12-10T18:30:00Z",
                    wasSummary = "MP3 320 kbps",
                    nowSummary = "FLAC 16-bit 44.1 kHz",
                    summary = "Swapped during Better quality upgrade",
                ),
                activeFix = SongFixSnapshot(
                    fixId = "fx-7",
                    id = "tr-42",
                    issue = FixIssue.Instrumental,
                    mismatch = null,
                    state = "checking",
                    stageText = "Checking copy 2 of 4",
                    candidateIndex = 2,
                    candidateTotal = 4,
                    reloadMode = ReloadMode.Restart,
                    revision = "11",
                    detail = null,
                    putBackAvailable = true,
                    searchId = null,
                ),
                metadataPaths = MetadataPaths(
                    canLookupTags = true,
                    canSwapCover = true,
                    canChooseLyrics = true,
                    canOpenManage = true,
                ),
            ),
            options,
        )
        val activeFix = options.activeFix!!
        assertTrue(activeFix.isActive)
        assertFalse(activeFix.isTerminal)
    }

    @Test
    fun songFixOptionsReadsStreamOriginAndResilientDefaults() = runTest {
        answer(OPTIONS_STREAM)
        val options = client().songFixOptions("ext-99")
        assertEquals("ext-99", options.id)
        assertEquals(FixOrigin.Stream, options.origin)
        assertFalse(options.canReplace)
        assertTrue(options.canPickStreamVersion)
        assertFalse(options.canOpenManage)
        assertEquals("Turn on Library actions in server settings to let apps replace files.", options.roleReason)
        assertEquals("navidrome", options.serverMode)
        assertNull(options.putBack)
        assertNull(options.activeFix)
        assertTrue(options.metadataPaths.canChooseLyrics)
        assertFalse(options.metadataPaths.canOpenManage)

        answer(OPTIONS_UNKNOWN_ENUMS)
        val unknown = client().songFixOptions("tr-50")
        assertEquals(FixOrigin.Library, unknown.origin)
        assertNull(unknown.activeFix?.issue)
        assertNull(unknown.activeFix?.mismatch)
        assertEquals(ReloadMode.None, unknown.activeFix?.reloadMode)
    }

    @Test
    fun fixSongSendsPostFormBodyForReplaceWithIssueAndMismatch() = runTest {
        answer(FIX_WORKING)
        val snapshot = client().fixSong(
            id = "tr-42",
            action = SONG_FIX_ACTION_REPLACE,
            issue = FixIssue.WrongVersion,
            mismatch = WrongVersionKind.Clean,
        )
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/rest/fixSong", request.url.encodedPath)
        assertNull(request.url.queryParameter("id"))
        assertNull(request.url.queryParameter("action"))
        assertNull(request.url.queryParameter("issue"))
        assertNull(request.url.queryParameter("mismatch"))
        assertEquals(
            mapOf(
                "id" to "tr-42",
                "action" to "replace",
                "issue" to "wrongVersion",
                "mismatch" to "clean",
            ),
            form(request.body!!.utf8()),
        )

        assertEquals("fx-12", snapshot.fixId)
        assertEquals("tr-42", snapshot.id)
        assertEquals(FixIssue.WrongVersion, snapshot.issue)
        assertEquals(WrongVersionKind.Clean, snapshot.mismatch)
        assertEquals("searching", snapshot.state)
        assertEquals("Looking for an explicit copy", snapshot.stageText)
        assertEquals(1, snapshot.candidateIndex)
        assertEquals(5, snapshot.candidateTotal)
        assertEquals(ReloadMode.KeepPosition, snapshot.reloadMode)
        assertEquals("4", snapshot.revision)
        assertTrue(snapshot.isActive)
        assertFalse(snapshot.isTerminal)
    }

    @Test
    fun fixSongSendsPostFormForPutBackManualPickAndRequestFix() = runTest {
        answer(FIX_PUT_BACK_DONE)
        val putBack = client().fixSong(id = "tr-42", action = SONG_FIX_ACTION_PUT_BACK)
        val putBackRequest = server.takeRequest()
        assertEquals("POST", putBackRequest.method)
        assertEquals("/rest/fixSong", putBackRequest.url.encodedPath)
        assertEquals(mapOf("id" to "tr-42", "action" to "putBack"), form(putBackRequest.body!!.utf8()))
        assertTrue(putBack.isDone)
        assertTrue(putBack.isTerminal)
        assertEquals(ReloadMode.Restart, putBack.reloadMode)
        assertEquals("15", putBack.revision)

        answer(FIX_MANUAL_PICK)
        val manual = client().fixSong(
            id = "tr-42",
            action = SONG_FIX_ACTION_REPLACE,
            issue = FixIssue.Instrumental,
            manualPick = true,
        )
        val manualRequest = server.takeRequest()
        assertEquals("POST", manualRequest.method)
        assertEquals(
            mapOf(
                "id" to "tr-42",
                "action" to "replace",
                "issue" to "instrumental",
                "manualPick" to "true",
            ),
            form(manualRequest.body!!.utf8()),
        )
        assertEquals("srch-88", manual.searchId)
        assertTrue(manual.isTerminal)
        assertFalse(manual.isActive)

        answer(FIX_REQUESTED)
        val requested = client().fixSong(
            id = "tr-42",
            action = SONG_FIX_ACTION_REQUEST_FIX,
            issue = FixIssue.QualityGlitch,
            note = " Cuts off near the end ",
        )
        val requestedForm = form(server.takeRequest().body!!.utf8())
        assertEquals(
            mapOf(
                "id" to "tr-42",
                "action" to "requestFix",
                "issue" to "qualityGlitch",
                "note" to "Cuts off near the end",
            ),
            requestedForm,
        )
        assertTrue(requested.isRequested)
        assertTrue(requested.isTerminal)

        answer(FIX_REQUESTED)
        client().fixSong(
            id = "tr-42",
            action = SONG_FIX_ACTION_REQUEST_FIX,
            issue = FixIssue.Instrumental,
            note = "   ",
        )
        assertFalse(form(server.takeRequest().body!!.utf8()).containsKey("note"))
    }

    @Test
    fun songFixStatusSendsFixIdOrSongId() = runTest {
        answer(FIX_PUT_BACK_DONE)
        val byFixId = client().songFixStatus(fixId = "fx-12")
        val first = server.takeRequest()
        assertEquals("GET", first.method)
        assertEquals("/rest/getSongFixStatus", first.url.encodedPath)
        assertEquals("fx-12", first.url.queryParameter("fixId"))
        assertNull(first.url.queryParameter("id"))
        assertTrue(byFixId.isDone)

        answer(FIX_WORKING)
        val bySongId = client().songFixStatus(songId = "tr-42")
        val second = server.takeRequest()
        assertEquals("GET", second.method)
        assertEquals("/rest/getSongFixStatus", second.url.encodedPath)
        assertNull(second.url.queryParameter("fixId"))
        assertEquals("tr-42", second.url.queryParameter("id"))
        assertEquals("fx-12", bySongId.fixId)
    }

    @Test
    fun songFixMissingPayloadAndErrorsThrowSubsonicException() = runTest {
        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo"}}""")
        try {
            client().songFixOptions("tr-1")
            fail("missing songFixOptions must fail")
        } catch (e: SubsonicException.Server) {
            assertEquals("Missing \"songFixOptions\" in the answer", e.message)
        }

        answer("""{"subsonic-response":{"status":"failed","version":"1.16.1","type":"octo","error":{"code":50,"message":"Not allowed"}}}""")
        try {
            client().fixSong("tr-1", SONG_FIX_ACTION_PUT_BACK)
            fail("server error must fail")
        } catch (e: SubsonicException.Server) {
            assertEquals(50, e.code)
            assertEquals("Not allowed", e.message)
        }

        answer("""{"subsonic-response":{"status":"failed","version":"1.16.1","type":"octo","error":{"code":70,"message":"Fix not found"}}}""")
        try {
            client().songFixStatus(fixId = "missing")
            fail("not found must fail")
        } catch (e: SubsonicException.NotFound) {
            assertEquals("Fix not found", e.message)
        }
    }

    @Test
    fun familyRequestsDecodeFixKindAndSpecWhileStayingBackwardCompatible() = runTest {
        answer(FAMILY_REQUESTS_WITH_FIX)
        val requests = client().familyRequests(all = true)
        assertEquals(3, requests.size)

        val wrongVersion = requests[0]
        assertEquals(FamilyRequestKind.Fix, wrongVersion.kind)
        assertEquals(FixRequestSpec(issue = "wrongVersion", mismatch = "clean", songId = "tr-7"), wrongVersion.fix)
        assertEquals("Clean copy instead of explicit", wrongVersion.note)
        assertEquals(FamilyRequestState.Pending, wrongVersion.state)

        val instrumental = requests[1]
        assertEquals(FamilyRequestKind.Fix, instrumental.kind)
        assertEquals(FixRequestSpec(issue = "instrumental", mismatch = null, songId = null), instrumental.fix)

        val legacy = requests[2]
        assertEquals(FamilyRequestKind.Song, legacy.kind)
        assertNull(legacy.fix)
    }

    @Test
    fun songFixExtensionConstantAndSupportDetectionMatchContract() = runTest {
        assertEquals("octoSongFix", SONG_FIX_EXTENSION)
        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[{"name":"octoSongFix","versions":[1]}]}}""")
        assertTrue(client().supports(SONG_FIX_EXTENSION))
        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[{"name":"octoStreamVersions","versions":[1]}]}}""")
        assertFalse(client().supports(SONG_FIX_EXTENSION))
    }

    private companion object {
        const val OPTIONS_LIBRARY =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFixOptions":{"id":"tr-42","origin":"library","canReplace":true,"canRequestFix":false,"canEditMetadata":true,"canPickManually":true,"canPickStreamVersion":false,"canOpenManage":true,"roleReason":null,"serverMode":"octo","putBack":{"available":true,"action":"upgrade","swappedAt":"2026-12-10T18:30:00Z","wasSummary":"MP3 320 kbps","nowSummary":"FLAC 16-bit 44.1 kHz","summary":"Swapped during Better quality upgrade"},"activeFix":{"fixId":"fx-7","id":"tr-42","issue":"instrumental","mismatch":null,"state":"checking","stageText":"Checking copy 2 of 4","candidateIndex":2,"candidateTotal":4,"reloadMode":"restart","revision":11,"detail":null,"putBackAvailable":true,"searchId":null},"metadataPaths":{"canLookupTags":true,"canSwapCover":true,"canChooseLyrics":true,"canOpenManage":true}}}}"""
        const val OPTIONS_STREAM =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFixOptions":{"id":"ext-99","origin":"stream","canReplace":false,"canRequestFix":false,"canEditMetadata":false,"canPickManually":false,"canPickStreamVersion":true,"canOpenManage":false,"roleReason":"Turn on Library actions in server settings to let apps replace files.","serverMode":"navidrome","putBack":null,"activeFix":null,"metadataPaths":{"canLookupTags":false,"canSwapCover":false,"canChooseLyrics":true,"canOpenManage":false}}}}"""
        const val OPTIONS_UNKNOWN_ENUMS =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFixOptions":{"id":"tr-50","origin":"futureOrigin","activeFix":{"id":"tr-50","issue":"futureIssue","mismatch":"futureMismatch","state":"working","reloadMode":"futureMode"}}}}"""
        const val FIX_WORKING =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFix":{"fixId":"fx-12","id":"tr-42","issue":"wrongVersion","mismatch":"clean","state":"searching","stageText":"Looking for an explicit copy","candidateIndex":1,"candidateTotal":5,"reloadMode":"keepPosition","revision":"4","detail":null,"putBackAvailable":false,"searchId":null}}}"""
        const val FIX_PUT_BACK_DONE =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFix":{"fixId":"fx-13","id":"tr-42","issue":null,"mismatch":null,"state":"done","stageText":null,"candidateIndex":null,"candidateTotal":null,"reloadMode":"restart","revision":15,"detail":"Restored original copy","putBackAvailable":false,"searchId":null}}}"""
        const val FIX_MANUAL_PICK =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFix":{"fixId":"fx-14","id":"tr-42","issue":"instrumental","mismatch":null,"state":"manualPick","stageText":null,"candidateIndex":null,"candidateTotal":null,"reloadMode":"none","revision":null,"detail":null,"putBackAvailable":false,"searchId":"srch-88"}}}"""
        const val FIX_REQUESTED =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","songFix":{"fixId":"fx-15","id":"tr-42","issue":"qualityGlitch","mismatch":null,"state":"requested","stageText":null,"candidateIndex":null,"candidateTotal":null,"reloadMode":"none","revision":null,"detail":"Sent to family manager","putBackAvailable":false,"searchId":null}}}"""
        const val FAMILY_REQUESTS_WITH_FIX =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"octo","familyRequests":{"request":[{"id":"r_fix1","username":"alex","displayName":"Alex","kind":"Fix","target":"tr-7","title":"Wick Man","artist":"Drake","album":"For All The Dogs","quality":"Best","state":"Pending","created":"2026-12-10T20:00:00Z","note":"Clean copy instead of explicit","fix":{"issue":"wrongVersion","mismatch":"clean","songId":"tr-7"}},{"id":"r_fix2","username":"sam","displayName":"Sam","kind":"Fix","target":"tr-8","title":"Track Two","artist":"Artist","quality":"Flac","state":"Pending","created":"2026-12-10T20:05:00Z","fix":{"issue":"instrumental"}},{"id":"r_legacy","username":"alex","displayName":"Alex","kind":"Song","target":"ext-1","title":"Old Request","artist":"Artist","quality":"Flac","state":"Pending","created":"2026-12-10T20:10:00Z"}]}}}"""
    }
}

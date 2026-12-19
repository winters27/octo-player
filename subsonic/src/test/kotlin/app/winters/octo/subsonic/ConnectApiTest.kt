// Octo Connect's wire contract against a pretend server: the event stream's framing, a refused
// sign-in on the stream, each call's signed JSON body and answer, actions read back as sent, and
// the places, take-here and report fields of octoConnect 2.
package app.winters.octo.subsonic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.util.concurrent.TimeUnit

class ConnectApiTest {
    private val server = MockWebServer()
    private val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun api() = ConnectApi(SubsonicClient(server.url("/"), Credentials("winters", "secret"), http))

    private fun ok(payload: String) = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","octoConnect":$payload}}""")
        .build()

    private fun failed(code: Int) = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"Wrong"}}}""")
        .build()

    private fun stream(text: String) = MockResponse.Builder()
        .addHeader("Content-Type", "text/event-stream")
        .body(text)
        .build()

    @Test
    fun theStreamJoinsDataLinesSkipsKeepalivesAndReadsEveryEvent() = runBlocking {
        server.enqueue(
            stream(
                ": keepalive\r\n\r\n" +
                    "event: snapshot\r\n" +
                    "data: {\"serverNowMs\":10,\"selfDeviceId\":\"me\",\"activeDeviceId\":\"pc\",\"activeRevision\":3,\n" +
                    "data: \"devices\":[{\"deviceId\":\"pc\",\"name\":\"PC\",\"playing\":true,\"positionMs\":5000,\"brandNew\":1}]}\n\n" +
                    "event: command\n" +
                    "data: {\"commandId\":\"c1\",\"fromDeviceId\":\"pc\",\"fromDeviceName\":\"PC\",\"serverNowMs\":11,\"action\":{\"type\":\"seek\",\"positionMs\":42000}}\n\n" +
                    "event: command\n" +
                    "data: {\"commandId\":\"c2\",\"action\":{\"type\":\"pauseSystem\",\"reason\":\"transferred\",\"byDeviceName\":\"Phone\"}}\n\n" +
                    "event: commandAck\n" +
                    "data: {\"commandId\":\"c9\",\"targetDeviceId\":\"pc\",\"ok\":false,\"errorCode\":\"timeout\"}\n\n" +
                    "event: mystery\ndata: {}\n\n" +
                    "event: revoked\ndata: {\"reason\":\"session_revoked\"}\n\n",
            ),
        )
        val seen = mutableListOf<ConnectEvent>()
        api().events { seen += it }
        assertEquals(5, seen.size)
        val snapshot = (seen[0] as ConnectEvent.Snapshot).devices
        assertEquals("me", snapshot.selfDeviceId)
        assertEquals(5000L, snapshot.devices.single().positionMs)
        val seek = (seen[1] as ConnectEvent.Command).command
        assertEquals(ConnectAction.Seek(42000), seek.action)
        assertEquals("PC", seek.fromDeviceName)
        assertEquals(ConnectAction.PauseSystem("transferred", "Phone"), (seen[2] as ConnectEvent.Command).command.action)
        assertEquals("timeout", (seen[3] as ConnectEvent.CommandAck).ack.errorCode)
        assertEquals(ConnectEvent.Revoked("session_revoked"), seen[4])
        val request = server.takeRequest()
        assertEquals("text/event-stream", request.headers["Accept"])
        assertEquals("json", request.url.queryParameter("f"))
        assertEquals("winters", request.url.queryParameter("u"))
    }

    @Test
    fun aRefusedSignInOnTheStreamIsTheServersOwnError() = runBlocking {
        server.enqueue(failed(40))
        try {
            api().events { fail("no events") }
            fail("the stream should refuse")
        } catch (e: SubsonicException.WrongCredentials) {
            assertTrue(40 in CONNECT_STOP_CODES)
        }
        server.enqueue(failed(41))
        try {
            api().events { fail("no events") }
            fail("the stream should refuse")
        } catch (e: SubsonicException.AuthNotSupported) {
            assertTrue(e.stopsConnect())
        }
        server.enqueue(failed(50))
        try {
            api().events { fail("no events") }
            fail("the stream should refuse")
        } catch (e: SubsonicException.Server) {
            assertTrue(e.stopsConnect())
        }
        assertFalse(SubsonicException.Server(0, "busy").stopsConnect())
        assertFalse(SubsonicException.Unreachable(java.io.IOException("gone")).stopsConnect())
    }

    @Test
    fun aGatewayRefusingTheStreamStopsConnectInsteadOfRetrying() = runBlocking {
        for (status in listOf(401, 403)) {
            server.enqueue(MockResponse.Builder().code(status).addHeader("Content-Type", "text/html").body("<html>Sign in</html>").build())
            try {
                api().events { fail("no events") }
                fail("the stream should refuse")
            } catch (e: SubsonicException.NotSubsonic) {
                assertEquals(status, e.status)
                assertTrue("$status stops Connect", e.stopsConnect())
            }
        }
        assertFalse(SubsonicException.NotSubsonic(NOT_LIKE_SUBSONIC, 502).stopsConnect())
    }

    @Test
    fun cancellingTheStreamClosesItsSocketAtOnce() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "text/event-stream")
                .body(": keepalive\n\n")
                .bodyDelay(30, TimeUnit.SECONDS)
                .build(),
        )
        val reading = launch(Dispatchers.Default) { api().events { } }
        server.takeRequest()
        delay(200)
        val started = System.nanoTime()
        val ended = withTimeoutOrNull(3_000) { reading.cancelAndJoin() }
        assertTrue("the stream let go within 3 s of cancel, not after the 45 s idle limit", ended != null)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
    }

    @Test
    fun aStreamThatEndsReturnsSoTheCallerReconnects() = runBlocking {
        server.enqueue(stream("event: devices\ndata: {\"devices\":[]}\n\n"))
        var count = 0
        api().events { count += 1 }
        assertEquals(1, count)
    }

    @Test
    fun callsPostSignedJsonAndReadTheirAnswers() = runBlocking {
        server.enqueue(ok("""{"accepted":true,"commandId":"c1"}"""))
        server.enqueue(ok("""{"ok":true}"""))
        server.enqueue(ok("""{"ok":true,"skippedLocalCount":2,"sleepTimerDropped":true}"""))
        server.enqueue(ok("""{"ok":true,"revision":7}"""))
        server.enqueue(ok("""{"ok":true}"""))
        server.enqueue(ok("""{"serverNowMs":5,"devices":[{"deviceId":"pc"}]}"""))
        val api = api()
        assertTrue(api.command("pc", "c1", ConnectAction.PlayTracks(listOf("a", "b"), startIndex = 1)).accepted)
        api.ack("c7", "phone", ok = false, errorCode = "autoplay_blocked", message = null)
        val moved = api.transfer("pc", null, play = true)
        assertEquals(2, moved.skippedLocalCount)
        assertTrue(moved.sleepTimerDropped)
        assertEquals(7L, api.report(ConnectReport(name = "Phone", playing = true, queueRevision = 3)).revision)
        api.leave()
        assertEquals("pc", api.devices().devices.single().deviceId)

        val bodies = List(6) { server.takeRequest() }
        assertTrue(bodies.all { it.method == "POST" && it.url.queryParameter("u") == "winters" })
        assertEquals(
            listOf("octoConnectCommand", "octoConnectAck", "octoConnectTransfer", "octoConnectState", "octoConnectLeave", "octoConnectDevices"),
            bodies.map { it.url.pathSegments.last() },
        )
        val command = Json.parseToJsonElement(bodies[0].body!!.utf8()).jsonObject
        assertEquals("pc", command["targetDeviceId"]!!.jsonPrimitive.content)
        assertEquals("playTracks", command["action"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("1", command["action"]!!.jsonObject["startIndex"]!!.jsonPrimitive.content)
        val ack = Json.parseToJsonElement(bodies[1].body!!.utf8()).jsonObject
        assertEquals("phone", ack["fromDeviceId"]!!.jsonPrimitive.content)
        assertFalse("message" in ack)
        val report = Json.parseToJsonElement(bodies[3].body!!.utf8()).jsonObject
        assertEquals("3", report["queueRevision"]!!.jsonPrimitive.content)
        assertFalse("a queue left out keeps its last value", "queueTrackIds" in report)
        assertTrue(bodies.all { it.headers["Content-Type"].orEmpty().startsWith("application/json") })
    }

    @Test
    fun aRefusedCommandSaysWhyWithoutThrowing() = runBlocking {
        server.enqueue(ok("""{"ok":false,"errorCode":"rate_limited","message":"Too many"}"""))
        val reply = api().command("pc", "c1", ConnectAction.Next)
        assertFalse(reply.accepted)
        assertEquals("rate_limited", reply.errorCode)
    }

    @Test
    fun everyActionReadsBackAsItWasSent() {
        val actions = listOf(
            ConnectAction.Play, ConnectAction.Pause, ConnectAction.TogglePlay, ConnectAction.Stop,
            ConnectAction.Next, ConnectAction.Previous, ConnectAction.Seek(1200),
            ConnectAction.SetVolume(0.5f, muted = true), ConnectAction.StepVolume(-0.05f),
            ConnectAction.SetShuffle(true), ConnectAction.SetRepeat(ConnectRepeat.ONE),
            ConnectAction.JumpTo(3, "t3"), ConnectAction.PlayTracks(listOf("a"), 0, 900, true, "seed"),
            ConnectAction.PlayNext(listOf("b")), ConnectAction.AddToQueue(listOf("c", "d")),
            ConnectAction.MoveQueueItem(4, 2, 9), ConnectAction.RemoveQueueItem(1, "x", 9),
            ConnectAction.ClearUpcoming, ConnectAction.PlayRadio(stationId = "st1"), ConnectAction.CancelSleepTimer,
            ConnectAction.PauseSystem("transfer_expired", "PC"),
            ConnectAction.PauseSystem("transfer_expired", "PC", commandId = "k1"),
            ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("a", "b"), startIndex = 1, positionMs = 3000, expiresAtServerMs = 99)),
            ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("a"), positionMs = 3000, positionAtServerMs = 1_700_000_000_000)),
            ConnectAction.LoadTransfer(ConnectLoadTransfer(queueTrackIds = listOf("a"), expiresAtServerMs = 99, giveUpAtServerMs = 30_099)),
        )
        for (action in actions) assertEquals(action, ConnectAction.fromJson(action.toJson()))
        assertEquals(ConnectAction.Unknown("teleport"), ConnectAction.fromJson(Json.parseToJsonElement("""{"type":"teleport"}""").jsonObject))
    }

    @Test
    fun theServersOwnActionsAreNeverSent() = runBlocking {
        try {
            api().command("pc", "c1", ConnectAction.PauseSystem("transferred", null))
            fail("pauseSystem is the server's")
        } catch (e: IllegalArgumentException) {
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun aMoveCarriesWhenTheTargetGivesUp() {
        val json = Json.parseToJsonElement("""{"type":"loadTransfer","queueTrackIds":["a"],"expiresAtServerMs":99,"giveUpAtServerMs":30099}""").jsonObject
        assertEquals(30_099L, (ConnectAction.fromJson(json) as ConnectAction.LoadTransfer).load.giveUpAtServerMs)
        val old = Json.parseToJsonElement("""{"type":"loadTransfer","queueTrackIds":["a"],"expiresAtServerMs":99}""").jsonObject
        assertNull("an older server sends none", (ConnectAction.fromJson(old) as ConnectAction.LoadTransfer).load.giveUpAtServerMs)
    }

    @Test
    fun aProgressAckSaysProgressAndNeverOk() = runBlocking {
        server.enqueue(ok("""{"ok":false,"errorCode":"transfer_expired"}"""))
        val reply = api().progress("m1", "phone")
        assertEquals("transfer_expired", reply.errorCode)
        val request = server.takeRequest()
        assertEquals("octoConnectAck", request.url.pathSegments.last())
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals("m1", body["commandId"]!!.jsonPrimitive.content)
        assertEquals("phone", body["fromDeviceId"]!!.jsonPrimitive.content)
        assertEquals("true", body["progress"]!!.jsonPrimitive.content)
        assertFalse("a progress ack is never an answer", "ok" in body)
    }

    @Test
    fun movesAndTakeHereReadForFortySecondsAndNeverLessThanTheClient() {
        val phone = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build())
        assertEquals(40_000, phone.connectMoveHttp.readTimeoutMillis)
        val computer = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build())
        assertEquals(60_000, computer.connectMoveHttp.readTimeoutMillis)
        assertEquals(setOf("octoConnectTransfer", "octoConnectResume"), CONNECT_MOVE_ENDPOINTS)
    }

    @Test
    fun aMoveAnsweredAfterTheClientsOwnReadTimeoutStillArrives() = runBlocking {
        val quick = OkHttpClient.Builder().retryOnConnectionFailure(false).readTimeout(300, TimeUnit.MILLISECONDS).build()
        val client = SubsonicClient(server.url("/"), Credentials("winters", "secret"), quick)
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok","version":"1.16.1","octoConnect":{"ok":true}}}""").headersDelay(800, TimeUnit.MILLISECONDS).build())
        assertTrue(ConnectApi(client).transfer("pc", null, play = true).ok)
    }

    @Test
    fun theStreamGivesUpAfterFortyFiveQuietSecondsAndNeverRetriesOnItsOwn() {
        val client = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())
        val stream = client.connectStreamHttp
        assertEquals(45_000, stream.readTimeoutMillis)
        assertEquals(0, stream.callTimeoutMillis)
        assertFalse(stream.retryOnConnectionFailure)
    }

    @Test
    fun placesAbsentIsNullEmptyIsEmpty() {
        fun read(json: String) = (ConnectEvent.parse("devices", json) as ConnectEvent.Devices).devices
        val absent = read("""{"serverNowMs":5,"devices":[]}""")
        assertNull("an older server sends no places", absent.places)
        assertFalse(absent.placesUnavailable)
        assertEquals(emptyList<ConnectPlace>(), read("""{"devices":[],"places":[]}""").places)
        val unavailable = read("""{"devices":[],"placesUnavailable":true}""")
        assertNull(unavailable.places)
        assertTrue(unavailable.placesUnavailable)
    }

    @Test
    fun aPlaceRowThatCannotBeReadIsSkippedAndTheRestKept() {
        val data = """{"serverNowMs":9,"selfDeviceId":"c_me","selfBaseDeviceId":"x_me",
            "devices":[{"deviceId":"c_pc","baseDeviceId":"x_pc","name":"PC"}],
            "places":[
              {"baseDeviceId":"x_pc","deviceId":"c_pc","name":"PC","platform":"windows","live":true,"playing":true,
               "session":7,"playedAtServerMs":8,"positionMs":134000,"positionAtServerMs":6,
               "current":{"trackId":"s1","title":"Song"},"queueCount":52,"brandNew":true},
              {"baseDeviceId":"x_bad","live":"sometimes","current":{"trackId":"s2"}},
              {"deviceId":"c_nobase","current":{"trackId":"s3"}},
              {"baseDeviceId":"x_empty","name":"Empty"},
              {"baseDeviceId":"x_tab","deviceId":null,"name":"Tab","session":3,"current":{"trackId":"s4"}}
            ]}"""
        val devices = (ConnectEvent.parse("snapshot", data) as ConnectEvent.Snapshot).devices
        assertEquals("x_me", devices.selfBaseDeviceId)
        assertEquals("x_pc", devices.devices.single().baseDeviceId)
        val places = devices.places!!
        assertEquals(listOf("x_pc", "x_tab"), places.map { it.baseDeviceId })
        val pc = places[0]
        assertTrue(pc.live && pc.playing)
        assertEquals(7L, pc.session)
        assertEquals(134_000L, pc.positionMs)
        assertEquals(6L, pc.positionAtServerMs)
        assertEquals("s1", pc.trackId)
        assertEquals(52L, pc.queueCount)
        assertNull(places[1].deviceId)
    }

    @Test
    fun theStaleFrameIsItsOwnEventAndNeverARevocation() {
        assertEquals(ConnectEvent.Stale("stale"), ConnectEvent.parse("stale", """{"reason":"stale"}"""))
    }

    @Test
    fun aReportCarriesItsHeartbeatListAndOfflinePlayOnlyWhenSet() {
        fun encode(report: ConnectReport) = Json.parseToJsonElement(connectJson.encodeToString(ConnectReport.serializer(), report)).jsonObject
        val plain = encode(ConnectReport(playing = true))
        for (key in listOf("heartbeatMs", "listSerial", "playedOffline", "playedOfflineAtServerMs")) assertFalse(key, key in plain)
        val full = encode(ConnectReport(playing = true, heartbeatMs = 10_000, listSerial = 1_765_000_000_000, playedOffline = true, playedOfflineAtServerMs = 42))
        assertEquals("10000", full["heartbeatMs"]!!.jsonPrimitive.content)
        assertEquals("1765000000000", full["listSerial"]!!.jsonPrimitive.content)
        assertEquals("true", full["playedOffline"]!!.jsonPrimitive.content)
        assertEquals("42", full["playedOfflineAtServerMs"]!!.jsonPrimitive.content)
    }

    @Test
    fun takeHereSendsTheInstallTheSongAndTheseCapabilitiesAndReadsEachAnswer() = runBlocking {
        server.enqueue(ok("""{"ok":true,"mode":"moved","fromDevicePaused":true}"""))
        server.enqueue(
            ok(
                """{"ok":true,"mode":"local","action":{"type":"loadTransfer","queueTrackIds":["a","b"],"startIndex":1,
                "positionMs":61000,"play":true,"positionAtServerMs":null,"sleepTimer":null}}""",
            ),
        )
        server.enqueue(ok("""{"ok":false,"errorCode":"changed"}"""))
        server.enqueue(ok("""{"ok":true,"errorCode":"unknown_command"}"""))
        val api = api()
        val caps = ConnectCapabilities(canReceivePlayback = true)
        val moved = api.resume("x_pc", "s1", caps)
        assertEquals(ConnectResumeReply.MOVED, moved.mode)
        assertTrue(moved.fromDevicePaused)
        val local = api.resume("x_pc", null, caps)
        assertEquals(ConnectResumeReply.LOCAL, local.mode)
        assertEquals(listOf("a", "b"), local.action!!.queueTrackIds)
        assertEquals(61_000L, local.action!!.positionMs)
        assertNull(local.action!!.positionAtServerMs)
        assertNull(local.action!!.expiresAtServerMs)
        assertEquals(ConnectErrorCode.CHANGED, api.resume("x_pc", "s1", caps).errorCode)
        assertEquals(ConnectErrorCode.UNKNOWN_COMMAND, api.ack("c1", "pc", ok = true, errorCode = null, message = null).errorCode)

        val first = server.takeRequest()
        assertEquals("octoConnectResume", first.url.pathSegments.last())
        val body = Json.parseToJsonElement(first.body!!.utf8()).jsonObject
        assertEquals("x_pc", body["fromBaseDeviceId"]!!.jsonPrimitive.content)
        assertEquals("s1", body["expectTrackId"]!!.jsonPrimitive.content)
        assertEquals("true", body["capabilities"]!!.jsonObject["canReceivePlayback"]!!.jsonPrimitive.content)
        val second = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("a song left open is sent as null", kotlinx.serialization.json.JsonNull, second["expectTrackId"])
    }

    @Test
    fun theParserHandlesSplitFramesAndDefaultNames() {
        val frames = mutableListOf<Pair<String, String>>()
        val parser = SseParser { name, data -> frames += name to data }
        listOf("data: one", "data:two", "", "event: x", "", "data", "").forEach(parser::line)
        assertEquals(listOf("message" to "one\ntwo", "message" to ""), frames)
    }
}

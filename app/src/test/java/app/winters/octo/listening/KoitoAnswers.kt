// A stand-in that answers as a real Koito does (checked against
// gabehf/koito, 2026-12-13): the two ListenBrainz calls under
// /apis/listenbrainz, and its own web page, with a 200, everywhere else.
package app.winters.octo.listening

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

internal fun fixture(name: String): File =
    generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "fixtures/listens/$name") }.first(File::isFile)

internal class KoitoAnswers(private val key: String, private val user: String = "admin") : Dispatcher() {
    val batches = CopyOnWriteArrayList<List<Long>>()
    val keysSeen = CopyOnWriteArrayList<String>()

    @Volatile var down = false

    @Volatile var submit: () -> MockResponse = { json(200, """{"status": "ok"}""") }

    override fun dispatch(request: RecordedRequest): MockResponse {
        if (down) return MockResponse.Builder().code(502).body("<h1>Bad gateway</h1>").build()
        val auth = request.headers["Authorization"]
        auth?.let(keysSeen::add)
        val allowed = auth == "Token $key"
        return when (request.url.encodedPath) {
            "/apis/listenbrainz/1/validate-token" ->
                if (allowed) json(200, """{"code":200,"message":"Token valid.","valid":true,"user_name":"$user"}""") else unauthorized()
            "/apis/listenbrainz/1/submit-listens" -> if (allowed) submit().also { note(request, it) } else unauthorized()
            else -> MockResponse.Builder().body("<!DOCTYPE html><title>Koito</title>").build()
        }
    }

    private fun note(request: RecordedRequest, answer: MockResponse) {
        val sent = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        if (answer.code != 200 || sent.getValue("listen_type").jsonPrimitive.content == "playing_now") return
        batches += sent.getValue("payload").jsonArray.map { it.jsonObject.getValue("listened_at").jsonPrimitive.long }
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    private fun unauthorized() = json(401, """{"error":"unauthorized"}""")
}

package app.winters.octo.data

import app.winters.octo.diagnostics.crash.isOctoServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject

val Session.runsOcto: Boolean get() = isOctoServer(isOcto, serverType, extensions)

// Asks whether the server is Octo by reading its status page, through the
// client checking the server, so its headers, certificates and sign-in page
// session are the check's own. Only answers on the home network: the admin
// pages are not exposed through the tunnel.
class OctoProbe @Inject constructor() {
    suspend fun adminReachable(http: OkHttpClient, base: HttpUrl): Boolean = withContext(Dispatchers.IO) {
        val quick = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        val url = base.newBuilder().addPathSegments("api/admin/status").build()
        runCatching {
            quick.newCall(Request.Builder().url(url).build()).execute().use { response ->
                response.isSuccessful &&
                    Json.parseToJsonElement(response.body.string()).jsonObject.containsKey("octo")
            }
        }.getOrDefault(false)
    }
}

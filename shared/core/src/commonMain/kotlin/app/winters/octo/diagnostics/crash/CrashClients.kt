package app.winters.octo.diagnostics.crash

import app.winters.octo.subsonic.CrashAnswer
import app.winters.octo.subsonic.CrashUpload
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

// What an app needs to send for one stored server. `http` is the app's own client
// for that server (its pins, gateway headers, certificate and device id); the
// poster gives it the crash upload's own timeouts and no redirects. `sign` adds
// the sign-in to an address, with a fresh salt each time. `letGo` releases
// whatever opening the client held.
interface CrashClient {
    val main: HttpUrl
    val home: HttpUrl?
    val http: OkHttpClient
    fun sign(url: HttpUrl): HttpUrl
    fun letGo()
}

sealed interface ClientOpen {
    data class Ready(val client: CrashClient) : ClientOpen

    // The password store cannot open the saved password (a restored phone, or no
    // remembered sign-in on desktop).
    data object NoPassword : ClientOpen

    // The server's address is plain http away from home.
    data object NeedsHttps : ClientOpen
}

// Stored server id to a client, built only from the stored list.
fun interface CrashClients {
    suspend fun open(serverId: String): ClientOpen
}

// Sends one report's JSON over a client; blocking, so callers use the IO
// dispatcher. Throws IOException when the server cannot be reached.
fun interface CrashPoster {
    @Throws(IOException::class)
    fun post(client: CrashClient, json: String): CrashAnswer
}

object CrashTransport : CrashPoster {
    // Whether a failure is a TLS one (a pin mismatch, an untrusted certificate, a
    // handshake), which the home address would not cure.
    fun isTls(error: Throwable): Boolean {
        var current: Throwable? = error
        var steps = 0
        while (current != null && steps < 8) {
            if (current is SSLException || current is CertificateException) return true
            current = current.cause
            steps++
        }
        return false
    }

    // The main address first; on an unreachable answer that is not a TLS
    // failure, the home address. When both fail the first failure is thrown with
    // the second added to it.
    override fun post(client: CrashClient, json: String): CrashAnswer {
        val upload = CrashUpload(client.http, client::sign)
        try {
            return upload.post(client.main, json)
        } catch (first: IOException) {
            val home = client.home
            if (home == null || isTls(first)) throw first
            try {
                return upload.post(home, json)
            } catch (second: IOException) {
                first.addSuppressed(second)
                throw first
            }
        }
    }
}

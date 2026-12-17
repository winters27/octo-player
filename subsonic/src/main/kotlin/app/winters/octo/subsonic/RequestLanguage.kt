// The language a person reads the app in, told to their Octo server on every request as
// X-Octo-Language, so the words the server answers with come in that language too. The app sets
// `RequestLanguage.code` whenever its language changes (OctoStrings.setLocale); every request
// reads it as it leaves. ServerHeaders adds it to each hop to the server's own addresses, and
// every SubsonicClient and FamilyWeb adds it through `speakingTo` on hops to its own server, so
// calls made before a server's headers exist (the first sign-in, joining with an invite, a
// hand-over on a new device) carry it too. No other host ever gets it.
package app.winters.octo.subsonic

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

const val LANGUAGE_HEADER = "X-Octo-Language"

object RequestLanguage {
    @Volatile
    var code: String = ServerWords.ENGLISH
}

fun OkHttpClient.speakingTo(server: HttpUrl): OkHttpClient = speakingTo { serverOrigins(server, null) }

fun OkHttpClient.speakingTo(origins: () -> Set<String>): OkHttpClient =
    newBuilder().addNetworkInterceptor(LanguageTo(origins)).build()

private class LanguageTo(private val origins: () -> Set<String>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (origin(request.url) !in origins()) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(LANGUAGE_HEADER, RequestLanguage.code).build())
    }
}

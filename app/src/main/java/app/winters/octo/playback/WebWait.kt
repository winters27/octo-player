// A song from the web turned away for now (HTTP 429 from an Octo server while YouTube limits it):
// how many seconds to wait before trying again, from the answer's Retry-After (whole seconds,
// capped by the shared rule), a minute when it gives none, and null for every other failure.
// Such a failure is final for the loader, so the player pauses at once instead of retrying.
package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import app.winters.octo.ui.imports.retryAfterSeconds
import com.google.common.net.HttpHeaders

const val TOO_MANY_REQUESTS = 429
const val WEB_WAIT_DEFAULT_SECONDS = 60

@OptIn(UnstableApi::class)
fun webWaitIn(error: Throwable): Int? {
    val refused = generateSequence(error) { it.cause }.take(16)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull { it.responseCode == TOO_MANY_REQUESTS } ?: return null
    val header = refused.headerFields.entries.firstOrNull { it.key?.equals(HttpHeaders.RETRY_AFTER, ignoreCase = true) == true }?.value?.firstOrNull()
    return retryAfterSeconds(header) ?: WEB_WAIT_DEFAULT_SECONDS
}

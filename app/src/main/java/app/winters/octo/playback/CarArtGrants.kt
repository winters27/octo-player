package app.winters.octo.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.concurrent.atomic.AtomicInteger

// The read grants on cover addresses that one playback service gives the
// apps that browse it (a car's screen, a Bluetooth stereo). Nothing those
// apps do says when they stopped browsing, so the grants last as long as
// the service: `close`, as the service is destroyed, takes back in one call
// every grant under the covers' authority, those an earlier process made
// too. A closed one grants nothing more, so an answer still being made as
// the service ends leaves no grant behind. Making one takes nothing back:
// after a restart, a car still showing a list reads its covers through the
// grants it already had.
class CarArtGrants(
    private val grantOne: (packageName: String, uri: Uri) -> Unit,
    private val revokeEvery: (root: Uri) -> Unit,
    private val root: Uri,
) {
    private val lock = Any()
    private var closed = false
    private val packages = HashSet<String>()
    private val granted = HashMap<String, HashSet<Uri>>()

    // Lets `packageName` read each of `uris`, unless the service has ended.
    // A cover granted before adds nothing the system keeps, and skipping it
    // avoids repeat binder work on queue updates.
    fun grant(packageName: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            val seen = granted.getOrPut(packageName) { HashSet() }
            uris.forEach { uri -> if (seen.add(uri)) grantOne(packageName, uri) }
            packages += packageName
            packagesHeld.set(packages.size)
        }
    }

    // Takes back every grant under the authority, once.
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            revokeEvery(root)
            packages.clear()
            granted.clear()
            packagesHeld.set(0)
        }
    }

    companion object {
        // How many apps the running service has granted covers to, for the
        // memory log.
        val packagesHeld = AtomicInteger(0)

        // The address every cover a car reads sits under.
        fun authorityRoot(): Uri = Uri.parse("content://${ArtworkProvider.AUTHORITY}")

        // A service's grants, made and taken back through the system.
        fun of(context: Context): CarArtGrants = CarArtGrants(
            grantOne = { packageName, uri ->
                runCatching { context.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            },
            revokeEvery = { root -> context.revokeUriPermission(root, Intent.FLAG_GRANT_READ_URI_PERMISSION) },
            root = authorityRoot(),
        )
    }
}

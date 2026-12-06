package app.winters.octo.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.concurrent.atomic.AtomicInteger

// The read grants on cover addresses that one playback service gives the
// apps that browse it (a car's screen, a Bluetooth stereo). Nothing those
// apps do says when they stopped browsing, so the grants last as long as
// the service, bounded per package and by package count with oldest grants
// revoked as new ones arrive; `close`, as the service is destroyed, takes
// back in one call every grant under the covers' authority, those an
// earlier process made too. A closed one grants nothing more, so an answer
// still being made as the service ends leaves no grant behind. Making one
// takes nothing back: after a restart, a car still showing a list reads its
// covers through the grants it already had.
class CarArtGrants(
    private val grantOne: (packageName: String, uri: Uri) -> Unit,
    private val revokeEvery: (root: Uri) -> Unit,
    private val root: Uri,
    private val revokeOne: (packageName: String, uri: Uri) -> Unit = { _, _ -> },
    private val maxPerPackage: Int = MAX_PER_PACKAGE,
    private val maxPackages: Int = MAX_PACKAGES,
) {
    init {
        require(maxPerPackage > 0 && maxPackages > 0)
    }

    private val lock = Any()
    private var closed = false
    private val granted = LinkedHashMap<String, LinkedHashSet<Uri>>()

    // Lets `packageName` read each of `uris` in priority order, capped to
    // `maxPerPackage`, unless the service has ended. A cover granted before
    // adds nothing the system keeps and is refreshed in LRU order, while the
    // oldest covers or packages past the cap are revoked individually.
    fun grant(packageName: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val batch = uris.distinct().take(maxPerPackage)
        for (uri in batch) {
            synchronized(lock) {
                if (closed) return
                val seen = granted.remove(packageName) ?: LinkedHashSet()
                granted[packageName] = seen
                val fresh = !seen.remove(uri)
                if (fresh) {
                    grantOne(packageName, uri)
                    seen.add(uri)
                    while (seen.size > maxPerPackage) {
                        val evicted = seen.iterator().next()
                        seen.remove(evicted)
                        revokeOne(packageName, evicted)
                    }
                } else {
                    seen.add(uri)
                }
                while (granted.size > maxPackages) {
                    val eldest = granted.entries.iterator().next()
                    granted.remove(eldest.key)
                    eldest.value.forEach { u -> revokeOne(eldest.key, u) }
                }
                packagesHeld.set(granted.size)
            }
        }
        synchronized(lock) {
            if (closed) return
            val seen = granted[packageName] ?: return
            for (uri in batch.asReversed()) {
                if (seen.remove(uri)) seen.add(uri)
            }
        }
    }

    // Takes back every grant under the authority, once.
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                revokeEvery(root)
            } finally {
                granted.clear()
                packagesHeld.set(0)
            }
        }
    }

    companion object {
        // Strictly larger than QUEUE_WINDOW plus a browse page so a single
        // queue or browse grant never evicts its own earlier covers.
        const val MAX_PER_PACKAGE = 1024
        const val MAX_PACKAGES = 16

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
            revokeEvery = { root ->
                runCatching { context.revokeUriPermission(root, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            },
            root = authorityRoot(),
            revokeOne = { packageName, uri ->
                runCatching { context.revokeUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            },
        )
    }
}

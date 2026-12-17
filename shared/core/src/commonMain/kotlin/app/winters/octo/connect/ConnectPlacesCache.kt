// The places this device last heard, kept per account on disk so the strip can say where the
// music was before Connect is online, and the strip offers the person said Not now to. Each
// account has its own files, named by a hash of its server and user name, written whole to a
// temporary file and renamed, and deleted with the account.
package app.winters.octo.connect

import app.winters.octo.subsonic.ConnectPlace
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The places as the server sent them at [serverNowMs], heard when this device's clock read [deviceWallMs]. */
@Serializable
data class CachedPlaces(
    val serverNowMs: Long = 0,
    val deviceWallMs: Long = 0,
    val selfBase: String = "",
    val places: List<ConnectPlace> = emptyList(),
) {
    /** The server's clock now, read from this device's clock and the two clocks the cache keeps. */
    fun serverNowAt(deviceNowMs: Long): Long = serverNowMs + (deviceNowMs - deviceWallMs)
}

/** Where one account's cache and dismissals live. */
interface ConnectOfferStore {
    fun readCache(): CachedPlaces?
    fun writeCache(cache: CachedPlaces)
    fun deleteCache()
    fun readDismissed(): List<String>
    fun writeDismissed(keys: List<String>)

    /** Deletes everything kept for the account. */
    fun forget()
}

/** One account's files in [folder]: the places cache and the dismissals. */
class ConnectOfferFiles(private val folder: File, server: String, username: String) : ConnectOfferStore {
    private val name = placesFileKey(server, username)
    val cacheFile: File get() = File(folder, "connect-places-$name.json")
    val dismissedFile: File get() = File(folder, "connect-dismissed-$name.json")

    override fun readCache(): CachedPlaces? =
        read(cacheFile)?.let { text -> runCatching { cacheJson.decodeFromString(CachedPlaces.serializer(), text) }.getOrNull() }

    override fun writeCache(cache: CachedPlaces) = write(cacheFile, cacheJson.encodeToString(CachedPlaces.serializer(), cache))

    override fun deleteCache() {
        cacheFile.delete()
    }

    override fun readDismissed(): List<String> =
        read(dismissedFile)?.let { text -> runCatching { cacheJson.decodeFromString(keysSerializer, text) }.getOrNull() } ?: emptyList()

    override fun writeDismissed(keys: List<String>) = write(dismissedFile, cacheJson.encodeToString(keysSerializer, keys))

    override fun forget() {
        cacheFile.delete()
        dismissedFile.delete()
    }

    private fun read(file: File): String? = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun write(file: File, text: String) {
        runCatching {
            folder.mkdirs()
            val temp = File(folder, "${file.name}.tmp")
            temp.writeText(text)
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    companion object {
        private val keysSerializer = ListSerializer(String.serializer())
    }
}

private val cacheJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

/** The FNV-1a hash (32 bits, hex) of `server|username` that names an account's files. */
fun placesFileKey(server: String, username: String): String {
    var hash = 0x811C9DC5.toInt()
    for (byte in "$server|$username".toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toInt() and 0xFF)
        hash *= 0x01000193
    }
    return "%08x".format(hash)
}

/**
 * Whether two lists of places say the same thing, leaving out what a live row changes on every
 * report (its position, when that was, and when it last played), so the cache is written only
 * when something a person would see changed.
 */
fun samePlaces(a: List<ConnectPlace>?, b: List<ConnectPlace>?): Boolean {
    if (a == null || b == null) return a == b
    fun still(place: ConnectPlace) = if (place.live) place.copy(positionMs = 0, positionAtServerMs = 0, playedAtServerMs = 0) else place
    return a.size == b.size && a.indices.all { still(a[it]) == still(b[it]) }
}

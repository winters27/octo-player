package app.winters.octo.playback

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

// A cover reference longer than this, as written in an address (encoded),
// goes to a car by a short handle, so no item it is on grows past what one
// answer can carry.
const val INLINE_REF_MAX = 200

// How many long references are kept on the phone for their handles; the
// ones least recently handed out go first.
const val CAR_REFS_KEPT = 4_000

// How a cover address is flagged: `h` for a handle in place of the reference.
const val HANDLE_FLAG = 'h'

// Long cover references by their handles (the SHA-1 of the reference), in
// memory and as one small file each, so a cover still serves after the app
// restarts or its cache is cleared. Safe across threads and processes'
// writers: each file is written beside itself under its own name, then
// moved into place.
class CarArtRefs(private val dir: File, private val kept: Int = CAR_REFS_KEPT) {
    private val known = ConcurrentHashMap<String, String>()

    // New files since the folder was last brought back under `kept`: it is
    // looked over once for every fortieth of `kept` new ones.
    private val sincePrune = java.util.concurrent.atomic.AtomicInteger()

    // The handle a car is given for `ref`, kept for it. A reference already
    // handed out since the app started is on file and touched then, so it
    // costs no reading or writing again.
    fun handleFor(ref: String): String {
        val handle = carSha1(ref)
        if (known.put(handle, ref) == ref) return handle
        dir.mkdirs()
        val file = File(dir, "$handle.ref")
        if (!file.isFile || runCatching { file.readText() }.getOrNull() != ref) {
            writeWhole(file, ref.toByteArray())
            if (sincePrune.incrementAndGet() >= max(1, kept / 40)) {
                sincePrune.set(0)
                prune()
            }
        }
        file.setLastModified(System.currentTimeMillis())
        return handle
    }

    // The reference a handle stands for, or null for one that is not a
    // handle or no longer kept.
    fun refFor(handle: String): String? {
        if (!isHandle(handle)) return null
        known[handle]?.let { return it }
        val file = File(dir, "$handle.ref")
        val ref = runCatching { file.readText() }.getOrNull()?.takeIf { carSha1(it) == handle } ?: return null
        known[handle] = ref
        return ref
    }

    private fun prune() {
        val files = dir.listFiles { f -> f.name.endsWith(".ref") } ?: return
        if (files.size <= kept) return
        files.sortedBy { it.lastModified() }.take(files.size - kept).forEach { old ->
            known.remove(old.name.removeSuffix(".ref"))
            old.delete()
        }
    }
}

// A handle: 40 lower-case hex digits.
fun isHandle(text: String): Boolean = text.length == 40 && text.all { it in '0'..'9' || it in 'a'..'f' }

fun carSha1(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

// Writes `bytes` to `file` whole: beside it under a name no other writer
// uses, on the disk before it is moved into place, so a reader never sees
// half of it, nor an empty file after the phone stops suddenly. When
// another writer got there first, theirs is kept.
fun writeWhole(file: File, bytes: ByteArray) {
    val part = File(file.parentFile, "${file.name}.${UUID.randomUUID()}.part")
    try {
        FileOutputStream(part).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!part.renameTo(file) && !file.isFile) part.copyTo(file, overwrite = true)
    } finally {
        part.delete()
    }
}

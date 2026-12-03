package app.winters.octo.diagnostics.crash

// The values a report's needles come from, before Needles.from filters them.
data class NeedleCandidates(
    val servers: List<String> = emptyList(),
    val users: List<String> = emptyList(),
    val devices: List<String> = emptyList(),
    val computers: List<String> = emptyList(),
)

object Needles {
    // A known value shorter than this many UTF-16 units is never used: it
    // would hit ordinary words.
    const val MIN_UNITS = 3

    // Words that appear in Octo's own code, paths and frames: never a known
    // value.
    val CODE_WORDS: List<String> = listOf(
        "app", "winters", "octo", "octo_audio", "octo_core", "navidrome", "localhost", "iphone", "ipad", "android",
        "ubuntu", "debian", "server", "user", "owner", "admin", "root", "home", "music", "slskd", "lidarr", "windows",
        "linux", "macos", "mac",
    )

    private val GENERIC_DEVICES = setOf("octo device", "android phone", "iphone", "ipad")

    // Equal when both are the same ASCII letters in any case.
    fun asciiEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x == y) continue
            val lowerX = if (x in 'A'..'Z') x + 32 else x
            val lowerY = if (y in 'A'..'Z') y + 32 else y
            if (lowerX != lowerY) return false
        }
        return true
    }

    // Whether a known value is usable at all: 3 or more UTF-16 units and not a
    // code word.
    fun usable(value: String): Boolean {
        val trimmed = Cuts.trim(value)
        return trimmed.length >= MIN_UNITS && CODE_WORDS.none { asciiEquals(it, trimmed) }
    }

    // A configured folder as a path prefix: trimmed, without trailing
    // separators, and rooted (/, a drive letter with a separator, or \\) with
    // at least one level below the root. Anything else (a relative path, only
    // /, a bare drive) is null.
    fun cleanFolder(raw: String): String? {
        val trimmed = Cuts.trim(raw).trimEnd('/', '\\')
        if (trimmed.isEmpty()) return null
        val first = trimmed[0]
        val second = trimmed.getOrNull(1)
        val third = trimmed.getOrNull(2)
        val unix = first == '/'
        val drive = (first in 'a'..'z' || first in 'A'..'Z') && second == ':' && (third == '/' || third == '\\')
        val unc = trimmed.startsWith("\\\\")
        val levels = trimmed.codePointCount(0, trimmed.length)
        val rooted = (unix && levels > 1) || (drive && levels > 3) || (unc && levels > 2)
        return if (rooted) trimmed else null
    }

    // The value of a needle entry: `server:<value>`, `user:<value>` or bare.
    fun valueOf(entry: String): String = when {
        entry.startsWith("server:") -> entry.removePrefix("server:")
        entry.startsWith("user:") -> entry.removePrefix("user:")
        else -> entry
    }

    // The host's parent domain when it has 3 or more labels (and is not an IP
    // number): music.example.com gives example.com.
    internal fun parentDomain(host: String): String? {
        val labels = host.split('.')
        if (labels.size < 3 || labels.any { it.isEmpty() }) return null
        if (labels.last().all { it in '0'..'9' }) return null
        return labels.drop(1).joinToString(".")
    }

    // The known values a report uses: the candidates through the filter, each
    // as `server:<value>` or `user:<value>`. Servers come first, each host
    // followed by its parent domain when it has one; then users, device names
    // and computer names, which all take the `user` mark. Dropped: a value
    // under 3 UTF-16 units, a code word (any case), a device name that equals
    // or is contained in `model` (any case) or is a generic fallback (Octo
    // device, Android phone, iPhone, iPad, Octo for <OS>), and a computer name
    // equal to `osReleaseId`. A value already kept (any case) is not kept
    // twice.
    fun from(candidates: NeedleCandidates, model: String = "", osReleaseId: String? = null): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        fun add(mark: String, value: String) {
            val trimmed = Cuts.trim(value)
            if (usable(trimmed) && seen.add(trimmed.lowercase())) out.add(mark + trimmed)
        }
        for (host in candidates.servers) {
            add("server:", host)
            parentDomain(Cuts.trim(host))?.let { add("server:", it) }
        }
        for (user in candidates.users) add("user:", user)
        val lowerModel = model.lowercase()
        for (device in candidates.devices) {
            val name = Cuts.trim(device).lowercase()
            val generic = name in GENERIC_DEVICES || name.startsWith("octo for ")
            if (name.isEmpty() || generic || lowerModel.contains(name)) continue
            add("user:", device)
        }
        for (computer in candidates.computers) {
            val same = osReleaseId != null && asciiEquals(Cuts.trim(osReleaseId), Cuts.trim(computer))
            if (!same) add("user:", computer)
        }
        return out
    }
}

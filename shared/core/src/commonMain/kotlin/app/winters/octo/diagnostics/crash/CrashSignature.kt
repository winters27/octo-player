package app.winters.octo.diagnostics.crash

import java.security.MessageDigest

object CrashSignature {
    private val DIGITS = Regex("-?[0-9]+")

    // The first 16 hex characters of SHA-256 over the UTF-8 of `platform`,
    // `kind` and the key lines joined by LF.
    fun hash(platform: String, kind: String, keyLines: List<String>): String {
        val text = (listOf(platform, kind) + keyLines).joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }.take(16)
    }

    // Every run of digits, with a leading `-` if present, as `#`.
    fun foldDigits(text: String): String = DIGITS.replace(text, "#")

    // A frame as `class.method`, folded.
    fun frameKey(className: String, method: String): String = foldDigits("$className.$method")

    // The key lines of a JVM crash or error: the outermost class, the innermost
    // cause's class, and that cause's first 5 frames as `class.method`, all
    // folded.
    fun jvmKeyLines(outerClass: String, innerClass: String, innerFrames: List<JvmFrame>): List<String> =
        listOf(foldDigits(outerClass), foldDigits(innerClass)) + innerFrames.take(5).map { frameKey(it.className, it.method) }

    fun jvm(platform: String, kind: String, outerClass: String, innerClass: String, innerFrames: List<JvmFrame>): String =
        hash(platform, kind, jvmKeyLines(outerClass, innerClass, innerFrames))
}

package app.winters.octo.subsonic

import java.security.MessageDigest
import java.security.SecureRandom

// How the app proves who it is to the server.
enum class AuthMode {
    // md5(password + salt) with a new salt each request. The password never
    // travels. Every Subsonic server takes this.
    Token,

    // The password itself, hex encoded. For servers that check passwords
    // against a directory and so cannot check a token, and for old servers.
    LegacyPassword,

    // A key made on the server, sent in place of a username and password.
    // Only servers that list the apiKeyAuthentication extension take it.
    ApiKey,
}

// Who is signing in, and the secret for the chosen way of proving it: the
// password, or for AuthMode.ApiKey the key. With a key the username is only
// for showing, and may be empty until the server names it.
class Credentials(
    val username: String,
    private val secret: String,
    val mode: AuthMode = AuthMode.Token,
) {
    private val secretBytes: ByteArray = if (mode == AuthMode.Token) secret.toByteArray(Charsets.UTF_8) else EmptyBytes
    private val encodedLegacy: String = if (mode == AuthMode.LegacyPassword) legacyPassword(secret) else ""

    fun sign(salt: String): String =
        if (mode == AuthMode.Token) md5Bytes(secretBytes, salt.toByteArray(Charsets.UTF_8)).toHex() else md5Hex(secret + salt)

    // The secret itself, only for sealing it into a hand-over.
    internal fun handOverSecret(): String = secret

    // The query parameters that prove who is asking, fresh for each request.
    fun authParams(): List<Pair<String, String>> = when (mode) {
        AuthMode.Token -> {
            val salt = newSalt()
            listOf("u" to username, "t" to sign(salt), "s" to salt)
        }
        AuthMode.LegacyPassword -> listOf("u" to username, "p" to encodedLegacy)
        AuthMode.ApiKey -> listOf("apiKey" to secret)
    }

    internal fun appendTokenQuery(out: StringBuilder) {
        val raw = ByteArray(8)
        threadRandom.get().nextBytes(raw)
        val saltAscii = ByteArray(16)
        for (i in raw.indices) {
            val b = raw[i].toInt() and 0xFF
            saltAscii[i * 2] = HexBytes[b ushr 4]
            saltAscii[i * 2 + 1] = HexBytes[b and 0x0F]
        }
        val token = md5Bytes(secretBytes, saltAscii)
        out.append("&t=")
        appendHex(out, token)
        out.append("&s=")
        for (b in saltAscii) out.append(b.toInt().toChar())
    }

    internal fun legacyValue(): String = encodedLegacy

    internal fun apiKeyValue(): String = secret

    // The same sign-in under the name the server gave it.
    fun named(name: String) = Credentials(name, secret, mode)

    // Never print the secret, even by accident in a log.
    override fun toString() = "Credentials(username=$username, mode=$mode)"
}

// The legacy form of a password: "enc:" and its UTF-8 bytes in hex, so odd
// characters survive the address.
fun legacyPassword(password: String): String = "enc:" + password.toByteArray(Charsets.UTF_8).toHex()

private val EmptyBytes = ByteArray(0)
private val threadRandom: ThreadLocal<SecureRandom> = ThreadLocal.withInitial { SecureRandom() }
private val threadMd5: ThreadLocal<MessageDigest> = ThreadLocal.withInitial { MessageDigest.getInstance("MD5") }

internal fun newSalt(): String = ByteArray(8).also { threadRandom.get().nextBytes(it) }.toHex()

internal fun md5Hex(text: String): String =
    threadMd5.get().apply { reset() }.digest(text.toByteArray(Charsets.UTF_8)).toHex()

private fun md5Bytes(first: ByteArray, second: ByteArray): ByteArray =
    threadMd5.get().apply {
        reset()
        update(first)
        update(second)
    }.digest()

// Lower-case hex, two digits a byte. By table rather than String.format,
// which cost about 10 microseconds a signature: queueing a 20,000 song
// library signs every song's address, 0.27 s on the window's thread.
internal fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val byte = this[i].toInt() and 0xFF
        out[i * 2] = HexDigits[byte ushr 4]
        out[i * 2 + 1] = HexDigits[byte and 0x0F]
    }
    return String(out)
}

private fun appendHex(out: StringBuilder, bytes: ByteArray) {
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        out.append(HexDigits[value ushr 4])
        out.append(HexDigits[value and 0x0F])
    }
}

private val HexDigits = "0123456789abcdef".toCharArray()
private val HexBytes = "0123456789abcdef".encodeToByteArray()

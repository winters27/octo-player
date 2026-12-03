package app.winters.octo.diagnostics.crash

// RFC 3986 percent-encoding over UTF-8: A-Z a-z 0-9 - . _ ~ stay, every other
// byte is %XX in upper case. The same bytes as the server's encode_component.
object UrlEncode {
    private const val HEX = "0123456789ABCDEF"

    fun component(text: String): String {
        val out = StringBuilder(text.length)
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (code < 0x80 && (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '.' || char == '_' || char == '~')) {
                out.append(char)
            } else {
                out.append('%').append(HEX[code shr 4]).append(HEX[code and 0x0F])
            }
        }
        return out.toString()
    }
}

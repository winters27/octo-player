package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlEncodeTest {
    @Test
    fun percentEncodesUtf8BytesTheWayTheServerDoes() {
        assertEquals("a%20b%2F%C3%A9~-._%2A", UrlEncode.component("a b/é~-._*"))
        assertEquals("%F0%9F%8E%B5", UrlEncode.component("🎵"))
        assertEquals("", UrlEncode.component(""))
        assertEquals("%0A%0D%25", UrlEncode.component("\n\r%"))
    }
}
